package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class PageCheckFixtures {

    static final class PageCase {
        private final String id;
        private final String value;
        private final String unit;
        private final String period;
        private final String source;
        private final String publishedDate;
        private final String quote;
        private final String page;
        private final String expected;

        PageCase(
                String id,
                String value,
                String unit,
                String period,
                String source,
                String publishedDate,
                String quote,
                String page,
                String expected) {
            this.id = id;
            this.value = value;
            this.unit = unit;
            this.period = period;
            this.source = source;
            this.publishedDate = publishedDate;
            this.quote = quote;
            this.page = page;
            this.expected = expected;
        }

        String id() {
            return id;
        }

        String source() {
            return source;
        }

        String page() {
            return page;
        }

        String expected() {
            return expected;
        }

        BatchAnswer toAnswer() {
            return new BatchAnswer(id, value, unit, period, source, publishedDate, quote, false, "");
        }

        String pageText() {
            return BatchSearchFixtures.read("pages/" + page);
        }
    }

    private PageCheckFixtures() {
    }

    static List<PageCase> loadCases() {
        JSONArray array = JSON.parseArray(BatchSearchFixtures.read("pages/cases.json"));
        List<PageCase> result = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JSONObject obj = array.getJSONObject(i);
            result.add(new PageCase(
                    obj.getString("id"),
                    obj.getString("value"),
                    obj.getString("unit"),
                    obj.getString("period"),
                    obj.getString("source"),
                    obj.getString("publishedDate"),
                    obj.getString("quote"),
                    obj.getString("page"),
                    obj.getString("expected")
            ));
        }
        return result;
    }
}
