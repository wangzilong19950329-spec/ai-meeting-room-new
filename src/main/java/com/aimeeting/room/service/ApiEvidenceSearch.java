package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dto.ChatResult;
import com.aimeeting.room.service.ai.GenericAiClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Two models each write their own queries. DeepSeek tools or GPT web search with program
 * fetching find pages as of the meeting date; each model answers only from
 * its own pages, quoting them; {@link SourceQuoteCheck} checks quotes, figures, cutoff and arithmetic. Only a checked
 * answer confirmed by the other model becomes a fact; two checked figures that disagree are two leads. Every request is
 * summarised in the packet's audit, which the ledger keeps, so what each search returned can be read later.
 */
@Slf4j
@Service
public class ApiEvidenceSearch {
    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Pattern OBJECT = Pattern.compile("\\{.*\\}", Pattern.DOTALL);
    private static final int SEARCH_RESULTS = 8;
    private static final int PAGES = 5;
    private static final int FOLLOW_UP_PAGES = 3;
    /** Long data tables run oldest first, so a long page keeps its head and its latest rows. */
    private static final int PAGE_CHARS = 30000;
    private static final int QUERY_CHARS = 128;
    private static final long MODEL_CALL_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long SEARCH_CALL_MS = TimeUnit.SECONDS.toMillis(60);
    private static final long FETCH_CALL_MS = TimeUnit.SECONDS.toMillis(90);
    private static final long RETRY_WAIT_MS = 1000;
    private static final long BUSY_WAIT_MS = 15_000;
    private static final long MAX_BUSY_WAIT_MS = 120_000;
    private static final BigDecimal LEAD_SCORE = new BigDecimal("0.25");
    private static final String UNPAID_CHANNEL = "reviewed_search";

    static final String PLAN_PROMPT = "你在为下面的问题找可核对的公开数据。截至日 {asof}。\n问题：{question}\n"
            + "写 1–3 条搜索词（每条不超过 60 字，中文或英文都行，不要写日期运算符）。只输出 JSON：{\"queries\":[\"...\"]}";
    /** How a model gives a figure: its value, period and quotes copied word for word, or the components it computes from. */
    private static final String ANSWER_FORMAT = "只输出 JSON：\n"
            + "{\"answer\": {\"value\": \"数值，只写数字（区间写 3.75-4.00）\", \"unit\": \"单位，如 %、基点、点、吨、美元/盎司\", "
            + "\"period\": \"数据覆盖的起止日期，写 YYYY-MM-DD至YYYY-MM-DD；某一天的数写同一天，如 2026-10-23至2026-10-23\", \"statement\": \"一句话结论\","
            + "\"caliber\":{\"metric\":\"指标定义\",\"unit\":\"单位\",\"currency\":\"币种\",\"scope\":\"实体或分部\",\"period\":\"日期或期间\",\"series\":\"序列\",\"instrument\":\"工具\"}},\n"
            + " \"quotes\": [{\"page\": \"P1\", \"text\": \"从原文逐字复制的一段，必须包含答案里的数字\"}],\n"
            + " \"components\": [{\"label\": \"如 2026-10-23 收盘\", \"value\": \"数字\", \"date\": \"YYYY-MM-DD\", \"page\": \"P2\", "
            + "\"quote\": \"从原文逐字复制，含这个数字\",\"caliber\":{\"metric\":\"指标定义\",\"unit\":\"单位\",\"currency\":\"币种\","
            + "\"scope\":\"实体或分部\",\"period\":\"这个数字的日期或期间\",\"series\":\"序列\",\"instrument\":\"工具\"}}],\n"
            + " \"operation\": \"none\",\n \"note\": \"口径说明\"}\n"
            + "需要用两个数据算出答案时（比如变化幅度），把两个数据按时间先后放进 components，operation 写 difference（后减前，单位不变）、"
            + "difference_bp（两个百分比相减后换算成基点）或 percent_change（(后/前-1)×100）；直接有答案时 operation 写 none。\n"
            + "直接从原文取数时，直接答案和每个 component 都必须保留引文中的原始数字和单位，不要换算；"
            + "difference、difference_bp、percent_change 的计算结果仍按上述运算规则填写。\n"
            + EvidenceCaliber.SOURCE_HINT
            + "引文必须从原文逐字复制，不要改写、翻译或补全。\n"
            + "尽量保留数据对应的日期：表格连同那一行的日期一起复制；原文未明确日期时，在 note 中说明不确定之处，不要自行补全。\n";
    static final String EXTRACT_PROMPT = "只依据下面抓到的原文回答问题，不要用你自己的记忆。截至日 {asof}：只能用截至日当天或之前已发布的信息。\n"
            + "问题：{question}\n\n{pages}\n\n" + ANSWER_FORMAT
            + "原文里找不到能回答的数据，就只输出 {\"answer\": null, \"reason\": \"…\"{missing}}。";
    static final String REVIEW_PLAN_PROMPT = "另一个模型从原文读到下面这条资料，你来复核它是不是真的回答了问题要的口径。截至日 {asof}。\n"
            + "问题：{question}\n资料：{claim}\n它引用的原文：\n{quotes}\n"
            + "写 0–2 条检索词，用来找一手来源或更新的一期（不需要就返回空数组）。只输出 JSON：{\"queries\":[]}";
    /** The reviewer judges meaning; matching caliber labels are not evidence. */
    static final String REVIEW_PROMPT = "复核另一个模型从原文读到的资料，只依据下面的原文判断，不要用你自己的记忆。"
            + "截至日 {asof}：只能用截至日当天或之前已发布的信息。\n问题：{question}\n资料：{claim}\n它引用的原文：\n{quotes}\n"
            + "程序核对提示（仅提示，须结合原文判断）：\n{hints}\n\n{pages}\n\n"
            + "逐项检查：1 引文是否在对应页面原文中逐字出现，数字是否属于该段引文；"
            + "2 页面发布日期是否晚于截至日，所称最新已公布数据是否在截至日之前可得；"
            + "3 声明的算术运算、端点和计算结果是否正确，包括程序未支持的运算；"
            + "4 单位、币种、换算和数量级是否正确；5 指标的实际定义是否回答问题；"
            + "6 实体、集团、分部或地区等范围是否正确；7 序列或工具是否正确，变化两端是否为同一序列或工具；"
            + "8 数据期间是否符合问题，所谓最新一期是否有页面原文支持，原文里有没有更新的一期；"
            + "9 问收盘时是否为收盘价，而非盘中、盘前或某个时刻的报价；"
            + "10 数据对应的日期是否为题目要求的日期，区分数据日期与发布日期。\n"
            + "依据页面原文的实际含义判断每个数字及整条结论，不能因 caliber 标签或字符串相同就认定口径一致，也不能因表述不同就否定。"
            + "信息缺失或原文不足以判断时必须回答 UNSURE。\n"
            + "verdict 写 CONFIRM（各项均获原文支持，并在 answer 里给出同一个数值和你自己从原文逐字复制的引文）、"
            + "CONTRADICT（有一项不对，在 reason 用中文写明是哪一项；找到了正确的数值就在 answer 里给出并附引文，没找到 answer 写 null）"
            + "或 UNSURE（原文不足以判断，在 reason 用中文说明缺少什么，answer 写 null）。\n"
            + "在下面的格式里再加两个字段：\"verdict\" 和 \"reason\"（不超过 100 字）。\n" + ANSWER_FORMAT;
    private static final String MISSING_HINT = "，\"missing\": \"还缺哪项数据\", \"queries\": [\"最多 2 条能找到缺的数据的检索词\"]";

