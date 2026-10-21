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
