package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchPlanParserTest {

    @Test
    void readsTheRealRouterReply() {
        Map<String, FetchPlan> plans = FetchPlanParser.parse(PlanFixtures.routerReply());
        assertEquals(178, plans.size());
        assertEquals(62, plans.values().stream().filter(p -> "data".equals(p.route())).count());
        assertEquals(116, plans.values().stream().filter(p -> "search".equals(p.route())).count());

        FetchPlan p704 = plans.get("704");
        assertEquals("data", p704.route());
        assertEquals(Boolean.FALSE, p704.inputs().get("b").getBoolean("include_end"));
        assertEquals("(a/b-1)*100", p704.formula());
        assertEquals("%", p704.unit());
        assertFalse(plans.get("618").reason().isBlank());
    }

    @Test
    void findsTheArrayInsideProseAndBracketedIds() {
        String reply = "好的，取数单如下：\n```json\n[{\"id\":\"[773]\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"gold\",\"op\":\"mean\",\"n\":200,"
                + "\"end\":\"2026-12-02\",\"include_end\":true}},\"formula\":\"a\",\"unit\":\"美元/盎司\"}]\n```\n以上。";
        Map<String, FetchPlan> plans = FetchPlanParser.parse(reply);
        assertTrue(plans.containsKey("773"));
        assertEquals(200, plans.get("773").inputs().get("a").getIntValue("n"));
    }

    @Test
    void anUnreadableReplyGivesNoPlans() {
        assertTrue(FetchPlanParser.parse("抱歉，我无法完成").isEmpty());
        assertTrue(FetchPlanParser.parse("[{\"id\":").isEmpty());
        assertTrue(FetchPlanParser.parse(null).isEmpty());
    }
}
