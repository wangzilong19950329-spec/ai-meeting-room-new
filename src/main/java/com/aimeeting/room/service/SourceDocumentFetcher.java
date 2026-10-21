package com.aimeeting.room.service;

import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;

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

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build();

    public String fetchText(String url) {
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build();
        try (Response response = client.newCall(request).execute()) {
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

    private static boolean startsWithPdfMagic(byte[] bytes) {
        return bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
    }

    private static String pdfText(byte[] bytes) throws Exception {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return new PDFTextStripper().getText(document);
        }
    }
}
