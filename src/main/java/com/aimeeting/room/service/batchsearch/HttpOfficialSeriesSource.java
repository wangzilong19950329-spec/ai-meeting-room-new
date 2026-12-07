package com.aimeeting.room.service.batchsearch;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.concurrent.TimeUnit;

/**
 * OkHttp-backed implementation of {@link OfficialSeriesSource}.
 */
public class HttpOfficialSeriesSource implements OfficialSeriesSource {

    /** These are public data APIs; the client names itself honestly instead of posing as a browser. */
    static final String USER_AGENT = com.aimeeting.room.service.HttpIdentity.USER_AGENT;

    /** The CFTC's three futures-only Commitments of Traders report types and their dataset ids on publicreporting.cftc.gov. */
    private static final java.util.Map<String, String> CFTC_DATASETS = java.util.Map.of(
            "disaggregated", "72hh-3qpy",
            "tff", "gpe5-46if",
            "legacy", "6dca-aqww");

    private final OkHttpClient client;

    public HttpOfficialSeriesSource() {
        this.client = new OkHttpClient.Builder()
                .connectTimeout(40, TimeUnit.SECONDS)
                .readTimeout(40, TimeUnit.SECONDS)
                .writeTimeout(40, TimeUnit.SECONDS)
                .callTimeout(40, TimeUnit.SECONDS)
                .build();
    }

    @Override
    public String treasuryCsv(boolean real, int year) {
        String type = real ? "daily_treasury_real_yield_curve" : "daily_treasury_yield_curve";
        HttpUrl url = new HttpUrl.Builder()
                .scheme("https")
                .host("home.treasury.gov")
                .addPathSegments("resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv")
                .addPathSegment(String.valueOf(year))
                .addPathSegment("all")
                .addQueryParameter("type", type)
                .addQueryParameter("field_tdr_date_value", String.valueOf(year))
                .addQueryParameter("page", null)
                .addQueryParameter("_format", "csv")
                .build();
        return get(url);
    }

    static String cftcDataset(String name) {
        String id = CFTC_DATASETS.get(name);
        if (id == null) throw new IllegalArgumentException("unknown CFTC dataset: " + name);
        return id;
    }

    /** Every column of the report rows plus ":created_at", the time each report was released. */
    @Override
    public String cftcJson(String dataset, String contract, LocalDate from, LocalDate to) {
        if (contract == null || !contract.matches("[A-Za-z0-9+]{1,12}")) {
            throw new IllegalArgumentException("invalid CFTC contract code: " + contract);
        }
        String where = "cftc_contract_market_code='" + contract + "' AND report_date_as_yyyy_mm_dd between '"
                + from + "T00:00:00.000' and '" + to + "T00:00:00.000'";
        HttpUrl url = new HttpUrl.Builder()
                .scheme("https")
                .host("publicreporting.cftc.gov")
                .addPathSegments("resource/" + cftcDataset(dataset) + ".json")
                .addQueryParameter("$select", "*,:created_at")
                .addQueryParameter("$where", where)
                .addQueryParameter("$order", "report_date_as_yyyy_mm_dd")
                .addQueryParameter("$limit", "500")
                .build();
        return get(url);
    }

    @Override
    public String blsJson(String seriesId) {
        HttpUrl url = new HttpUrl.Builder()
                .scheme("https")
                .host("api.bls.gov")
                .addPathSegments("publicAPI/v2/timeseries/data")
                .addPathSegment(seriesId)
                .build();
        String key = System.getenv("AI_MEETING_BLS_API_KEY");
        if (key != null && !key.isBlank()) {
            url = url.newBuilder().addQueryParameter("registrationkey", key.trim()).build();
        }
        return get(url);
    }

    private String get(HttpUrl url) {
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build();
        try (Response response = client.newCall(request).execute()) {
            ResponseBody body = response.body();
            String text = body != null ? body.string() : "";
            if (!response.isSuccessful()) {
                throw new IllegalStateException("HTTP " + response.code() + " from " + url.host() + ": " + abbreviate(text));
            }
            return text;
        } catch (IOException e) {
            throw new UncheckedIOException("HTTP request failed for " + url.host(), e);
        }
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "...";
    }
}
