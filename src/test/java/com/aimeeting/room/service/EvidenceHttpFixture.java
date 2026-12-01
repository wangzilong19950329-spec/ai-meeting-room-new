package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import java.io.IOException;

/** In-process HTTP responses exercise serialization without opening sockets. */
final class EvidenceHttpFixture {
    private EvidenceHttpFixture() { }

    static JSONObject body(Request request) throws IOException {
        Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        return JSON.parseObject(buffer.readUtf8());
    }

    static Response reply(Request request, int status, String type, String text) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .header("Content-Type", type + "; charset=utf-8")
                .body(ResponseBody.create(text, MediaType.get(type + "; charset=utf-8"))).build();
    }
}
