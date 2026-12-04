package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.Verification.Status;

import java.util.ArrayList;
import java.util.Collections;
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

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(resolveOne(q, answers.get(q.id()), source));
        }
        return facts;
    }

    private static BatchFact resolveOne(BatchQuestion question, BatchAnswer answer, OfficialSeriesSource source) {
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
            return new BatchFact(
                    question.id(),
                    "L",
                    answer.value(),
                    null,
                    "仅搜索",
                    "",
                    answer.source(),
                    answer.publishedDate());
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
        return new BatchFact(
                question.id(),
                "L",
                answer.value(),
                null,
                "仅搜索",
                verification.note(),
                answer.source(),
                answer.publishedDate());
    }
}
