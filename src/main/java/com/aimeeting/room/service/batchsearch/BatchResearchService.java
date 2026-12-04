package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.Verification.Status;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Orchestrates batch web search and official-series verification for research questions.
 */
public final class BatchResearchService {

    private BatchResearchService() {
    }

    public static List<BatchFact> resolve(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff) {
        return resolveInternal(questions, finder, source, cutoff, null);
    }

    public static List<BatchFact> resolve(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff,
            PageSource pages) {
        Objects.requireNonNull(pages, "pages");
        return resolveInternal(questions, finder, source, cutoff, pages);
    }

    private static List<BatchFact> resolveInternal(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff,
            PageSource pages) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(cutoff, "cutoff");

        if (questions.isEmpty()) {
            return Collections.emptyList();
        }

        String prompt = BatchSearchPrompt.build(questions, cutoff);
        String reply = finder.run(prompt);
        Map<String, BatchAnswer> answers = BatchSearchReplyParser.parse(reply);
        Map<String, Optional<String>> pageCache = pages != null ? new HashMap<>() : null;

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(resolveOne(q, answers.get(q.id()), source, pages, pageCache));
        }
        return facts;
    }

    private static BatchFact resolveOne(
            BatchQuestion question,
            BatchAnswer answer,
            OfficialSeriesSource source,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        if (answer == null || answer.notFound() || answer.value() == null || answer.value().isBlank()) {
            String value = (answer != null && answer.value() != null && !answer.value().isBlank())
                    ? answer.value() : "查不到";
            String note = answer != null ? answer.value() : "回复中缺少该题答案";
            String src = answer != null ? answer.source() : "";
            String pub = answer != null ? answer.publishedDate() : "";
            return new BatchFact(question.id(), "G", value, null, "查不到", note, src, pub);
        }

        Optional<OfficialSeriesQuery> queryOpt = OfficialSeriesClassifier.classify(question.text());
        if (queryOpt.isEmpty()) {
            return resolveByPageOrSearch(question, answer, "", pages, pageCache);
        }

        Verification verification = OfficialSeriesVerifier.verify(queryOpt.get(), answer, source);
        if (verification.status() == Status.MATCH) {
            return new BatchFact(
                    question.id(),
                    "F",
                    answer.value(),
                    verification.officialValue(),
                    "官方接口核对",
                    verification.note(),
                    answer.source(),
                    answer.publishedDate());
        }
        if (verification.status() == Status.MISMATCH) {
            String officialText = verification.officialValue() != null
                    ? OfficialSeriesVerifier.formatNumber(verification.officialValue())
                    : answer.value();
            return new BatchFact(
                    question.id(),
                    "F",
                    officialText,
                    verification.officialValue(),
                    "官方接口核对",
                    verification.note(),
                    answer.source(),
                    answer.publishedDate());
        }
        return resolveByPageOrSearch(question, answer, verification.note(), pages, pageCache);
    }

    private static BatchFact resolveByPageOrSearch(
            BatchQuestion question,
            BatchAnswer answer,
            String existingNote,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        if (pages != null) {
            Optional<String> urlOpt = OfficialSources.firstOfficialUrl(answer.source());
            if (urlOpt.isPresent()) {
                String pageText = fetchPageSafely(urlOpt.get(), pages, pageCache);
                if (pageText != null) {
                    PageCheck check = OfficialPageCheck.check(answer, pageText);
                    if (check.result() == PageCheck.Result.PASS) {
                        return new BatchFact(
                                question.id(),
                                "F",
                                answer.value(),
                                null,
                                "官方原页面核对",
                                check.reason(),
                                answer.source(),
                                answer.publishedDate());
                    }
                }
            }
        }
        return new BatchFact(
                question.id(),
                "L",
                answer.value(),
                null,
                "仅搜索",
                existingNote,
                answer.source(),
                answer.publishedDate());
    }

    private static String fetchPageSafely(
            String url,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        Optional<String> cached = pageCache.get(url);
        if (cached != null) {
            return cached.orElse(null);
        }
        // One read can time out (meeting 108 replay); retry once, and remember only a page actually read so a
        // failure does not cost every later question citing the same page.
        String fetched = readOnce(url, pages);
        if (fetched == null) fetched = readOnce(url, pages);
        if (fetched != null) pageCache.put(url, Optional.of(fetched));
        return fetched;
    }

    private static String readOnce(String url, PageSource pages) {
        try {
            return pages.text(url);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