    private final ModelRegistryStore registry;
    private final String base;
    private final String keyModel;
    private final String sideA;
    private final String sideAName;
    private final String sideB;
    private final String sideBName;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build();

    @Autowired(required = false)
    private MeetingCallLogService callLog;
    @Autowired(required = false)
    private SourceDocumentFetcher fetcher;
    @Autowired(required = false)
    private GenericAiClient aiClient;
    @Autowired(required = false)
    private Clock clock = Clock.systemUTC();
    @Autowired(required = false)
    private LongConsumer sleeper = ApiEvidenceSearch::sleep;
    @Value("${AI_MEETING_API_SEARCH_ENGINE:deepseek}")
    private String engine = "deepseek";
    @Value("${AI_MEETING_API_SEARCH_MODEL:gpt-6.1-sol}")
    private String searchModel = "gpt-6.1-sol";
    /** Company and industry figures stay leads until hand checks in real meetings accept them. */
    @Value("${AI_MEETING_API_SEARCH_HOLD_COMPANY:true}")
    private boolean holdCompany = true;

    public ApiEvidenceSearch(ModelRegistryStore registry,
                             @Value("${AI_MEETING_API_SEARCH_BASE:https://api.deepseek.com}") String base,
                             @Value("${AI_MEETING_API_SEARCH_KEY_MODEL:deepseek-v4-pro}") String keyModel,
                             @Value("${AI_MEETING_API_SEARCH_SIDE_A:deepseek-v4-pro}") String sideA,
                             @Value("${AI_MEETING_API_SEARCH_SIDE_A_NAME:}") String sideAName,
                             @Value("${AI_MEETING_API_SEARCH_SIDE_B:gpt-6.1-sol}") String sideB,
                             @Value("${AI_MEETING_API_SEARCH_SIDE_B_NAME:}") String sideBName) {
        this.registry = registry;
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.keyModel = keyModel;
        this.sideA = sideA;
        this.sideAName = sideAName;
        this.sideB = sideB;
        this.sideBName = sideBName;
    }

    /**
     * Returns a general.evidence-search.v1 packet. Busy GPT endpoints wait within the question deadline;
     * an empty balance, ordinary failures or the deadline are rejections, never packets that found nothing.
     */
    public JSONObject search(String requestId, String question, String asOf, long timeoutMs) {
        Side a = side("A", sideA, sideAName);
        Side b = side("B", sideB, sideBName);
        Run run = newRun(question, asOf, timeoutMs, a, b);
        MeetingCallContext.Frame frame = MeetingCallContext.current();
        ExecutorService sides = Executors.newFixedThreadPool(2);
        try {
            Future<SideResult> first = sides.submit(inContext(frame, () -> run.side(a)));
            Future<SideResult> second = sides.submit(inContext(frame, () -> run.side(b)));
            SideResult ra = run.join(first);
            SideResult rb = run.join(second);
            if (run.searchesOk.get() == 0 && run.lastSearchError.get() != null) {
                throw new MeetingReviewedEvidenceService.EvidenceRejected(run.lastSearchError.get());
            }
            if (run.gpt() && run.lastSearchError.get() != null) {
                throw new MeetingReviewedEvidenceService.EvidenceRejected("API_OUTCOME_UNKNOWN");
            }
            return finish(requestId, run, ra, rb);
        } finally {
            sides.shutdownNow();
        }
    }

    /**
     * Runs answers already collected through the quote check, the review and the packet rules without searching
     * again, so a change to those rules can be replayed on stored answers.
     */
    JSONObject replay(String requestId, String question, String asOf, JSONObject extractionA,
                      List<SourceQuoteCheck.Page> pagesA, JSONObject extractionB, List<SourceQuoteCheck.Page> pagesB,
                      long timeoutMs) {
        Side a = side("A", sideA, sideAName);
        Side b = side("B", sideB, sideBName);
        Run run = newRun(question, asOf, timeoutMs, a, b);
        return finish(requestId, run, stored(a, question, asOf, extractionA, pagesA), stored(b, question, asOf, extractionB, pagesB));
    }

    /** Resolves the same configuration as a search without dispatching any work or HTTP requests. */
    public void validateConfiguration() {
        newRun(null, null, 0L, side("A", sideA, sideAName), side("B", sideB, sideBName));
    }

