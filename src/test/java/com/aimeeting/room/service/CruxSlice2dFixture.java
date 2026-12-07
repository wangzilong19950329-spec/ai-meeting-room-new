package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Adds red-team scripts without changing the frozen provider harness. */
@ExtendWith(SpringExtension.class)
abstract class CruxSlice2dFixture extends CruxSlice2cFixture {
    static final String RED = "crux-peer-red-team";
    static final String RED_REWRITE = RED + "-rewrite";
    static final String RED_MODEL = "fixture-symmetric-red";
    static final String DEVIATION = "结果题-偏离", CENTER = "结果题-居中", SHARED = "共同判断 1";
    static final String CLEAN = "【红队 结果题-偏离】结论：没问题\n\n【红队 结果题-居中】结论：没问题\n";
    final Map<Issue, String> redBlocks = new LinkedHashMap<>();

    @BeforeEach
    void setUpRedTeam() { reply = this::redStage; }

    long redMeeting(String modelType, String... external) throws Exception {
        JSONObject request = request("CRUX");
        if (modelType != null) request.put("redTeamModelType", modelType);
        request.put("externalReviewerModelTypes", Arrays.asList(external));
        JSONObject response = postJson("/api/meetings", request);
        assertOk(response);
        long id = response.getLongValue("data");
        seedInputs(id, visibleFacts());
        chinese = true;
        return id;
    }

    String redRaw(long id) {
        return redResource().replace("${FIRST_DRIVER}", target(id, 1, "D1"))
                .replace("${THIRD_DRIVER}", target(id, 3, "D1"));
    }

    static String redResource() {
        try (InputStream stream = CruxSlice2dFixture.class.getResourceAsStream("/crux-slice2d/red-team.txt")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    void redOpinions() {
        for (int a = 1; a <= 3; a++) {
            redOpinion(a, "O", DEVIATION, "承认", WITHDRAW);
            redOpinion(a, "O", CENTER, "部分承认", WITHDRAW);
        }
        redOpinion(1, "D1", SHARED, "承认", WITHDRAW);
        redOpinion(3, "D1", SHARED, "坚持", FORECAST);
    }

    Issue redOpinion(int author, String suffix, String blockName, String stance, String replyBody) {
        return redOpinionFromBlock(author, suffix, blockName, stance, replyBody, block(redResource(), "红队 " + blockName));
    }

    Issue redOpinionFromBlock(int author, String suffix, String blockName, String stance, String replyBody, String block) {
        String response = "【回应 1】" + stance + "\n理由：F-1界定起点，F-2只作历史参照，重新核对该推导。";
        if (stance.equals("部分承认")) response += "\n保留：保留中间档的相对排序，不把历史频率当成未来保证。";
        Issue issue = new Issue(0, author, suffix, field(block, "问题类型"), field(block, "说明"), response, new double[5]);
        issues.add(issue);
        redBlocks.put(issue, blockName);
        replyBodies.put(issue, replyBody);
        return issue;
    }

    @Override
    String reviewReply(Call call) {
        StringBuilder raw = new StringBuilder();
        for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) {
            Issue issue = issues.stream().filter(i -> !redBlocks.containsKey(i) && i.author == author(call)
                    && i.reviewer == reviewer(call) && i.suffix.equals(suffix)).findFirst().orElse(null);
            raw.append("【审查 ").append(target(call.meetingId, author(call), suffix)).append("】结论：")
                    .append(issue == null ? "没问题" : "有问题\n问题类型：" + issue.type + "\n说明：" + issue.explanation).append("\n\n");
        }
        return raw.toString();
    }

    String redStage(Call call) {
        if (List.of(RED, RED_REWRITE).contains(call.stage)) return redRaw(call.meetingId);
        if (!List.of(REPLY, REPLY_REWRITE).contains(call.stage)) return peerReply(call);
        StringBuilder text = new StringBuilder();
        Matcher headings = REPLY_ITEM.matcher(call.prompt);
        int count = 0;
        while (headings.find()) {
            String target = headings.group(2);
            Matcher next = REPLY_ITEM.matcher(call.prompt);
            int end = next.find(headings.end()) ? next.start() : call.prompt.length();
            String body = call.prompt.substring(headings.end(), end);
            boolean red = call.system.contains("红队审查员");
            List<Issue> matching = issues.stream().filter(i -> target(call.meetingId, i.author, i.suffix).equals(target)
                    && NOT_FULLY_ACCEPTED.contains(i.response) && redBlocks.containsKey(i) == red
                    && (red || i.reviewer == reviewer(call)) && body.contains(i.explanation)).collect(Collectors.toList());
            assertEquals(1, matching.size(), "reply preserves the original critique and its reviewer role");
            assertEquals(++count, Integer.parseInt(headings.group(1)));
            text.append("【答复 ").append(count).append('】').append(replyBodies.get(matching.get(0))).append("\n\n");
        }
        assertTrue(count > 0, "reply has locally numbered insisted items");
        return text.toString();
    }

    JSONObject redView(long id) throws Exception {
        JSONObject red = apiView(id).getJSONObject("redTeam");
        assertNotNull(red, "crux view exposes redTeam, including 未设红队 when disabled");
        return red;
    }

    JSONObject redLedger(long id, Issue issue) throws Exception {
        List<JSONObject> found = section(id, "critiqueLedger").stream().map(x -> (JSONObject) x)
                .filter(row -> "红队".equals(row.getString("source")) && redBlocks.get(issue).equals(row.getString("blockName"))
                        && row.getLongValue("authorId") == member(id, issue.author)
                        && target(id, issue.author, issue.suffix).equals(row.getString("targetId"))).collect(Collectors.toList());
        assertEquals(1, found.size(), "each expanded block retains its own ledger identity");
        return found.get(0);
    }

    static List<String> signatures(List<AiMeetingV2ModelCall> calls) {
        return calls.stream().filter(c -> "ok".equals(c.getStatus())).map(c -> c.getStage() + "\n" + c.getMemberId()
                + "\n" + c.getModel() + "\n" + c.getSystemText() + "\n" + c.getPromptText() + "\n" + c.getRawReply()).collect(Collectors.toList());
    }

    void assertRedBlocks(long id) throws Exception {
        JSONArray blocks = requiredArray(redView(id), "blocks");
        assertEquals(3, blocks.size());
        assertEquals(List.of(DEVIATION, CENTER, SHARED), blocks.stream().map(x -> ((JSONObject) x).getString("name")).collect(Collectors.toList()));
        for (int b = 0; b < 3; b++) {
            JSONObject block = blocks.getJSONObject(b);
            assertEquals(field(block(redResource(), "红队 " + block.getString("name")), "说明"), block.getString("explanation"));
            assertEquals(field(block(redResource(), "红队 " + block.getString("name")), "问题类型"), block.getString("problemType"));
            List<String> targets = new ArrayList<>();
            if (b < 2) {
                assertEquals("有问题", block.getString("conclusion"));
                for (int a = 1; a <= 3; a++) targets.add(target(id, a, "O"));
            } else targets.addAll(List.of(target(id, 1, "D1"), target(id, 3, "D1")));
            assertEquals(targets, requiredArray(block, "targetIds").toJavaList(String.class));
        }
    }
}
