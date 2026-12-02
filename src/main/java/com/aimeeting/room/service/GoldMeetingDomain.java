package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Spot gold in US dollars (Eastmoney 122.XAU): a gold-price topic gets the latest close, a reference class and
 * the same program-built outcome question as a stock, judged and scored at expiry on the same series.
 */
@Component
public class GoldMeetingDomain implements MeetingDomain {

    private static final String SERIES = "XAU";
    /** About five years of daily bars for the reference class. */
    private static final int HISTORY_BARS = 1300;
    private static final String SOURCE = "东方财富";
    private static final String PRICE_CALIBER = "东方财富现货黄金 XAU/USD";
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * The bar dated D closes around 06:15 on D+1 Beijing time in winter and an hour earlier in summer, so the
     * session a moment belongs to is the date seven hours before it. Only bars dated before that session are final.
     */
    private static final int SESSION_ROLLOVER_HOURS = 7;

    private final EastmoneyMarketDataService eastmoney;
    private final Clock clock;

    @Autowired
    public GoldMeetingDomain(EastmoneyMarketDataService eastmoney) {
        this(eastmoney, Clock.system(MARKET_ZONE));
    }

    GoldMeetingDomain(EastmoneyMarketDataService eastmoney, Clock clock) {
        this.eastmoney = eastmoney;
        this.clock = clock;
    }

    /** A stock named on the same card wins: its question is about that company, not about the gold price. */
    @Override
    public boolean appliesTo(JSONObject issueCard) {
        return issueCard != null && SERIES.equals(issueCard.getString("priceSeries"))
                && StockMeetingDomain.normalizeStock(issueCard.getJSONObject("stock")) == null;
    }

    @Override
    public String issueCardHint() {
        return "如果议题是现货黄金（国际金价、伦敦金、XAU）的价格走势，priceSeries 写 \"XAU\"，否则写 null；"
                + "人民币金价（沪金、上海金）不算，具体公司或 ETF 按股票处理。写了 XAU，系统会自动提供最新收盘价和近五年的历史参照，"
                + "并生成“未来 N 个交易日收益率”的结果区间题：取证题不要再问最新金价和历史涨跌分布，"
                + "子问题不要再问金价涨跌方向或幅度，只拆推动走势的驱动因素。";
    }

    @Override
    public String issueCardField() {
        return "\"priceSeries\":null";
    }

    @Override
    public void normalizeIssueCard(JSONObject raw, JSONObject normalized) {
        String series = raw.getString("priceSeries");
        if (series != null && SERIES.equalsIgnoreCase(series.trim())) normalized.put("priceSeries", SERIES);
    }

    @Override
    public DomainEvidence evidence(JSONObject issueCard) {
        List<JSONObject> facts = new ArrayList<>();
        int horizon = issueCard.getIntValue("horizonTradingDays");
        String label = "历史参照数据（现货黄金 XAU/USD，展望" + horizon + "个交易日）";
        List<Map<String, Object>> bars;
        try {
            bars = settledHistory();
        } catch (RuntimeException unavailable) {
            facts.add(gap(label, "EASTMONEY_XAU_UNAVAILABLE: " + unavailable.getMessage()));
            return new DomainEvidence(facts, null);
        }
        List<BigDecimal> closes = new ArrayList<>();
        String firstDate = null;
        String lastDate = null;
        for (Map<String, Object> bar : bars) {
            BigDecimal close = PriceSeriesOutcome.decimal(bar.get("close"));
            if (close == null || close.signum() <= 0) continue;
            closes.add(close);
            if (firstDate == null) firstDate = PriceSeriesOutcome.text(bar.get("date"));
            lastDate = PriceSeriesOutcome.text(bar.get("date"));
        }
        if (!closes.isEmpty()) facts.add(closeFact(closes.get(closes.size() - 1), lastDate));
        // A review keeps the original expiry: it forecasts from the latest close over the trading days left.
        JSONObject reviewOf = issueCard.getJSONObject("reviewOf");
        if (reviewOf != null && reviewOf.getString("baseDate") != null) {
            int base = PriceSeriesOutcome.indexOf(bars, reviewOf.getString("baseDate"));
            if (base < 0) {
                facts.add(gap(label, "REVIEW_BASE_DATE_MISSING: " + reviewOf.getString("baseDate")));
                return new DomainEvidence(facts, null);
            }
            horizon = reviewOf.getIntValue("horizonTradingDays") - (bars.size() - 1 - base);
            if (horizon <= 0) {
                facts.add(gap(label, "REVIEW_HORIZON_PASSED"));
                return new DomainEvidence(facts, null);
            }
        }
        if (horizon <= 0 || closes.size() < horizon + PriceSeriesOutcome.VOLATILITY_WINDOW + 1) {
            facts.add(gap(label, "HISTORY_TOO_SHORT: " + closes.size() + " bars"));
            return new DomainEvidence(facts, null);
        }
        facts.add(referenceFact(closes, horizon, firstDate, lastDate));
        String title = "未来" + horizon + "个交易日现货黄金收益率（以" + lastDate + "收盘价为起点，美元计价）";
        return new DomainEvidence(facts, PriceSeriesOutcome.question(closes, horizon, firstDate, lastDate, title));
    }

