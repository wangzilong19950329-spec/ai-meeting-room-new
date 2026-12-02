package com.aimeeting.room.service;

import com.aimeeting.room.dto.RoundtableV2ViewVO;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Peer prompts follow the replay protocol; projections use durable stage records only. */
final class CruxPeerDiscussion {
    static final String REVIEW = "PEER_REVIEW_";
    static final String RESPONSE = "PEER_RESPONSE";
    static final String ESTIMATE = "PEER_REESTIMATE";
    private static final String FACT_RULE = "仅使用下方可见底稿。F为已核实陈述；L是线索，未交叉核实；G只有问题，是缺口，不代表已有答案。不要联网或调用工具。\n";
    private static final List<String> CLASSES = List.of("未审", "经审查成立", "经审查修正", "未回应", "最终分歧");

    private CruxPeerDiscussion() { }

    static List<String> targets(JSONObject answer) {
        List<String> targets = new ArrayList<>();
        targets.add("M" + answer.getLong("memberId") + "-O");
        JSONArray drivers = answer.getJSONArray("drivers");
        for (int d = 0; drivers != null && d < drivers.size(); d++) targets.add("M" + answer.getLong("memberId") + "-D" + (d + 1));
        return targets;
    }

    static String answerText(JSONObject answer, JSONObject outcome) {
        if (answer.getString("rawText") != null) return answer.getString("rawText");
        StringBuilder text = new StringBuilder("【结果题】");
        JSONObject choice = answer.getJSONArray("answers").getJSONObject(0);
        for (Object raw : outcome.getJSONArray("options")) {
            JSONObject bin = (JSONObject) raw;
            text.append(bin.getString("label")).append('：').append(choice.getJSONObject("probabilities").getDoubleValue(bin.getString("id")) * 100).append("%　");
        }
        text.append("\n理由：");
        JSONArray reasons = choice.getJSONArray("reasons");
        for (Object raw : reasons == null ? new JSONArray() : reasons) text.append(((JSONObject) raw).getString("text")).append('\n');
        JSONArray drivers = answer.getJSONArray("drivers");
        for (int d = 0; drivers != null && d < drivers.size(); d++) {
            JSONObject driver = drivers.getJSONObject(d);
            text.append("\n【驱动 ").append(d + 1).append('】').append(driver.getString("claim"))
                    .append("\n依据：").append(driver.getString("basis") == null ? "未记录依据正文" : driver.getString("basis"))
                    .append("\n事实编号：").append(driver.getJSONArray("factIds"))
                    .append("\n我的预测：").append(driver.getString("prediction"))
                    .append("\n什么情况说明我错了：").append(driver.getString("falsifier"))
                    .append("\n对结果题的影响：").append(driver.getString("outcomeImpact"))
                    .append("\n重要性：").append(driver.get("importance")).append('\n');
        }
        return text.toString();
    }

    static String reviewPrompt(JSONObject answer, JSONObject outcome, String facts) {
        List<String> targets = targets(answer);
        return "请以你的专业视角审查成员的完整答案，包括结果题理由及每个驱动。\n"
                + "审查事实是否读对、事实是否支持结论、推理是否跳步或跨期限、口径是否一致，以及是否有其他解释。独立判断，不要求找出问题，也不因预测方向相同就跳过推理审查。\n"
                + FACT_RULE + "结果题整体及每个驱动各写一个审查块，目标编号恰好各出现一次。编号映射：结果题概率及理由对应 " + targets.get(0)
                + "；驱动依次对应 " + targets.subList(1, targets.size()) + "。\n"
                + "结论只写没问题或有问题；有问题时选择一种问题类型（事实读错／事实撑不住结论／跳步或跨期限／口径偷换／有别的解释／其他），并在说明中引用完整事实编号。没问题时可简短说明。只输出分段中文，不输出JSON或代码围栏。\n"
                + "格式：\n【审查 " + targets.get(0) + "】结论：没问题／有问题\n问题类型：（有问题时填写一种）\n说明：（有问题时须解释并引用事实编号）\n"
                + "（按实际驱动继续，覆盖全部驱动，不写占位符）\n\n被审查成员的完整答案：\n" + answerText(answer, outcome) + "\n\n" + facts;
    }

