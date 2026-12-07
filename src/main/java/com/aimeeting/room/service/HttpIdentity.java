package com.aimeeting.room.service;

/**
 * How this program names itself in HTTP requests. User decision 2026-12-07: say what we are instead of passing as a
 * browser, even if some sites then refuse the request.
 */
public final class HttpIdentity {
    public static final String USER_AGENT = "ai-meeting-room/1.0 (research data client)";

    private HttpIdentity() {
    }
}
