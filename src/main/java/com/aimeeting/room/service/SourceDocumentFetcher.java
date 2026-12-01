package com.aimeeting.room.service;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Fetches the page or PDF a source check cites and returns its readable text. The program reads the source itself
 * so that a reading of it never rests on the quote Codex wrote. Null means it could not be read: an error page, a
 * download that failed, or a script shell with no text.
 */
@Slf4j
@Component
public class SourceDocumentFetcher {
    private static final String USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/128.0 Safari/537.36";
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final int MIN_TEXT = 200;
    private static final ThreadLocal<FetchPolicy> POLICY = new ThreadLocal<>();

    private final OkHttpClient client = createClient();

    private static OkHttpClient createClient() {
        try {
            X509TrustManager trustManager = SourceDocumentTrustManager.create();
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, new TrustManager[]{trustManager}, null);
            // JSSE and OkHttp share the same roots; hostname verification remains OkHttp's default.
            return new OkHttpClient.Builder()
                    .sslSocketFactory(tls.getSocketFactory(), trustManager)
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(40, TimeUnit.SECONDS)
                    .callTimeout(60, TimeUnit.SECONDS)
                    .build();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("无法初始化原文抓取的 TLS 配置", failure);
        }
    }

    public String fetchText(String url) {
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build();
        try (Response response = fetch(request, POLICY.get())) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null || body.contentLength() > MAX_BYTES) return null;
            byte[] bytes = body.bytes();
            if (bytes.length > MAX_BYTES) return null;
            String type = String.valueOf(response.header("Content-Type")).toLowerCase();
            String text = type.contains("pdf") || startsWithPdfMagic(bytes) ? pdfText(bytes)
                    : Jsoup.parse(new ByteArrayInputStream(bytes), null, url).text();
            return text == null || text.replaceAll("\\s+", "").length() < MIN_TEXT ? null : text;
        } catch (Exception failure) {
            log.warn("Could not read source {}: {}", url, failure.getMessage());
            return null;
        }
    }

    /** Restricts one synchronous read without changing the shared fetcher or its other callers. */
    static <T> T withPolicy(long deadline, Predicate<String> allowed, Supplier<T> read) {
        FetchPolicy previous = POLICY.get();
        POLICY.set(new FetchPolicy(deadline, allowed));
        try {
            return read.get();
        } finally {
            if (previous == null) POLICY.remove();
            else POLICY.set(previous);
        }
    }

    private Response fetch(Request request, FetchPolicy policy) throws IOException {
        if (policy == null) return client.newCall(request).execute();
        for (int redirects = 0; redirects <= 10; redirects++) {
            long remaining = policy.deadline - System.currentTimeMillis();
            if (remaining <= 0 || !policy.allowed.test(request.url().toString())) {
                throw new IOException("Source is outside this search's fetch policy");
            }
            OkHttpClient bounded = client.newBuilder().followRedirects(false).followSslRedirects(false)
                    .callTimeout(Math.min(60_000, remaining), TimeUnit.MILLISECONDS)
                    .readTimeout(Math.min(40_000, remaining), TimeUnit.MILLISECONDS).build();
            Response response = bounded.newCall(request).execute();
            if (!response.isRedirect()) return response;
            String location = response.header("Location");
            HttpUrl next = location == null ? null : request.url().resolve(location);
            response.close();
            if (next == null) throw new IOException("Source redirect has no readable location");
            request = request.newBuilder().url(next).build();
        }
        throw new IOException("Too many source redirects");
    }

    private static final class FetchPolicy {
        final long deadline;
        final Predicate<String> allowed;

        FetchPolicy(long deadline, Predicate<String> allowed) {
            this.deadline = deadline;
            this.allowed = allowed;
        }
    }

    private static boolean startsWithPdfMagic(byte[] bytes) {
        return bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
    }

    private static String pdfText(byte[] bytes) throws Exception {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return new PDFTextStripper().getText(document);
        }
    }
}
