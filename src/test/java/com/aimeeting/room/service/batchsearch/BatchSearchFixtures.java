package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

final class BatchSearchFixtures {

    static final class QuestionFixture {
        private final String id;
        private final String batch;
        private final String text;

        QuestionFixture(String id, String batch, String text) {
            this.id = id;
            this.batch = batch;
            this.text = text;
        }

        String id() {
            return id;
        }

        String batch() {
            return batch;
        }

        String text() {
            return text;
        }
    }

    private BatchSearchFixtures() {
    }

    static String read(String name) {
        String resource = "/batch-search/" + name;
        try (InputStream in = BatchSearchFixtures.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("Missing test fixture: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<QuestionFixture> loadQuestions108() {
        JSONArray array = JSON.parseArray(read("questions-108.json"));
        List<QuestionFixture> result = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JSONObject obj = array.getJSONObject(i);
            result.add(new QuestionFixture(
                    obj.getString("id"),
                    obj.getString("batch"),
                    obj.getString("question")
            ));
        }
        return result;
    }

    static List<BatchQuestion> questionsForBatch(String batch) {
        List<BatchQuestion> result = new ArrayList<>();
        for (QuestionFixture q : loadQuestions108()) {
            if (batch.equals(q.batch())) {
                result.add(new BatchQuestion(q.id(), q.text()));
            }
        }
        return result;
    }

    /** Rows of the saved CFTC file for this dataset and contract whose report date lies in [from, to]; [] when none is saved. */
    static String cftcRows(String dataset, String contract, LocalDate from, LocalDate to) {
        String name = "cftc/" + dataset + "-" + contract + ".json";
        if (BatchSearchFixtures.class.getResource("/batch-search/" + name) == null) {
            return "[]";
        }
        JSONArray all = JSON.parseArray(read(name));
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.size(); i++) {
            LocalDate d = LocalDate.parse(all.getJSONObject(i).getString("report_date_as_yyyy_mm_dd").substring(0, 10));
            if (!d.isBefore(from) && !d.isAfter(to)) {
                out.add(all.getJSONObject(i));
            }
        }
        return out.toJSONString();
    }

    static OfficialSeriesSource stubOfficialSource() {
        return new OfficialSeriesSource() {
            @Override
            public String treasuryCsv(boolean real, int year) {
                if (year != 2026) {
                    throw new IllegalArgumentException("Unexpected Treasury year: " + year);
                }
                return read(real ? "treasury-real-2026.csv" : "treasury-nominal-2026.csv");
            }

            @Override
            public String cftcJson(String dataset, String contract, LocalDate from, LocalDate to) {
                return cftcRows(dataset, contract, from, to);
            }

            @Override
            public String blsJson(String seriesId) {
                if ("LNS14000000".equals(seriesId)) {
                    return read("bls-LNS14000000.json");
                }
                if ("CES0000000001".equals(seriesId)) {
                    return read("bls-CES0000000001.json");
                }
                throw new IllegalArgumentException("Unexpected BLS series: " + seriesId);
            }
        };
    }
}
