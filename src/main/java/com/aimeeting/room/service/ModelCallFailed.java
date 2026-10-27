package com.aimeeting.room.service;

/**
 * A strict meeting call that returned no usable reply, with the reason it failed. Silence, a dropped connection,
 * a 5xx or a 429 pass and are worth asking again; a model still thinking at the ceiling, a refused request (4xx,
 * such as 402 for an empty balance) or an empty reply would fail the same way again.
 */
public class ModelCallFailed extends IllegalStateException {
    private final String kind;
    private final String note;

    public ModelCallFailed(String kind, String note) {
        super("meeting_selected_model_unavailable");
        this.kind = kind;
        this.note = note;
    }

    public String getKind() {
        return kind;
    }

    public String getNote() {
        return note;
    }

    public boolean isTransient() {
        return kind != null && (kind.equals("timeout_idle") || kind.equals("connection_failed")
                || kind.equals("http_429") || kind.startsWith("http_5"));
    }
}