    private Run newRun(String question, String asOf, long timeoutMs, Side a, Side b) {
        if ("gpt".equalsIgnoreCase(engine.trim())) {
            for (Side side : List.of(a, b)) {
                if (blank(side.model) || blank(side.entry.getModelId())) {
                    throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING",
                            side.name + " 侧模型名称未配置");
                }
            }
            if (a.model.equalsIgnoreCase(b.model) || a.entry.getModelId().equalsIgnoreCase(b.entry.getModelId())) {
                throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_SAME_MODEL",
                        "A 侧与 B 侧不能使用同一模型");
            }
            ModelEntry searchEntry = configuredEntry(searchModel, "搜索模型");
            if (blank(searchEntry.getModelId())) {
                throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING", "搜索模型名称未配置");
            }
            if (fetcher == null || ((cli(a) || cli(b)) && aiClient == null)) {
                throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING",
                        "搜索所需的原文抓取器或 CLI 客户端未配置");
            }
            if (!"gpt".equals(family(searchEntry.getModelId())) || !allowedGptUrl(searchEntry.getApiUrl())
                    || "claude-cli".equalsIgnoreCase(searchEntry.getApiFormat())) {
                throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_INVALID",
                        "搜索模型必须使用 GPT HTTP 接口，且不能指向 DeepSeek");
            }
            for (Side side : List.of(a, b)) {
                if ("deepseek".equals(family(side.model)) || (!cli(side) && !allowedGptUrl(side.entry.getApiUrl()))) {
                    throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_INVALID",
                            side.name + " 侧模型接口无效或指向 DeepSeek，不能用于 GPT 检索");
                }
            }
            return new Run(question, asOf, null, searchEntry, clock.millis() + timeoutMs);
        }
        if (!"deepseek".equalsIgnoreCase(engine.trim())) {
            throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_ENGINE_INVALID",
                    "检索引擎无效，仅支持 gpt 或 deepseek");
        }
        ModelEntry keyEntry = configuredEntry(keyModel, "DeepSeek 检索模型");
        if (blank(keyEntry.getApiKey())) {
            throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING",
                    "DeepSeek 检索模型未配置 API 密钥");
        }
        return new Run(question, asOf, keyEntry.getApiKey().trim(), null, clock.millis() + timeoutMs);
    }

    private static boolean cli(Side side) {
        return "claude-cli".equalsIgnoreCase(side.entry.getApiFormat());
    }

    private static String family(String model) {
        String name = model.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("claude") || name.equals("sonnet") || name.equals("opus")) return "claude";
        if (name.startsWith("gpt") || name.matches("o[134](?:-.*)?")) return "gpt";
        return name.split("[-/]")[0];
    }

    /** A free run must not reach the configured DeepSeek API, including through an accidental side selection. */
    private boolean allowedGptUrl(String url) {
        HttpUrl target = url == null ? null : HttpUrl.parse(url);
        HttpUrl deepSeek = HttpUrl.parse(base);
        return target != null && !target.host().equals("deepseek.com") && !target.host().endsWith(".deepseek.com")
                && (deepSeek == null || !target.host().equals(deepSeek.host()) || target.port() != deepSeek.port());
    }

    private static SideResult stored(Side side, String question, String asOf, JSONObject extraction,
                                     List<SourceQuoteCheck.Page> pages) {
        if (pages == null || pages.isEmpty()) {
            JSONObject answer = extraction == null ? null : extraction.getJSONObject("answer");
            return new SideResult(side, "NO_PAGES", List.of("no fetched pages"),
                    answer == null ? null : SourceQuoteCheck.values(answer.getString("value")), extraction, List.of());
        }
        if (extraction == null) return new SideResult(side, "REPLY_INVALID", List.of("reply is not JSON"), null, null, pages);
        SourceQuoteCheck.Result check = SourceQuoteCheck.verify(question, asOf, extraction, pages);
        return new SideResult(side, check.status, check.problems, check.values, extraction, pages, check.hints);
    }

    /** Every prospective fact goes to the other model for review, even when both answers agree. */
    private JSONObject finish(String requestId, Run run, SideResult ra, SideResult rb) {
        Review review = null;
        try {
            if (ra.verified() != rb.verified()) {
                SideResult checked = ra.verified() ? ra : rb;
                review = run.review((checked == ra ? rb : ra).side, checked, false);
            } else if (ra.verified() && agreeing(ra, rb)) {
                review = run.review(rb.side, ra, sharedPage(ra, rb) != null);
            }
        } catch (BalanceExhausted empty) {
            throw new MeetingReviewedEvidenceService.EvidenceRejected(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED);
        }
        return packet(requestId, run, ra, rb, review);
    }

    private Side side(String name, String selector, String override) {
        ModelEntry entry = configuredEntry(selector, name + " 侧模型");
        return new Side(name, entry, blank(override) ? entry.getModelId() : override.trim());
    }

    private ModelEntry configuredEntry(String selector, String label) {
        ModelEntry entry = registry.getByModelId(selector);
        if (entry == null) {
            throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING", label + "未在注册表中找到");
        }
        if (!entry.isEnabled()) {
            throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING", label + "未启用");
        }
        if (blank(entry.getApiUrl())) {
            throw new MeetingReviewedEvidenceService.ConfigurationRejected("API_SEARCH_MODEL_MISSING", label + "未配置接口地址");
        }
        return entry;
    }

    private static <T> Callable<T> inContext(MeetingCallContext.Frame frame, Callable<T> work) {
        if (frame == null) return work;
        return () -> {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(frame.meetingId, frame.round,
                    frame.memberId, frame.stage)) {
                return work.call();
            }
        };
    }

    private static boolean agreeing(SideResult a, SideResult b) {
        return SourceQuoteCheck.agree(a.values, EvidenceCaliber.numericUnit(a.answer()),
                b.values, EvidenceCaliber.numericUnit(b.answer()));
    }

    /** A page both sides quoted, or null when their quotes come from different pages. */
    private static String sharedPage(SideResult a, SideResult b) {
        for (Object url : a.quotedUrls()) {
            if (b.quotedUrls().contains(url)) return (String) url;
        }
        return null;
    }

    private JSONObject packet(String requestId, Run run, SideResult a, SideResult b, Review review) {
        JSONObject packet = new JSONObject(true);
        packet.put("schemaVersion", "general.evidence-search.v1");
        packet.put("requestId", requestId);
        packet.put("question", run.question);
        packet.put("asOf", run.asOf);
        JSONArray claims = new JSONArray();
        JSONArray leads = new JSONArray();
        String status = "UNVERIFIED";
        if (a.verified() && b.verified()) {
            String shared = sharedPage(a, b);
            if (agreeing(a, b) && review.confirms(a)) {
                status = "CROSS_CHECKED";
                claims.add(fact(a, review.result, shared == null ? "INDEPENDENT_REVIEWED" : "SHARED_PAGE_REVIEWED"));
            } else if (agreeing(a, b) && review.contradicts(a)) {
                String conflict = "复核模型从原文读到不同的数值：" + a.describeValue() + " 与 "
                        + review.result.describeValue() + "；复核理由：" + review.reason;
                leads.add(lead(a, "L1", conflict));
                leads.add(lead(review.result, "L2", conflict));
            } else if (agreeing(a, b)) {
                leads.add(lead(a, "L1", (shared == null ? "两个模型数值一致，仍需复核确认；"
                        : "两个模型引了同一页面（" + shared + "），只算一个来源；") + review.describe()));
            } else {
                String conflict = "两个模型从原文读到的数值或单位、币种不一致：A=" + a.describeValue() + "，B=" + b.describeValue()
                        + a.numberDetails() + b.numberDetails();
                leads.add(lead(a, "L1", conflict));
                leads.add(lead(b, "L2", conflict));
            }
        } else if (a.verified() || b.verified()) {
            SideResult checked = a.verified() ? a : b;
            SideResult other = checked == a ? b : a;
            if (review.confirms(checked)) {
                status = "CROSS_CHECKED";
                claims.add(fact(checked, review.result, "DIRECTED_REVIEW"));
            } else if (review.contradicts(checked)) {
                String conflict = "复核模型从原文读到不同的数值：" + checked.describeValue() + " 与 "
                        + review.result.describeValue() + "；复核理由：" + review.reason;
                leads.add(lead(checked, "L1", conflict));
                leads.add(lead(review.result, "L2", conflict));
            } else {
                leads.add(lead(checked, "L1", "只有一个模型从原文核实；另一个模型" + other.why() + "；" + review.describe()));
            }
        }
        // Facts outside the market and macro category are held as leads during their trial; an untagged question
        // counts as a company one.
        if ("CROSS_CHECKED".equals(status) && holdCompany && !"市场".equals(SourceQuoteCheck.questionCategory(run.question))) {
            for (Object item : claims) leads.add(held((JSONObject) item));
            claims = new JSONArray();
            status = "UNVERIFIED";
        }
        packet.put("status", status);
        packet.put("claims", claims);
        packet.put("provisionalClaims", leads);
        JSONObject audit = new JSONObject(true);
        audit.put("method", MeetingReviewedEvidenceService.API_METHOD);
        audit.put("searchCalls", run.searchesOk.get());
        audit.put("fetchCalls", run.fetchesOk.get());
        JSONObject sides = new JSONObject(true);
        sides.put("A", a.summary());
        sides.put("B", b.summary());
        if (review != null) sides.getJSONObject(review.reviewer.name).put("review", review.summary());
        audit.put("sides", sides);
        synchronized (run.requests) {
            audit.put("requests", new JSONArray(new ArrayList<>(run.requests)));
        }
        packet.put("audit", audit);
        return packet;
    }

    /** The first side's statement; side A's pages are the sources and side B's the review links, as the packet check reads them. */
    private static JSONObject fact(SideResult first, SideResult second, String agreement) {
        SideResult a = "A".equals(first.side.name) ? first : second;
        SideResult b = a == first ? second : first;
        JSONObject claim = claimOf(first, "C1");
        claim.put("reviewValue", second.answer().getString("value"));
        claim.put("agreement", agreement);
        claim.put("reviewMethod", MeetingReviewedEvidenceService.API_TWO_MODELS);
        claim.put("sourceUrls", a.quotedUrls());
        claim.put("reviewLinks", b.quotedUrls());
        JSONArray quotes = new JSONArray();
        quotes.addAll(a.quotes());
        quotes.addAll(b.quotes());
        claim.put("quotes", quotes);
        return claim;
    }

    private static JSONObject held(JSONObject fact) {
        JSONObject claim = new JSONObject(true);
        claim.putAll(fact);
        claim.put("reviewMethod", MeetingReviewedEvidenceService.API_HELD);
        claim.put("reviewVerdict", "UNKNOWN");
        claim.put("confidenceBand", "LOW");
        claim.put("confidenceScore", new BigDecimal("0.5"));
        claim.put("confidenceBasis", "UNCALIBRATED_POLICY_SCORE");
        claim.put("limitation", "公司和行业类数据在验证期，先作线索：两个模型都从原文核实了这个数（"
                + ("DIRECTED_REVIEW".equals(fact.getString("agreement")) ? "一个模型核实、另一个复核确认"
                : "SHARED_PAGE_REVIEWED".equals(fact.getString("agreement")) ? "同一页面，复核确认" : "各自的页面，复核确认") + "）");
        return claim;
    }

    private static JSONObject lead(SideResult side, String id, String limitation) {
        JSONObject claim = claimOf(side, id);
        claim.put("reviewMethod", MeetingReviewedEvidenceService.API_ONE_MODEL);
        claim.put("sourceUrls", side.quotedUrls());
        claim.put("quotes", side.quotes());
        claim.put("reviewVerdict", "UNKNOWN");
        claim.put("confidenceBand", "LOW");
        claim.put("confidenceScore", LEAD_SCORE);
        claim.put("confidenceBasis", "UNCALIBRATED_POLICY_SCORE");
        claim.put("limitation", limitation);
        return claim;
    }

    private static JSONObject claimOf(SideResult side, String id) {
        JSONObject answer = side.answer();
        JSONObject claim = new JSONObject(true);
        claim.put("id", id);
        claim.put("statement", answer.getString("statement"));
        claim.put("value", answer.getString("value"));
        claim.put("unit", answer.getString("unit"));
        claim.put("period", answer.getString("period"));
        if (answer.getJSONObject("caliber") != null) claim.put("caliber", answer.getJSONObject("caliber"));
        for (String key : List.of("components", "operation")) {
            if (side.extraction.containsKey(key)) claim.put(key, side.extraction.get(key));
        }
        claim.put("side", side.side.name);
        claim.put("model", side.side.model);
        return claim;
    }

    private static String beijingDate(String stamp) {
        if (blank(stamp)) return null;
        try {
            return OffsetDateTime.parse(stamp).atZoneSameInstant(BEIJING).toLocalDate().toString();
        } catch (DateTimeParseException unreadable) {
            return null;
        }
    }

    private static String publicationDate(String stamp) {
        if (blank(stamp)) return null;
        try {
            return LocalDate.parse(stamp.trim()).toString();
        } catch (DateTimeParseException timestamp) {
            return beijingDate(stamp.trim());
        }
    }

    private static String responsesUrl(String apiUrl) {
        String url = apiUrl.replaceAll("/+$", "");
        if (url.endsWith("/chat/completions")) return url.substring(0, url.length() - "/chat/completions".length()) + "/responses";
        return url.endsWith("/responses") ? url : url + "/responses";
    }

    /** Only assistant text is a search result; tool activity alone is not an answer. */
    private static JSONObject searchReply(String raw) {
        try {
            JSONObject response = parseObject(raw);
            JSONArray output = response == null ? null : response.getJSONArray("output");
            StringBuilder text = new StringBuilder();
            for (int i = 0; output != null && i < output.size(); i++) {
                JSONObject item = output.getJSONObject(i);
                if (!"message".equals(item.getString("type"))) continue;
                JSONArray content = item.getJSONArray("content");
                for (int j = 0; content != null && j < content.size(); j++) {
                    JSONObject part = content.getJSONObject(j);
                    if ("output_text".equals(part.getString("type")) && part.getString("text") != null) {
                        text.append(part.getString("text"));
                    }
                }
            }
            return parseObject(text.toString());
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static JSONObject parseObject(String text) {
        Matcher m = OBJECT.matcher(text == null ? "" : text);
        if (!m.find()) return null;
        try {
            return JSON.parseObject(m.group());
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static List<String> strings(JSONObject object, String key, int limit) {
        List<String> values = new ArrayList<>();
        JSONArray array = object == null ? null : object.getJSONArray(key);
        for (int i = 0; array != null && i < array.size() && values.size() < limit; i++) {
            Object item = array.get(i);
            if (item instanceof String && !((String) item).isBlank()) values.add(((String) item).trim());
        }
        return values;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SideFailed("interrupted");
        }
    }

    private static final class Side {
        final String name;
        final ModelEntry entry;
        final String model;

        Side(String name, ModelEntry entry, String model) {
            this.name = name;
            this.entry = entry;
            this.model = model;
        }
    }

    /** No balance left on the account: nothing more can be searched until it is topped up. */
    private static final class BalanceExhausted extends RuntimeException {
        BalanceExhausted() {
            super(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED);
        }
    }

    /** A model call or the deadline failed, so the outcome of this question is unknown. */
    private static final class SideFailed extends RuntimeException {
        SideFailed(String reason) {
            super(reason);
        }
    }

    /** The other model's review of a prospective fact; its own answer is held to the same quote check. */
    private static final class Review {
        final Side reviewer;
        final String verdict;
        final String reason;
        final SideResult result;

        Review(Side reviewer, String verdict, String reason, SideResult result) {
            this.reviewer = reviewer;
            this.verdict = verdict;
            this.reason = reason == null ? "" : reason;
            this.result = result;
        }

        private boolean checkedAgreement(SideResult checked) {
            return result != null && result.verified() && agreeing(checked, result);
        }

        boolean confirms(SideResult checked) {
            return "CONFIRM".equals(verdict) && checkedAgreement(checked);
        }

        boolean contradicts(SideResult checked) {
            return "CONTRADICT".equals(verdict) && result != null && result.verified() && !checkedAgreement(checked);
        }

        String describe() {
            if ("CONTRADICT".equals(verdict)) return "复核模型认为口径不符：" + reason;
            if ("CONFIRM".equals(verdict)) return "复核模型说一致，但它自己的答案未通过程序核对或数值不一致";
            if ("UNSURE".equals(verdict)) return "复核模型未能确认：" + reason;
            return "复核没有完成：" + reason;
        }

        JSONObject summary() {
            JSONObject summary = new JSONObject(true);
            summary.put("model", reviewer.model);
            summary.put("verdict", verdict);
            summary.put("reason", reason);
            if (result != null) {
                summary.put("status", result.status);
                summary.put("problems", result.problems);
                summary.put("values", result.values);
                summary.put("hints", result.hints);
                summary.put("quotes", result.auditQuotes());
            }
            return summary;
        }
    }

    private static final class SideResult {
        final Side side;
        final String status;
        final List<String> problems;
        final List<String> hints;
        final List<Double> values;
        final JSONObject extraction;
        final List<SourceQuoteCheck.Page> pages;

        SideResult(Side side, String status, List<String> problems, List<Double> values, JSONObject extraction,
                   List<SourceQuoteCheck.Page> pages) {
            this(side, status, problems, values, extraction, pages, List.of());
        }

        SideResult(Side side, String status, List<String> problems, List<Double> values, JSONObject extraction,
                   List<SourceQuoteCheck.Page> pages, List<String> hints) {
            this.side = side;
            this.status = status;
            this.problems = problems;
            this.hints = hints;
            this.values = values;
            this.extraction = extraction;
            this.pages = pages;
        }

        boolean verified() {
            return SourceQuoteCheck.VERIFIED.equals(status);
        }

        JSONObject answer() {
            return extraction.getJSONObject("answer");
        }

        String describeValue() {
            return answer().getString("value") + (answer().getString("unit") == null ? "" : answer().getString("unit"))
                    + "（" + answer().getString("period") + "）";
        }

        String numberDetails() {
            if (answer().getJSONObject("caliber") == null) return "";
            List<String> details = new ArrayList<>();
            JSONArray components = extraction.getJSONArray("components");
            for (int i = 0; components != null && i < components.size(); i++) {
                JSONObject number = components.getJSONObject(i), caliber = number.getJSONObject("caliber");
                if (caliber == null) continue;
                List<String> fields = new ArrayList<>();
                for (String field : List.of("metric", "scope", "currency", "period", "series", "instrument")) {
                    if (!blank(caliber.getString(field))) fields.add(caliber.getString(field));
                }
                details.add(number.getString("label") + "=" + number.getString("value") + caliber.getString("unit")
                        + "（" + String.join("、", fields) + "）");
            }
            return "；" + side.name + " 数字明细：" + String.join("；", details);
        }

        String why() {
            switch (status) {
                case SourceQuoteCheck.NO_ANSWER: return "在原文里没有找到能回答的数据";
                case SourceQuoteCheck.NEAR_DATE: return "只找到了其他日期的数据";
                case SourceQuoteCheck.CALIBER: return "给的数据口径和题目要的不符（" + String.join("；", problems) + "）";
                case SourceQuoteCheck.STALE: return "给的是旧一期的数据（" + (problems.isEmpty() ? "" : problems.get(0)) + "）";
                case SourceQuoteCheck.FAILED: return "的引文没有通过程序核对（" + (problems.isEmpty() ? "" : problems.get(0)) + "）";
                case "NO_PAGES": return "没有抓到可用的页面";
                default: return "的回复无法解析";
            }
        }

        /** The quotes the program checked: the components' for a computed answer, otherwise the answer's. */
        JSONArray quotes() {
            JSONArray quotes = new JSONArray();
            if (extraction == null) return quotes;
            String operation = extraction.getString("operation") == null ? "none" : extraction.getString("operation").trim();
            JSONArray components = extraction.getJSONArray("components");
            boolean computed = !"none".equals(operation) && components != null && !components.isEmpty();
            JSONArray items = computed ? components : extraction.getJSONArray("quotes");
            for (int i = 0; items != null && i < items.size(); i++) {
                JSONObject item = items.getJSONObject(i);
                JSONObject quote = new JSONObject(true);
                quote.put("side", side.name);
                quote.put("url", urlOf(item.getString("page")));
                quote.put("text", computed ? item.getString("quote") : item.getString("text"));
                if (computed) quote.put("date", item.getString("date"));
                quotes.add(quote);
            }
            return quotes;
        }

        /** Keep ancillary quotes too, including those responsible for a discarded direct answer. */
        JSONArray auditQuotes() {
            JSONArray quotes = quotes();
            JSONArray components = extraction == null ? null : extraction.getJSONArray("components");
            for (int i = 0; components != null && i < components.size(); i++) {
                JSONObject component = components.getJSONObject(i);
                JSONObject quote = new JSONObject(true);
                quote.put("side", side.name);
                quote.put("url", urlOf(component.getString("page")));
                quote.put("text", component.getString("quote"));
                boolean present = quotes.stream().map(item -> (JSONObject) item).anyMatch(item ->
                        java.util.Objects.equals(item.getString("url"), quote.getString("url"))
                                && java.util.Objects.equals(item.getString("text"), quote.getString("text")));
                if (!present) quotes.add(quote);
            }
            return quotes;
        }

        JSONArray quotedUrls() {
            Set<String> urls = new LinkedHashSet<>();
            for (Object quote : quotes()) urls.add(((JSONObject) quote).getString("url"));
            return new JSONArray(new ArrayList<>(urls));
        }

        private String urlOf(String pageId) {
            for (SourceQuoteCheck.Page page : pages) {
                if (page.id.equals(pageId == null ? null : pageId.trim())) return page.url;
            }
            return null;
        }

        JSONObject summary() {
            JSONObject summary = new JSONObject(true);
            summary.put("model", side.model);
            summary.put("status", status);
            summary.put("problems", problems);
            summary.put("values", values);
            summary.put("hints", hints);
            summary.put("quotes", auditQuotes());
            if (extraction != null && answer() != null) summary.put("value", answer().getString("value"));
            return summary;
        }
    }

    /** One question: both sides share its counters and request log. */
    private final class Run {
        final String question;
        final String asOf;
        final String toolKey;
        final ModelEntry searchEntry;
        final long deadline;
        final List<JSONObject> requests = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger searchesOk = new AtomicInteger();
        final AtomicInteger fetchesOk = new AtomicInteger();
        final AtomicReference<String> lastSearchError = new AtomicReference<>();

        Run(String question, String asOf, String toolKey, ModelEntry searchEntry, long deadline) {
            this.question = question;
            this.asOf = asOf;
            this.toolKey = toolKey;
            this.searchEntry = searchEntry;
            this.deadline = deadline;
        }

        boolean gpt() { return searchEntry != null; }

        SideResult join(Future<SideResult> future) {
            try {
                return future.get(Math.max(1, deadline - clock.millis()), TimeUnit.MILLISECONDS);
            } catch (ExecutionException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof BalanceExhausted) {
                    throw new MeetingReviewedEvidenceService.EvidenceRejected(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED);
                }
                if (cause instanceof MeetingReviewedEvidenceService.EvidenceRejected) {
                    throw (MeetingReviewedEvidenceService.EvidenceRejected) cause;
                }
                throw new MeetingReviewedEvidenceService.EvidenceRejected("API_OUTCOME_UNKNOWN", cause);
            } catch (TimeoutException late) {
                throw new MeetingReviewedEvidenceService.EvidenceRejected("API_OUTCOME_UNKNOWN", late);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new MeetingReviewedEvidenceService.EvidenceRejected("API_OUTCOME_UNKNOWN", interrupted);
            }
        }

        SideResult side(Side side) {
            JSONObject plan = ask(side, "plan", PLAN_PROMPT.replace("{asof}", asOf).replace("{question}", question));
            List<String> queries = strings(plan, "queries", 3);
            Set<String> seen = new HashSet<>();
            List<SourceQuoteCheck.Page> pages = new ArrayList<>();
            List<SourceQuoteCheck.Page> fresh = gather(side, queries, seen, PAGES);
            JSONObject extraction = null;
            for (int round = 1; round <= 2; round++) {
                for (SourceQuoteCheck.Page page : fresh) {
                    pages.add(new SourceQuoteCheck.Page("P" + (pages.size() + 1), page.url, page.date, page.content));
                }
                if (pages.isEmpty()) break;
                extraction = ask(side, "extract", EXTRACT_PROMPT.replace("{asof}", asOf).replace("{question}", question)
                        .replace("{pages}", pageBlock(pages)).replace("{missing}", round == 1 ? MISSING_HINT : ""));
                if (extraction == null || extraction.getJSONObject("answer") != null || round == 2) break;
                List<String> more = strings(extraction, "queries", 2);
                if (more.isEmpty()) break;
                fresh = gather(side, more, seen, FOLLOW_UP_PAGES);
                if (fresh.isEmpty()) break;
            }
            if (pages.isEmpty()) return new SideResult(side, "NO_PAGES", List.of("no fetched pages"), null, null, pages);
            if (extraction == null) return new SideResult(side, "REPLY_INVALID", List.of("reply is not JSON"), null, null, pages);
            SourceQuoteCheck.Result check = SourceQuoteCheck.verify(question, asOf, extraction, pages);
            return new SideResult(side, check.status, check.problems, check.values, extraction, pages, check.hints);
        }

        /**
         * The model that did not check the figure reads the pages it was quoted from, may search for a primary
         * source or a newer release, and goes through the checklist. A failed call leaves the lead as it was.
         */
        Review review(Side reviewer, SideResult checked, boolean searchBeyond) {
            String claim = checked.describeValue() + "：" + checked.answer().getString("statement")
                    + "\n逐个数字及其口径和引文（page 是原侧编号，复核引文请使用本次下方原文编号）：" + checked.extraction.toJSONString();
            StringBuilder quotes = new StringBuilder();
            for (Object item : checked.quotes()) {
                JSONObject quote = (JSONObject) item;
                quotes.append("- ").append(quote.getString("url")).append("：").append(quote.getString("text")).append('\n');
            }
            try {
                JSONObject plan = ask(reviewer, "review_plan", REVIEW_PLAN_PROMPT.replace("{asof}", asOf)
                        .replace("{question}", question).replace("{claim}", claim).replace("{quotes}", quotes.toString()));
                Set<String> cited = new HashSet<>();
                for (Object url : checked.quotedUrls()) cited.add((String) url);
                List<SourceQuoteCheck.Page> pages = new ArrayList<>();
                for (SourceQuoteCheck.Page page : checked.pages) {
                    if (cited.contains(page.url)) pages.add(new SourceQuoteCheck.Page("P" + (pages.size() + 1), page.url, page.date, page.content));
                }
                List<String> queries = strings(plan, "queries", 2);
                // A shared page cannot show that a newer release exists, so that review always looks further.
                if (searchBeyond && queries.isEmpty()) queries = List.of(question);
                for (SourceQuoteCheck.Page page : gather(reviewer, queries, new HashSet<>(cited), FOLLOW_UP_PAGES)) {
                    pages.add(new SourceQuoteCheck.Page("P" + (pages.size() + 1), page.url, page.date, page.content));
                }
                if (gpt() && lastSearchError.get() != null) throw new SideFailed("review search failed twice");
                JSONObject reply = ask(reviewer, "review", REVIEW_PROMPT.replace("{asof}", asOf).replace("{question}", question)
                        .replace("{claim}", claim).replace("{quotes}", quotes.toString())
                        .replace("{hints}", checked.hints.isEmpty() ? "无" : String.join("\n", checked.hints))
                        .replace("{pages}", pageBlock(pages)));
                if (reply == null) return new Review(reviewer, null, "回复无法解析", null);
                SideResult result = null;
                if (reply.getJSONObject("answer") != null) {
                    SourceQuoteCheck.Result check = SourceQuoteCheck.verify(question, asOf, reply, pages);
                    result = new SideResult(reviewer, check.status, check.problems, check.values, reply, pages, check.hints);
                }
                return new Review(reviewer, reply.getString("verdict"), reply.getString("reason"), result);
            } catch (SideFailed failed) {
                if (gpt()) throw new MeetingReviewedEvidenceService.EvidenceRejected("API_OUTCOME_UNKNOWN", failed);
                return new Review(reviewer, null, "调用失败", null);
            }
        }

        private String pageBlock(List<SourceQuoteCheck.Page> pages) {
            StringBuilder block = new StringBuilder();
            for (SourceQuoteCheck.Page page : pages) {
                if (block.length() > 0) block.append("\n\n");
                block.append('[').append(page.id).append("] 网址：").append(page.url)
                        .append("\n发布日期：").append(page.date == null ? "未知" : page.date)
                        .append("\n内容：\n").append(page.content);
            }
            return block.toString();
        }

        /** Searches as of the meeting date and fetches the best new pages; a page published later is never read. */
        private List<SourceQuoteCheck.Page> gather(Side side, List<String> queries, Set<String> seen, int limit) {
            List<JSONObject> hits = new ArrayList<>();
            Set<String> listed = new HashSet<>();
            for (String query : queries) {
                JSONArray results = search(side, query);
                if (gpt() && results == null) return List.of();
                for (int i = 0; results != null && i < results.size(); i++) {
                    JSONObject result = results.getJSONObject(i);
                    String date = gpt() ? publicationDate(result.getString("date")) : beijingDate(result.getString("date"));
                    String url = result.getString("url");
                    if ((date != null && date.compareTo(asOf) > 0) || blank(url) || seen.contains(url) || !listed.add(url)) continue;
                    JSONObject hit = new JSONObject(true);
                    hit.put("url", url);
                    hit.put("date", date);
                    hit.put("rerank", result.getDoubleValue("rerank_score"));
                    hits.add(hit);
                }
            }
            hits.sort((x, y) -> Double.compare(y.getDoubleValue("rerank"), x.getDoubleValue("rerank")));
            List<JSONObject> chosen = hits.subList(0, Math.min(limit, hits.size()));
            List<SourceQuoteCheck.Page> pages = new ArrayList<>();
            if (chosen.isEmpty()) return pages;
            ExecutorService fetchers = Executors.newFixedThreadPool(chosen.size());
            try {
                List<Future<JSONObject>> fetches = new ArrayList<>();
                for (JSONObject hit : chosen) {
                    seen.add(hit.getString("url"));
                    fetches.add(fetchers.submit(inContext(MeetingCallContext.current(), () -> {
                        JSONObject done = fetch(hit.getString("url"));
                        if (gpt()) record("program-fetch", done);
                        return done;
                    })));
                }
                for (int i = 0; i < chosen.size(); i++) {
                    JSONObject done = fetched(fetches.get(i));
                    done.put("side", side.name);
                    requests.add(done);
                    if (!gpt()) record("deepseek-fetch", done);
                    if (done.getString("content") != null) {
                        pages.add(new SourceQuoteCheck.Page("", chosen.get(i).getString("url"),
                                chosen.get(i).getString("date"), (String) done.remove("content")));
                    }
                }
            } finally {
                fetchers.shutdownNow();
            }
            return pages;
        }

        private JSONObject fetched(Future<JSONObject> fetch) {
            try {
                return fetch.get(Math.max(1, deadline - clock.millis()), TimeUnit.MILLISECONDS);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof BalanceExhausted) throw (BalanceExhausted) failed.getCause();
                throw new SideFailed("fetch failed: " + failed.getCause());
            } catch (TimeoutException | InterruptedException late) {
                throw new SideFailed("deadline passed while fetching");
            }
        }

        private JSONArray searchGpt(Side side, String query) {
            String input = "搜索词：" + query + "\n问题：" + question + "\n截至日：" + asOf
                    + "。只返回截至日当天或之前发布的页面，最多 " + SEARCH_RESULTS + " 条，优先一手来源。"
                    + "发布日期已知时写 YYYY-MM-DD，未知时写 null，不要猜测日期。"
                    + "只输出 JSON：{\"results\":[{\"url\":\"原文网址\",\"title\":\"标题\",\"date\":null}]}";
            JSONObject body = new JSONObject(true);
            body.put("model", searchEntry.getModelId());
            body.put("instructions", "使用 web_search 搜索公开原文。只输出要求的 JSON，不凭记忆编造链接。");
            body.put("input", input);
            body.put("tools", List.of(Map.of("type", "web_search")));
            Retry retry = new Retry();
            while (true) {
                Reply reply = post(responsesUrl(searchEntry.getApiUrl()), searchEntry.getApiKey(), body, SEARCH_CALL_MS, false);
                JSONArray results = reply.ok() ? usableResults(searchReply(reply.text)) : null;
                JSONObject summary = summary(side, "search", "gpt-web-search", reply);
                summary.put("query", query);
                summary.put("promptChars", input.length());
                if (results != null && !results.isEmpty()) {
                    summary.put("count", results.size());
                    summary.put("results", results);
                    searchesOk.incrementAndGet();
                } else {
                    if (reply.ok()) summary.put("status", "invalid_reply");
                }
                requests.add(summary);
                record("gpt-web-search", summary);
                if (results != null && !results.isEmpty()) return results;
                if (!retry.again(summary, true)) {
                    lastSearchError.set(reply.ok() ? "API_SEARCH_NO_RESULTS" : "API_HTTP_" + reply.status);
                    return null;
                }
            }
        }

        private JSONArray usableResults(JSONObject reply) {
            JSONArray usable = new JSONArray();
            try {
                JSONArray results = reply == null ? null : reply.getJSONArray("results");
                Set<String> seen = new HashSet<>();
                for (int i = 0; results != null && i < results.size() && usable.size() < SEARCH_RESULTS; i++) {
                    if (!(results.get(i) instanceof JSONObject)) continue;
                    JSONObject result = results.getJSONObject(i);
                    String url = result.getString("url");
                    String stamp = result.getString("date");
                    String date = publicationDate(stamp);
                    if (!allowedGptUrl(url) || (!blank(stamp) && date == null)
                            || (date != null && date.compareTo(asOf) > 0) || !seen.add(url)) continue;
                    JSONObject hit = new JSONObject(true);
                    hit.put("url", url);
                    hit.put("title", result.getString("title"));
                    hit.put("date", date);
                    usable.add(hit);
                }
            } catch (RuntimeException invalid) {
                return new JSONArray();
            }
            return usable;
        }

        private JSONObject fetchProgram(String url) {
            long remaining = remaining();
            long started = clock.millis();
            String content = null;
            try {
                // The fetcher's policy uses wall time; translate the injected clock's remaining budget.
                content = SourceDocumentFetcher.withPolicy(System.currentTimeMillis() + Math.min(remaining, FETCH_CALL_MS),
                        ApiEvidenceSearch.this::allowedGptUrl, () -> fetcher.fetchText(url));
            } catch (RuntimeException unreadable) {
                // An unreadable source is skipped, never replaced with a model's description of it.
            }
            JSONObject summary = new JSONObject(true);
            summary.put("kind", "fetch");
            summary.put("model", "program-fetch");
            summary.put("url", url);
            summary.put("status", blank(content) ? "error" : "200");
            summary.put("ms", clock.millis() - started);
            if (!blank(content)) {
                fetchesOk.incrementAndGet();
                summary.put("chars", content.length());
                summary.put("completionChars", content.length());
                if (content.length() > PAGE_CHARS) {
                    int half = PAGE_CHARS / 2;
                    content = content.substring(0, half) + "\n…（中间省略）…\n" + content.substring(content.length() - half);
                }
                summary.put("content", content);
            }
            return summary;
        }

        private JSONObject askGptSide(Side side, String kind, String prompt) {
            JSONObject body = new JSONObject(true);
            body.put("model", side.model);
            body.put("messages", List.of(Map.of("role", "user", "content", prompt)));
            Retry retry = new Retry();
            while (true) {
                long remaining = remaining();
                Reply reply;
                String content = null;
                if (cli(side)) {
                    long started = clock.millis();
                    ChatResult result = aiClient.chatClaudeCli(side.entry, side.model, "只按用户的要求作答。", prompt,
                            Math.min(MODEL_CALL_MS, remaining));
                    content = result.content;
                    String status = "success".equals(result.modelStatus) ? "200"
                            : String.valueOf(result.modelStatus).replaceFirst("^http_", "");
                    reply = new Reply(status, clock.millis() - started, content);
                } else {
                    reply = post(side.entry.getApiUrl(), side.entry.getApiKey(), body, MODEL_CALL_MS, false);
                    try {
                        JSONObject response = parseObject(reply.text);
                        content = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                    } catch (RuntimeException invalid) {
                        // A successful transport without a usable answer still failed this attempt.
                    }
                }
                JSONObject parsed = reply.ok() ? parseObject(content) : null;
                JSONObject summary = summary(side, kind, side.model, reply);
                summary.put("promptChars", prompt.length());
                summary.put("completionChars", content == null ? null : content.length());
                if (reply.ok() && parsed == null) summary.put("status", "invalid_reply");
                requests.add(summary);
                record(side.model, summary);
                if (parsed != null) return parsed;
                if (!retry.again(summary, !cli(side))) throw new SideFailed(side.model + " failed twice");
            }
        }

        private JSONObject summary(Side side, String kind, String model, Reply reply) {
            JSONObject summary = new JSONObject(true);
            summary.put("side", side.name);
            summary.put("kind", kind);
            summary.put("model", model);
            summary.put("status", reply.status);
            summary.put("ms", reply.ms);
            return summary;
        }

        private JSONArray search(Side side, String query) {
            if (gpt()) return searchGpt(side, query);
            String suffix = " before:" + asOf;
            String text = query.length() > QUERY_CHARS - suffix.length() ? query.substring(0, QUERY_CHARS - suffix.length()) : query;
            JSONObject body = new JSONObject(true);
            body.put("query", text + suffix);
            body.put("count", SEARCH_RESULTS);
            body.put("ori_question", question);
            body.put("need_content", false);
            JSONObject summary = new JSONObject(true);
            summary.put("side", side.name);
            summary.put("kind", "search");
            summary.put("query", text + suffix);
            Reply reply = post(base + "/v1/tools/search", toolKey, body, SEARCH_CALL_MS, true);
            summary.put("status", reply.status);
            summary.put("ms", reply.ms);
            JSONArray results = null;
            if (reply.ok()) {
                JSONObject parsed = parseObject(reply.text);
                results = parsed == null ? null : parsed.getJSONArray("results");
            }
            if (results == null) {
                lastSearchError.set("API_HTTP_" + reply.status);
            } else {
                searchesOk.incrementAndGet();
                summary.put("count", results.size());
                JSONArray top = new JSONArray();
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    JSONObject result = results.getJSONObject(i);
                    JSONObject brief = new JSONObject(true);
                    brief.put("title", result.getString("title"));
                    brief.put("url", result.getString("url"));
                    brief.put("date", beijingDate(result.getString("date")));
                    brief.put("rerank", result.get("rerank_score"));
                    top.add(brief);
                }
                summary.put("results", top);
            }
            requests.add(summary);
            record("deepseek-search", summary);
            return results;
        }

        private JSONObject fetch(String url) {
            if (gpt()) return fetchProgram(url);
            JSONObject body = new JSONObject(true);
            body.put("url", url);
            Reply reply = post(base + "/v1/tools/fetch", toolKey, body, FETCH_CALL_MS, true);
            JSONObject summary = new JSONObject(true);
            summary.put("kind", "fetch");
            summary.put("url", url);
            summary.put("status", reply.status);
            summary.put("ms", reply.ms);
            JSONObject parsed = reply.ok() ? parseObject(reply.text) : null;
            String content = parsed == null ? null : parsed.getString("content");
            if (!blank(content)) {
                fetchesOk.incrementAndGet();
                summary.put("chars", content.length());
                if (content.length() > PAGE_CHARS) {
                    int half = PAGE_CHARS / 2;
                    content = content.substring(0, half) + "\n…（中间省略）…\n" + content.substring(content.length() - half);
                }
                summary.put("content", content);
            }
            return summary;
        }

        /** One model call; two failures in a row, or the deadline, end the question as an unknown outcome. */
        private JSONObject ask(Side side, String kind, String prompt) {
            if (gpt()) return askGptSide(side, kind, prompt);
            JSONObject body = new JSONObject(true);
            body.put("model", side.model);
            body.put("messages", List.of(Map.of("role", "user", "content", prompt)));
            Reply reply = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                reply = post(side.entry.getApiUrl(), side.entry.getApiKey(), body, MODEL_CALL_MS, false);
                if (callLog != null) {
                    callLog.recordApiCall(side.model, reply.ms, reply.ok() ? "ok" : "http_" + reply.status, body, reply.text);
                }
                if (reply.ok()) break;
                if (attempt == 0) pause();
            }
            JSONObject summary = new JSONObject(true);
            summary.put("side", side.name);
            summary.put("kind", kind);
            summary.put("model", side.model);
            summary.put("status", reply.status);
            summary.put("ms", reply.ms);
            if (!reply.ok()) {
                requests.add(summary);
                throw new SideFailed(side.model + " failed: " + reply.status);
            }
            JSONObject response = parseObject(reply.text);
            JSONObject usage = response == null ? null : response.getJSONObject("usage");
            if (usage != null) {
                summary.put("promptTokens", usage.getInteger("prompt_tokens"));
                summary.put("completionTokens", usage.getInteger("completion_tokens"));
            }
            requests.add(summary);
            try {
                String content = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
                return parseObject(content);
            } catch (RuntimeException unreadable) {
                return null;
            }
        }

        /** A balance error stops everything at once; other failures are retried once when {@code retry} is set. */
        private Reply post(String url, String key, JSONObject body, long callMs, boolean retry) {
            if (gpt() && !allowedGptUrl(url)) throw new SideFailed("DeepSeek is disabled in gpt mode");
            Reply reply = null;
            for (int attempt = 0; attempt < (retry ? 2 : 1); attempt++) {
                long remaining = remaining();
                Request.Builder request = new Request.Builder().url(url)
                        .post(RequestBody.create(body.toJSONString(), JSON_TYPE));
                if (!blank(key)) request.header("Authorization", "Bearer " + key.trim());
                long started = clock.millis();
                OkHttpClient bounded = client.newBuilder().callTimeout(Math.min(callMs, remaining), TimeUnit.MILLISECONDS)
                        .followRedirects(!gpt()).followSslRedirects(!gpt())
                        .readTimeout(Math.min(callMs, remaining), TimeUnit.MILLISECONDS).build();
                try (Response response = bounded.newCall(request.build()).execute()) {
                    String text = response.body() == null ? null : response.body().string();
                    reply = new Reply(String.valueOf(response.code()), clock.millis() - started, text);
                } catch (Exception failure) {
                    reply = new Reply("error", clock.millis() - started, null);
                }
                if (!gpt() && "402".equals(reply.status)) throw new BalanceExhausted();
                if (reply.ok() || reply.status.startsWith("4")) break;
                if (attempt == 0 && retry) pause();
            }
            return reply;
        }

        private void record(String model, JSONObject summary) {
            if (callLog == null) return;
            try {
                String status = summary.getString("status");
                callLog.record(gpt() ? UNPAID_CHANNEL : MeetingCallLogService.CHANNEL_API_SEARCH, model, summary.getLongValue("ms"),
                        "retry_wait".equals(summary.getString("kind")) ? status : "200".equals(status) ? "ok" : "http_" + status,
                        null, null, null, summary.getInteger("promptChars"), summary.getInteger("completionChars"));
            } catch (RuntimeException accountingFailure) {
                // Usage accounting must never change a search outcome.
            }
        }

        private void pause() {
            sleeper.accept(Math.min(RETRY_WAIT_MS, remaining()));
        }

        private long remaining() {
            if (Thread.currentThread().isInterrupted()) throw new SideFailed("interrupted");
            long remaining = deadline - clock.millis();
            if (remaining <= 0) throw new SideFailed("deadline passed");
            return remaining;
        }

        /** Busy HTTP responses spend time, not the allowance for consecutive ordinary failures. */
        private final class Retry {
            private int failures;
            private long busyWait = BUSY_WAIT_MS;

            boolean again(JSONObject failed, boolean busyAllowed) {
                String status = failed.getString("status");
                if (busyAllowed && ("503".equals(status) || "500".equals(status) || "429".equals(status))) {
                    failures = 0;
                    long wait = Math.min(busyWait, remaining());
                    long started = clock.millis();
                    JSONObject summary = new JSONObject(true);
                    summary.put("side", failed.getString("side"));
                    summary.put("kind", "retry_wait");
                    summary.put("requestKind", failed.getString("kind"));
                    summary.put("model", failed.getString("model"));
                    summary.put("query", failed.getString("query"));
                    summary.put("status", "busy_wait_http_" + status);
                    try {
                        sleeper.accept(wait);
                    } finally {
                        summary.put("ms", Math.max(0, clock.millis() - started));
                        requests.add(summary);
                        record(summary.getString("model"), summary);
                    }
                    remaining();
                    busyWait = Math.min(MAX_BUSY_WAIT_MS, busyWait * 2);
                    return true;
                }
                busyWait = BUSY_WAIT_MS;
                if (++failures == 2) return false;
                pause();
                return true;
            }
        }
    }

    private static final class Reply {
        final String status;
        final long ms;
        final String text;

        Reply(String status, long ms, String text) {
            this.status = status;
            this.ms = ms;
            this.text = text;
        }

        boolean ok() {
            return status.startsWith("2") && text != null;
        }
    }
}
