package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sonnet's saved official-source reply on the 47 sites cited in meetings 101/103/105/106 (government reposts of
 * official data count, the user's 2026-12-04 rule) matches the 46 labelled sites.
 */
class OfficialSourceVerdictsTest {

    @Test
    void savedReplyMatchesTheLabels() {
        Map<String, PageJudge.Verdict> verdicts = PageJudge.sourceVerdicts(BatchSearchFixtures.read("judge/official-reply.txt"));
        JSONObject truth = JSON.parseObject(BatchSearchFixtures.read("judge/official-truth.json"));
        int compared = 0;
        for (String id : truth.keySet()) {
            Boolean t = truth.getBoolean(id);
            if (t == null) continue;
            assertTrue(verdicts.containsKey(id), id);
            assertEquals(t, verdicts.get(id).yes, id);
            compared++;
        }
        assertEquals(46, compared);
    }

    @Test
    void theOfficialSourcePromptStatesTheRuleOnGovernmentReposts() {
        String prompt = PageJudge.sourcePrompt(java.util.List.of(new PageJudge.SourceItem("1", "【最新】某统计", "https://jrj.sh.gov.cn/x")));
        assertTrue(prompt.contains("政府机构网站上转载的官方数据"), prompt);
        assertTrue(prompt.contains("[1]") && prompt.contains("https://jrj.sh.gov.cn/x"));
    }
}
