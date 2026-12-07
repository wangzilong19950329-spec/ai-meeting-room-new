package com.aimeeting.room.service;

import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The program reads the cited source itself: page text without scripts, PDF text, and nothing for a dead or empty page. */
class SourceDocumentFetcherTest {
    private static final String FILLER = "以上数据未经审计，仅供投资者参考。".repeat(20);

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void aPageIsReadAsItsVisibleTextWithoutScripts() throws Exception {
        int port = serve("/page", "text/html; charset=utf-8", ("<html><head><script>var hidden='脚本内容';</script></head><body>"
                + "<p>本季度，AI 云与算力服务收入为 484.37 亿元，同比增长 45%。</p><p>" + FILLER + "</p></body></html>")
                .getBytes(StandardCharsets.UTF_8), 200);

        String text = new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/page");

        assertTrue(text != null && text.contains("484.37 亿元"), String.valueOf(text));
        assertFalse(text.contains("脚本内容"), text);
    }

    /** User decision 2026-12-07: requests name the program honestly instead of passing as a Chrome browser. */
    @Test
    void theFetcherIdentifiesItselfAsThisProgramNotABrowser() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> agent = new java.util.concurrent.atomic.AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] body = ("<p>" + FILLER + "</p>").getBytes(StandardCharsets.UTF_8);
        server.createContext("/page", exchange -> {
            agent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();

        new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + server.getAddress().getPort() + "/page");

        assertEquals(HttpIdentity.USER_AGENT, agent.get());
        assertFalse(agent.get().contains("Mozilla"), agent.get());
    }

    @Test
    void aPdfIsReadAsItsText() throws Exception {
        int port = serve("/doc.pdf", "application/pdf", pdf("Customer management revenue decreased by 7% year-over-year. "
                + "Excluding the contra revenue impact, customer management revenue would have grown by 1%."), 200);

        String text = new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/doc.pdf");

        assertTrue(text != null && text.contains("decreased by 7%"), String.valueOf(text));
    }

    @Test
    void aMissingPageReadsAsNothing() throws Exception {
        int port = serve("/gone", "text/html", "not here".getBytes(StandardCharsets.UTF_8), 404);

        assertNull(new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/gone"));
    }

    @Test
    void aScriptShellWithoutTextReadsAsNothing() throws Exception {
        int port = serve("/shell", "text/html", "<html><body><div id=\"app\"></div><script>render()</script></body></html>"
                .getBytes(StandardCharsets.UTF_8), 200);

        assertNull(new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/shell"));
    }

    @Test
    void plainHttpRedirectsStillReadTheTargetPage() throws Exception {
        int port = serve("/page", "text/html; charset=utf-8", ("<p>重定向后的正文" + FILLER + "</p>")
                .getBytes(StandardCharsets.UTF_8), 200);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/page");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        String text = new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/redirect");

        assertTrue(text != null && text.contains("重定向后的正文"), String.valueOf(text));
    }

    @Test
    void aPolicyStillRejectsARedirectOutsideItsAllowedUrls() throws Exception {
        AtomicInteger redirectReads = new AtomicInteger();
        AtomicInteger targetReads = new AtomicInteger();
        int port = serve("/unused", "text/html", new byte[]{1}, 200);
        server.createContext("/redirect", exchange -> {
            redirectReads.incrementAndGet();
            exchange.getResponseHeaders().add("Location", "/blocked");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/blocked", exchange -> {
            targetReads.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        String url = "http://127.0.0.1:" + port + "/redirect";

        String text = SourceDocumentFetcher.withPolicy(System.currentTimeMillis() + 5_000, url::equals,
                () -> new SourceDocumentFetcher().fetchText(url));

        assertNull(text);
        assertEquals(1, redirectReads.get());
        assertEquals(0, targetReads.get());
    }

    @Test
    void aDeclaredBodyAboveTwentyMiBIsStillRejected() throws Exception {
        byte[] body = "x".repeat(20 * 1024 * 1024 + 1).getBytes(StandardCharsets.UTF_8);
        int port = serve("/oversized", "text/html; charset=utf-8", body, 200);

        assertNull(new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/oversized"));
    }

    @Test
    void aBodyAtTheTwentyMiBLimitIsStillAccepted() throws Exception {
        byte[] body = "x".repeat(20 * 1024 * 1024).getBytes(StandardCharsets.UTF_8);
        int port = serve("/at-limit", "text/html; charset=utf-8", body, 200);

        String text = new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/at-limit");

        assertTrue(text != null && text.length() == body.length, "The existing twenty MiB limit must not shrink");
    }

    @Test
    void aChunkedBodyAboveTwentyMiBIsStillRejected() throws Exception {
        int port = serve("/unused", "text/html", new byte[]{1}, 200);
        server.createContext("/oversized", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            byte[] block = "x".repeat(1024).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 20 * 1024; i++) out.write(block);
                out.write('x');
            }
        });

        assertNull(new SourceDocumentFetcher().fetchText("http://127.0.0.1:" + port + "/oversized"));
    }

    private int serve(String path, String contentType, byte[] body, int status) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server.getAddress().getPort();
    }

    private static byte[] pdf(String line) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9);
                stream.newLineAtOffset(40, 700);
                stream.showText(line);
                stream.newLineAtOffset(0, -14);
                stream.showText("The figures are unaudited and provided for reference only. ".repeat(3));
                stream.newLineAtOffset(0, -14);
                stream.showText("Revenue was RMB268,953 million, an increase of 9% year-over-year. ".repeat(2));
                stream.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }
}
