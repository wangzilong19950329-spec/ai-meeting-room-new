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

    private static final String USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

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

    @Override
    public String cftcGoldJson(LocalDate from, LocalDate to) {
        String where = "report_date_as_yyyy_mm_dd between '" + from + "T00:00:00.000' and '" + to + "T00:00:00.000'";
        HttpUrl url = new HttpUrl.Builder()
                .scheme("https")
                .host("publicreporting.cftc.gov")
                .addPathSegments("resource/72hh-3qpy.json")
                .addQueryParameter("cftc_contract_market_code", "088691")
                .addQueryParameter("$where", where)
                .addQueryParameter("$select",
                        "report_date_as_yyyy_mm_dd,m_money_positions_long_all,m_money_positions_short_all,open_interest_all")
                .addQueryParameter("$order", "report_date_as_yyyy_mm_dd")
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
