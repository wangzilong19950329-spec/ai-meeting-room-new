package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parses CFTC Socrata JSON rows for COMEX gold disaggregated COT positions.
 */
public final class CftcGold {

    private CftcGold() {
    }

    public static List<CftcRow> parse(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        JSONArray array = JSON.parseArray(json);
        if (array == null || array.isEmpty()) {
            return Collections.emptyList();
        }
        List<CftcRow> rows = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JSONObject obj = array.getJSONObject(i);
            String dateStr = obj.getString("report_date_as_yyyy_mm_dd");
            LocalDate reportDate = LocalDate.parse(dateStr.substring(0, 10));
            long mmLong = Long.parseLong(obj.getString("m_money_positions_long_all").trim());
            long mmShort = Long.parseLong(obj.getString("m_money_positions_short_all").trim());
            long openInterest = Long.parseLong(obj.getString("open_interest_all").trim());
            rows.add(new CftcRow(reportDate, mmLong, mmShort, openInterest));
        }
        return rows;
    }
}