    static String responsePrompt(JSONObject answer, JSONObject outcome, JSONArray opinions, String facts) {
        return "以下是你先前的完整答案及同事意见，请逐条判断。\n" + FACT_RULE
                + "每条意见恰好回应一次，选择“承认”“部分承认”或“坚持”，理由必须引用完整事实编号。部分承认须用“保留：”明确保留的具体内容，并在理由中说明接受什么。不要求同意意见，不重写整份答案。\n"
                + "只输出分段中文，不输出JSON或代码围栏。格式如下，覆盖1至" + opinions.size() + "：\n【回应 1】承认／部分承认／坚持\n理由：……（引用事实编号）\n保留：（仅部分承认时必填，明确保留什么）\n\n"
                + "你先前的完整答案：\n" + answerText(answer, outcome) + "\n\n" + facts + "\n\n同事意见：\n" + opinionsText(opinions);
    }

    static String estimatePrompt(JSONObject answer, JSONObject outcome, JSONObject response, String facts) {
        List<Integer> required = new ArrayList<>();
        for (Object raw : response.getJSONArray("items")) {
            JSONObject item = (JSONObject) raw;
            if (List.of("承认", "部分承认").contains(item.getString("response"))) required.add(item.getInteger("number"));
        }
        StringBuilder format = new StringBuilder("【结果题】");
        StringBuilder changes = new StringBuilder("变化：");
        for (Object raw : outcome.getJSONArray("options")) {
            String label = ((JSONObject) raw).getString("label");
            format.append(label).append("：x%　");
            changes.append(label).append(" 0　");
        }
        return "请以你的专业视角，在阅读自己对同事意见的回应后，重新估计结果题五档概率。\n不强制改变概率。" + FACT_RULE
                + "输出【结果题】五档百分比，每档0–100%，合计100±1；理由引用完整事实编号，并说明本次变化与同事意见或事实的联系。\n"
                + "随后对每条承认或部分承认意见写一个【影响 n】块，明确它让哪几档增加或减少多少个百分点，或解释为什么五档不变；部分承认时保留的部分也应与影响说明一致。所需影响编号为"
                + required + "，每个恰好一次；不要给坚持的意见增加影响块。若列表为空则只输出结果题。\n"
                + "每个影响块必须先写一行“变化：”，按结果题顺序写全五个中文区间和有符号的百分点变化，再写解释。重合意见仅首条计数，后续全零并指明合并入哪一条影响。各条变化之和须对应本次相对盲答的逐档变化。\n"
                + "只输出分段中文，不输出JSON或代码围栏，格式：\n" + format + "\n理由：……（引用事实编号）\n【影响 n】\n" + changes + "\n解释变化或不变的原因。\n\n"
                + "你先前的完整答案：\n" + answerText(answer, outcome) + "\n\n你收到的同事意见：\n" + opinionsText(response.getJSONArray("opinions"))
                + "\n你对这些意见的完整回应：\n" + (response.getBooleanValue("failed") ? "未回应（回应格式校验失败）" : response.getString("rawText")) + "\n\n" + facts;
    }

    private static String opinionsText(JSONArray opinions) {
        StringBuilder text = new StringBuilder();
        for (Object raw : opinions) {
            JSONObject item = (JSONObject) raw;
            text.append("同事意见 ").append(item.getIntValue("number")).append('（').append(item.getString("targetId")).append("）\n")
                    .append(item.getString("explanation")).append("\n问题类型：").append(item.getString("problemType")).append("\n\n");
        }
        return text.toString();
    }

