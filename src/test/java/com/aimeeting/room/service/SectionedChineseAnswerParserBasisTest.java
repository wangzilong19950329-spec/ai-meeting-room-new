package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SectionedChineseAnswerParserBasisTest {
    private static final Set<String> VISIBLE = Set.of("F-1", "F-2", "L-1", "G-4");

    @ParameterizedTest(name = "basis whitespace: {0}, field colon: {1}")
    @CsvSource({"LF, chinese", "LF, ascii", "CRLF, chinese", "CRLF, ascii"})
    void everyBasisKeepsExactTextExceptSurroundingWhitespace(String ending, String colon) {
        String newline = "CRLF".equals(ending) ? "\r\n" : "\n";
        String reply = CruxSlice2aTextFixture.reply("甲").replace("\n", newline);
        if ("ascii".equals(colon)) reply = reply.replace("依据： \t", "依据: \t");

        SectionedChineseAnswerParser.Parsed parsed = parse(reply);

        assertNull(parsed.error);
        assertEquals(3, parsed.drivers.size());
        List<Executable> assertions = new ArrayList<>();
        for (int i = 0; i < parsed.drivers.size(); i++) {
            JSONObject driver = parsed.drivers.getJSONObject(i);
            String expected = CruxSlice2aTextFixture.bases("甲").get(i).replace("\n", newline);
            assertions.add(() -> assertEquals(expected, driver.getString("basis"), driver.getString("id")));
        }
        assertAll(assertions);
    }

    @Test
    void outcomeReasonAndExistingDriverFieldsRetainTheirContracts() {
        SectionedChineseAnswerParser.Parsed parsed = parse(CruxSlice2aTextFixture.reply("甲"));

        assertNull(parsed.error);
        assertEquals(1, parsed.answers.size());
        JSONObject answer = parsed.answers.getJSONObject(0);
        assertEquals("OUTCOME", answer.getString("questionId"));
        assertEquals(Set.of("A", "B", "C", "D", "E"), answer.getJSONObject("probabilities").keySet());
        double[] probabilities = {.05, .23, .38, .28, .06};
        for (int i = 0; i < probabilities.length; i++) {
            assertEquals(probabilities[i], answer.getJSONObject("probabilities")
                    .getDoubleValue(String.valueOf((char) ('A' + i))), .000001);
        }
        assertEquals(1, answer.getJSONArray("reasons").size());
        JSONObject reason = answer.getJSONArray("reasons").getJSONObject(0);
        assertEquals(CruxSlice2aTextFixture.reason("甲"), reason.getString("text"));
        assertEquals(List.of("F-1", "F-2"), reason.getJSONArray("factIds").toJavaList(String.class));
        assertEquals("依据", reason.getString("use"));
        assertEquals("条件1没有出现。；条件2没有出现。；条件3没有出现。", answer.getString("falsifier"));
        assertEquals(3, parsed.drivers.size());
        List<List<String>> ids = List.of(List.of("F-1", "F-2"), List.of("L-1"), List.of("G-4"));
        for (int i = 0; i < parsed.drivers.size(); i++) {
            int n = i + 1;
            JSONObject driver = parsed.drivers.getJSONObject(i);
            assertEquals("42-D" + n, driver.getString("id"));
            assertEquals("甲的驱动" + n, driver.getString("claim"));
            assertEquals(ids.get(i), driver.getJSONArray("factIds").toJavaList(String.class));
            assertEquals("未来一个月观察条件" + n + "。", driver.getString("prediction"));
            assertEquals("条件" + n + "没有出现。", driver.getString("falsifier"));
            assertEquals("条件" + n + "成立时提高D、降低C。", driver.getString("outcomeImpact"));
            assertEquals(n + 2, driver.getIntValue("importance"));
        }
    }

    @ParameterizedTest(name = "unchanged basis validation: {0}")
    @CsvSource({
            "missing, 驱动 1 缺少依据；驱动 1 依据缺少事实编号",
            "blank, 驱动 1 缺少依据；驱动 1 依据缺少事实编号",
            "uncited, 驱动 1 依据缺少事实编号",
            "invisible, 事实 F-99999 不存在或对你不可见",
            "duplicate, 驱动 1 依据 重复"
    })
    void basisChangesDoNotRelaxOrAlterParserErrors(String defect, String expectedError) {
        String reply = CruxSlice2aTextFixture.reply("甲");
        String field = "依据： \t" + CruxSlice2aTextFixture.bases("甲").get(0) + " \t\n";
        switch (defect) {
            case "missing": reply = reply.replace(field, ""); break;
            case "blank": reply = reply.replace(field, "依据： \t\n"); break;
            case "uncited": reply = reply.replace(field, "依据：只是个人经验，未引事实。\n"); break;
            case "invisible": reply = reply.replace(field, field + "  F-99999无法作为可见证据。\n"); break;
            case "duplicate": reply = reply.replace(field, field + "依据：F-1仍是起点。\n"); break;
            default: throw new AssertionError(defect);
        }

        assertEquals(expectedError, parse(reply).defects);
    }

    private static SectionedChineseAnswerParser.Parsed parse(String reply) {
        return SectionedChineseAnswerParser.blind(reply, CruxSlice1Fixture.object("outcome.json"), VISIBLE, 42L);
    }
}