    @Override
    public OutcomeObservation observeOutcome(JSONObject issueCard, JSONObject outcomeQuestion) {
        if (!appliesTo(issueCard) || outcomeQuestion == null) return null;
        String baseDate = outcomeQuestion.getString("baseDate");
        int horizon = outcomeQuestion.getIntValue("horizonTradingDays");
        if (baseDate == null || horizon <= 0) return OutcomeObservation.unavailable("结果题缺少起点日期或展望期");
        List<Map<String, Object>> bars;
        try {
            bars = settledHistory();
        } catch (RuntimeException unavailable) {
            return OutcomeObservation.unavailable("EASTMONEY_XAU_UNAVAILABLE: " + unavailable.getMessage());
        }
        return PriceSeriesOutcome.observe(bars, baseDate, horizon, SOURCE, PRICE_CALIBER);
    }

    /**
     * The last five years up to the last final close: bars of the running session count neither as a day nor as
     * a close. The cut is made here because Eastmoney returns the whole series since 1992 however few are asked for.
     */
    private List<Map<String, Object>> settledHistory() {
        List<Map<String, Object>> bars = fetchHistory();
        if (bars == null) return List.of();
        String session = ZonedDateTime.now(clock).withZoneSameInstant(MARKET_ZONE).minusHours(SESSION_ROLLOVER_HOURS)
                .toLocalDate().toString();
        int end = bars.size();
        while (end > 0 && String.valueOf(bars.get(end - 1).get("date")).compareTo(session) >= 0) end--;
        return new ArrayList<>(bars.subList(Math.max(0, end - HISTORY_BARS), end));
    }

    /** Eastmoney's history endpoint drops connections now and then, so a failed fetch is tried once more. */
    private List<Map<String, Object>> fetchHistory() {
        try {
            return eastmoney.fetchSpotGoldDailyHistory(HISTORY_BARS);
        } catch (RuntimeException firstFailure) {
            return eastmoney.fetchSpotGoldDailyHistory(HISTORY_BARS);
        }
    }

    private static JSONObject closeFact(BigDecimal close, String date) {
        String shown = close.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String label = "现货黄金收盘价（" + date + "，XAU/USD 日K）";
        JSONObject fact = new JSONObject(true);
        fact.put("tier", "F");
        fact.put("question", label);
        fact.put("statement", label + "：" + shown + "美元/盎司");
        fact.put("value", shown);
        fact.put("unit", "美元/盎司");
        fact.put("period", date);
        fact.put("source", SOURCE);
        fact.put("singleSource", true);
        return fact;
    }

    /** The percentiles depend on the sample's trend, so the fact states the span and the total move next to them. */
    private static JSONObject referenceFact(List<BigDecimal> closes, int horizon, String firstDate, String lastDate) {
        double cumulative = (closes.get(closes.size() - 1).doubleValue() / closes.get(0).doubleValue() - 1) * 100;
        String label = "历史参照（" + firstDate + " 至 " + lastDate + "，共" + closes.size() + "个交易日，样本期累计涨跌 "
                + (cumulative > 0 ? "+" : "") + BigDecimal.valueOf(cumulative).setScale(2, RoundingMode.HALF_UP).toPlainString()
                + "%；滚动" + horizon + "个交易日涨跌幅，程序按东财现货黄金日K计算）";
        JSONObject fact = new JSONObject(true);
        fact.put("tier", "F");
        fact.put("question", label);
        fact.put("statement", label + "：" + PriceSeriesOutcome.rollingDistribution(closes, horizon));
        fact.put("source", SOURCE);
        fact.put("singleSource", true);
        fact.put("referenceClass", true);
        return fact;
    }

    private static JSONObject gap(String question, String reason) {
        JSONObject fact = new JSONObject(true);
        fact.put("tier", "G");
        fact.put("question", question);
        fact.put("reason", reason);
        return fact;
    }
}
