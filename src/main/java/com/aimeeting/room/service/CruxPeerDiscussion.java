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
import java.util.Objects;
import java.util.Random;

/** Peer prompts follow the replay protocol; projections use durable stage records only. */
final class CruxPeerDiscussion {
    static final String REVIEW = "PEER_REVIEW_";
    static final String RESPONSE = "PEER_RESPONSE";
    static final String ESTIMATE = "PEER_REESTIMATE";
    static final String REPLY = "PEER_REPLY_";
    static final String RED_TEAM = "PEER_RED_TEAM";
    static final String RED_SOURCE = "红队";
    static final String RED_SYSTEM = "你是红队审查员，不是议员。请独立审查共同判断及合并概率，不预设必须居中或偏离基准。";
    private static final List<String> REPLY_FIELDS = List.of("reply", "replyReason", "disputeType", "observable", "reviewerPrediction", "resolvingData");
    private static final String FACT_RULE = "仅使用下方可见底稿。F为已核实陈述；L是线索，未交叉核实；G只有问题，是缺口，不代表已有答案。不要联网或调用工具。\n";
    private static final List<String> CLASSES = List.of("未审", "经审查成立", "经审查修正", "未回应", "最终分歧");
    /**
     * Author responses that go back to the reviewer, stored on each response record. User request 2026-12-05: a
     * partial concession is answered on its retained part as well. A response stored without it only sent 坚持.
     */
    static final List<String> REPLY_STANCES = List.of("坚持", "部分承认");
    private static final List<String> OLD_REPLY_STANCES = List.of("坚持");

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

    static JSONObject redTeamState(String model) {
        JSONObject state = new JSONObject(true);
        state.put("model", model == null ? "" : model.strip());
        state.put("failed", false);
        state.put("reason", state.getString("model").isEmpty() ? "未设红队" : "待审查");
        state.put("blocks", new JSONArray());
        return state;
    }

    static String redTeamPrompt(JSONArray answers, JSONObject outcome, JSONObject pooled, String facts) {
        StringBuilder text = new StringBuilder();
        for (Object raw : answers) {
            JSONObject answer = (JSONObject) raw;
            if (answer.getBooleanValue("skipped")) continue;
            List<String> targets = targets(answer);
            text.append("议员 M").append(answer.getLong("memberId")).append(" 的完整盲答；结果题对应 ")
                    .append(targets.get(0)).append("，驱动依次对应 ").append(targets.subList(1, targets.size())).append("：\n")
                    .append(answerText(answer, outcome)).append("\n\n");
        }
        return "请审查至少两位议员共有的相同判断或同一推理步骤，不只检查个别驱动。\n"
                + "对合并结果题作对称审查：为什么合并概率偏离历史分布等基准？为什么概率靠近中间，是否被共同保守假设挤向居中？"
                + "两个方向分别判断，不要求必须发现问题，也不强制分布向任一方向变化。\n" + FACT_RULE
                + "【红队 结果题-偏离】和【红队 结果题-居中】各恰好一次；结论只写没问题或有问题。"
                + "有问题时须写问题类型和说明，引用完整事实编号；没问题时可简短说明。\n"
                + "共同判断可以零个或多个，按【红队 共同判断 n】分别编号且不重复，不写结论行。"
                + "每个共同块用“涉及：”列出至少两位不同议员的已有 O 或 D 目标，用顿号分隔，同一块内不能重复目标；须写问题类型和说明。\n"
                + "问题类型只选一种：事实读错／事实撑不住结论／跳步或跨期限／口径偷换／有别的解释／其他。"
                + "只输出分节中文，不输出JSON或代码围栏。格式：\n"
                + "【红队 结果题-偏离】结论：没问题／有问题\n问题类型：……\n说明：……（引用事实编号）\n"
                + "【红队 结果题-居中】结论：没问题／有问题\n问题类型：……\n说明：……（引用事实编号）\n"
                + "【红队 共同判断 n】涉及：M<id>-Dk、M<id>-Dj\n问题类型：……\n说明：……（引用事实编号）\n\n"
                + text + "盲答合并分布：\n" + JSON.toJSONString(pooled) + "\n\n" + facts;
    }