    static JSONArray opinions(long meetingId, long authorId, JSONArray reviews) {
        List<Object> opinions = new ArrayList<>();
        for (Object raw : reviews) {
            JSONObject review = (JSONObject) raw;
            if (review.getBooleanValue("failed") || review.getLongValue("authorId") != authorId) continue;
            for (Object value : review.getJSONArray("items")) {
                JSONObject item = (JSONObject) value;
                if (!"有问题".equals(item.getString("conclusion"))) continue;
                JSONObject opinion = JSON.parseObject(item.toJSONString());
                opinion.put("authorId", authorId);
                opinion.put("reviewerMemberId", review.get("reviewerMemberId"));
                opinion.put("reviewerModel", review.get("reviewerModel"));
                opinions.add(opinion);
            }
        }
        Collections.shuffle(opinions, new Random(Long.rotateLeft(meetingId, 32) ^ authorId));
        for (int n = 0; n < opinions.size(); n++) ((JSONObject) opinions.get(n)).put("number", n + 1);
        return new JSONArray(opinions);
    }

    static void project(long meetingId, RoundtableV2ViewVO view) {
        if (view.getPeerReviews().isEmpty() && view.getPeerReestimates().isEmpty()) return;
        Map<String, String> classes = new LinkedHashMap<>();
        for (Object raw : view.getAnswers()) {
            JSONObject answer = (JSONObject) raw;
            if (answer.getBooleanValue("skipped")) continue;
            for (String target : targets(answer)) classes.put(target, "未审");
        }
        for (Object raw : view.getPeerReviews()) {
            JSONObject review = (JSONObject) raw;
            if (!review.getBooleanValue("failed")) for (Object item : review.getJSONArray("items")) {
                classes.put(((JSONObject) item).getString("targetId"), "经审查成立");
            }
        }
        for (Object raw : view.getAnswers()) {
            JSONObject author = (JSONObject) raw;
            long authorId = author.getLongValue("memberId");
            JSONObject response = byAuthor(view.getPeerResponses(), authorId);
            JSONObject estimate = byAuthor(view.getPeerReestimates(), authorId);
            JSONArray opinions = response == null ? opinions(meetingId, authorId, view.getPeerReviews()) : response.getJSONArray("opinions");
            for (Object value : opinions) {
                JSONObject opinion = (JSONObject) value;
                JSONObject replied = response == null || response.getBooleanValue("failed") ? null : byNumber(response.getJSONArray("items"), opinion.getIntValue("number"));
                JSONObject influence = estimate == null || estimate.getBooleanValue("fallback") ? null : byNumber(estimate.getJSONArray("influences"), opinion.getIntValue("number"));
                String stance = replied == null ? "未回应" : replied.getString("response");
                JSONObject row = new JSONObject(true);
                for (String key : List.of("reviewerMemberId", "reviewerModel", "authorId", "targetId", "problemType", "explanation")) row.put(key, opinion.get(key));
                row.put("response", stance);
                row.put("kept", replied == null ? null : replied.get("kept"));
                row.put("responseReason", replied == null ? null : replied.get("reason"));
                row.put("changes", influence == null ? null : influence.get("changes"));
                row.put("influenceText", influence == null ? null : influence.get("text"));
                view.getCritiqueLedger().add(row);
                String target = opinion.getString("targetId");
                String category = "坚持".equals(stance) ? "最终分歧" : "未回应".equals(stance) ? "未回应" : "经审查修正";
                if (CLASSES.indexOf(category) > CLASSES.indexOf(classes.get(target))) classes.put(target, category);
            }
        }
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            JSONObject row = new JSONObject(true);
            row.put("targetId", entry.getKey());
            row.put("classification", entry.getValue());
            view.getTargetClasses().add(row);
        }
    }

    private static JSONObject byNumber(JSONArray items, int number) {
        for (Object raw : items == null ? new JSONArray() : items) if (((JSONObject) raw).getIntValue("number") == number) return (JSONObject) raw;
        return null;
    }

    static JSONObject byAuthor(JSONArray items, long author) {
        for (Object raw : items) if (((JSONObject) raw).getLongValue("authorId") == author) return (JSONObject) raw;
        return null;
    }
}