    /** Expand blocks without collapsing distinct critiques of the same target. */
    static JSONArray redTeamReviews(JSONObject redTeam, JSONArray answers) {
        JSONArray reviews = new JSONArray();
        if (redTeam == null || redTeam.getBooleanValue("failed") || redTeam.getJSONArray("blocks") == null) return reviews;
        for (Object raw : answers) {
            JSONObject answer = (JSONObject) raw;
            if (answer.getBooleanValue("skipped")) continue;
            List<String> targets = targets(answer);
            JSONArray items = new JSONArray();
            for (Object value : redTeam.getJSONArray("blocks")) {
                JSONObject block = (JSONObject) value;
                for (Object target : block.getJSONArray("targetIds")) {
                    if (!targets.contains(target)) continue;
                    JSONObject item = new JSONObject(true);
                    item.put("targetId", target);
                    item.put("conclusion", block.getString("conclusion") == null ? "有问题" : block.getString("conclusion"));
                    item.put("problemType", block.get("problemType"));
                    item.put("explanation", block.get("explanation"));
                    item.put("source", RED_SOURCE);
                    item.put("blockName", block.get("name"));
                    items.add(item);
                }
            }
            if (items.isEmpty()) continue;
            JSONObject review = new JSONObject(true);
            review.put("authorId", answer.get("memberId"));
            review.put("reviewerMemberId", null);
            review.put("reviewerModel", redTeam.get("model"));
            review.put("items", items);
            reviews.add(review);
        }
        return reviews;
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

    static List<String> replyStances(JSONObject response) {
        JSONArray stored = response == null ? null : response.getJSONArray("replyStances");
        return stored == null ? OLD_REPLY_STANCES : stored.toJavaList(String.class);
    }

    static JSONArray replyOpinions(JSONObject response, Long reviewerId, String model, String source) {
        JSONArray opinions = new JSONArray();
        if (response == null || response.getBooleanValue("failed")) return opinions;
        List<String> stances = replyStances(response);
        for (Object raw : response.getJSONArray("opinions")) {
            JSONObject opinion = (JSONObject) raw;
            if (!Objects.equals(reviewerId, opinion.getLong("reviewerMemberId")) || !Objects.equals(model, opinion.getString("reviewerModel"))) continue;
            if (!Objects.equals(source, opinion.getString("source"))) continue;
            JSONObject answer = byNumber(response.getJSONArray("items"), opinion.getIntValue("number"));
            if (answer == null || !stances.contains(answer.getString("response"))) continue;
            JSONObject item = JSON.parseObject(opinion.toJSONString());
            item.put("opinionNumber", opinion.get("number"));
            item.put("number", opinions.size() + 1);
            item.put("response", answer.get("response"));
            item.put("responseReason", answer.get("reason"));
            if (answer.getString("kept") != null) item.put("kept", answer.get("kept"));
            opinions.add(item);
        }
        return opinions;
    }

    /** The wording of the 2026-12-05 meeting-108 experiment (controls 10/10, 23 real partial concessions). */
    static String replyPrompt(JSONObject answer, JSONObject outcome, JSONArray opinions, String facts) {
        StringBuilder text = new StringBuilder();
        for (Object raw : opinions) {
            JSONObject item = (JSONObject) raw;
            text.append("答复 ").append(item.getIntValue("number")).append('（').append(item.getString("targetId")).append("）\n")
                    .append("你的原质疑：").append(item.getString("explanation"))
                    .append("\n问题类型：").append(item.getString("problemType"))
                    .append("\n作者回应：").append(item.getString("response"))
                    .append("\n作者理由：").append(item.getString("responseReason")).append('\n');
            if ("部分承认".equals(item.getString("response"))) text.append("作者保留：").append(item.getString("kept")).append('\n');
            text.append('\n');
        }
        return "作者对你的以下质疑没有完全承认（坚持或部分承认）。请结合原文和作者理由，对每一项作一次答复，不要求继续坚持。\n"
                + "作者部分承认时，只判断作者保留的部分：保留部分站得住就撤回；保留部分仍有你质疑的问题，或带来新的问题，才仍坚持。\n"
                + FACT_RULE
                + "每个编号恰好一次，只选撤回或仍坚持；理由必须引用可见的完整事实编号。\n"
                + "仍坚持时，分歧类型只选事实口径、推理或预测。数字、单位、口径等纯事实争执归为事实口径，待来源核对；不要冒充预测争议。\n"
                + "只有双方在同一可观察量、同一窗口上作出互斥预测时才选预测，并明确可观察量、我的预测和判定数据。"
                + "判定数据用一行写明数据名称、发布方和可判定日期，日期用YYYY-MM-DD；不要把普通概率差异说成互斥。\n"
                + "撤回不写分歧类型；非预测不写预测字段。只输出分段中文，不输出JSON或代码围栏。格式：\n"
                + "【答复 n】撤回／仍坚持\n理由：……（引用事实编号）\n分歧类型：事实口径／推理／预测\n可观察量：……\n我的预测：……\n"
                + "判定数据：数据名称；发布方：……；可判定日期：YYYY-MM-DD\n\n"
                + "作者的完整答案：\n" + answerText(answer, outcome) + "\n\n" + facts + "\n\n待答复的未完全承认项：\n" + text;
    }

    static void replyConsequences(JSONObject reply, JSONObject answer) {
        JSONArray cruxes = new JSONArray(), sourceChecks = new JSONArray();
        if (!reply.getBooleanValue("failed")) for (Object raw : reply.getJSONArray("items")) {
            JSONObject item = (JSONObject) raw;
            if (!"仍坚持".equals(item.getString("reply"))) continue;
            JSONObject opinion = byNumber(reply.getJSONArray("opinions"), item.getIntValue("number"));
            JSONObject row = new JSONObject(true);
            for (String key : List.of("authorId", "reviewerMemberId", "reviewerModel", "targetId", "problemType", "explanation", "response", "responseReason", "kept"))
                if (opinion.containsKey(key)) row.put(key, opinion.get(key));
            copySource(opinion, row);
            for (String key : REPLY_FIELDS) row.put(key, item.get(key));
            if ("事实口径".equals(item.getString("disputeType"))) sourceChecks.add(row);
            else if ("预测".equals(item.getString("disputeType"))) {
                int target = targets(answer).indexOf(item.getString("targetId"));
                row.put("authorPrediction", target == 0 ? answer.getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities")
                        : answer.getJSONArray("drivers").getJSONObject(target - 1).getString("prediction"));
                cruxes.add(row);
            }
        }
        reply.put("cruxes", cruxes);
        reply.put("sourceChecks", sourceChecks);
    }

    static void project(long meetingId, RoundtableV2ViewVO view) {
        JSONArray reviews = new JSONArray(new ArrayList<>(view.getPeerReviews()));
        reviews.addAll(redTeamReviews(view.getRedTeam(), view.getAnswers()));
        if (reviews.isEmpty() && view.getPeerReestimates().isEmpty()) return;
        for (Object raw : view.getPeerReplies()) {
            JSONObject reply = (JSONObject) raw;
            if (reply.getBooleanValue("failed")) continue;
            if (reply.getJSONArray("cruxes") != null) view.getCruxes().addAll(reply.getJSONArray("cruxes"));
            if (reply.getJSONArray("sourceChecks") != null) view.getSourceChecks().addAll(reply.getJSONArray("sourceChecks"));
        }
        Map<String, String> classes = new LinkedHashMap<>();
        for (Object raw : view.getAnswers()) {
            JSONObject answer = (JSONObject) raw;
            if (answer.getBooleanValue("skipped")) continue;
            for (String target : targets(answer)) classes.put(target, "未审");
        }
        for (Object raw : reviews) {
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
            JSONArray opinions = response == null ? opinions(meetingId, authorId, reviews) : response.getJSONArray("opinions");
            for (Object value : opinions) {
                JSONObject opinion = (JSONObject) value;
                JSONObject replied = response == null || response.getBooleanValue("failed") ? null : byNumber(response.getJSONArray("items"), opinion.getIntValue("number"));
                JSONObject influence = estimate == null || estimate.getBooleanValue("fallback") ? null : byNumber(estimate.getJSONArray("influences"), opinion.getIntValue("number"));
                String stance = replied == null ? "未回应" : replied.getString("response");
                JSONObject row = new JSONObject(true);
                for (String key : List.of("reviewerMemberId", "reviewerModel", "authorId", "targetId", "problemType", "explanation")) row.put(key, opinion.get(key));
                copySource(opinion, row);
                row.put("response", stance);
                row.put("kept", replied == null ? null : replied.get("kept"));
                row.put("responseReason", replied == null ? null : replied.get("reason"));
                row.put("changes", influence == null ? null : influence.get("changes"));
                row.put("influenceText", influence == null ? null : influence.get("text"));
                if (response != null && replyStances(response).contains(stance)) {
                    JSONObject reply = reviewerReply(view.getPeerReplies(), opinion);
                    // Old completed meetings have no reply checkpoint and retain their original meaning.
                    if (reply != null) {
                        JSONObject item = null;
                        if (!reply.getBooleanValue("failed")) for (Object rawReply : reply.getJSONArray("items")) {
                            JSONObject candidate = (JSONObject) rawReply;
                            if (candidate.getIntValue("opinionNumber") == opinion.getIntValue("number")) item = candidate;
                        }
                        if (item == null) row.put("reply", "未答复");
                        else for (String key : REPLY_FIELDS) row.put(key, item.get(key));
                    }
                }
                view.getCritiqueLedger().add(row);
                String target = opinion.getString("targetId");
                // A withdrawn partial concession means the kept part stands: the target was still revised.
                String reply = row.getString("reply");
                String category = "撤回".equals(reply) ? ("部分承认".equals(stance) ? "经审查修正" : "经审查成立")
                        : "坚持".equals(stance) || ("部分承认".equals(stance) && "仍坚持".equals(reply)) ? "最终分歧"
                        : "未回应".equals(stance) ? "未回应" : "经审查修正";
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

    private static JSONObject reviewerReply(JSONArray replies, JSONObject opinion) {
        for (Object raw : replies) {
            JSONObject reply = (JSONObject) raw;
            if (Objects.equals(reply.getLong("authorId"), opinion.getLong("authorId"))
                    && Objects.equals(reply.getLong("reviewerMemberId"), opinion.getLong("reviewerMemberId"))
                    && Objects.equals(reply.getString("source"), opinion.getString("source"))
                    && Objects.equals(reply.getString("reviewerModel"), opinion.getString("reviewerModel"))) return reply;
        }
        return null;
    }

    private static void copySource(JSONObject from, JSONObject to) {
        for (String key : List.of("source", "blockName")) if (from.containsKey(key)) to.put(key, from.get(key));
    }

    static JSONObject byNumber(JSONArray items, int number) {
        for (Object raw : items == null ? new JSONArray() : items) if (((JSONObject) raw).getIntValue("number") == number) return (JSONObject) raw;
        return null;
    }

    static JSONObject byAuthor(JSONArray items, long author) {
        for (Object raw : items) if (((JSONObject) raw).getLongValue("authorId") == author) return (JSONObject) raw;
        return null;
    }
}
