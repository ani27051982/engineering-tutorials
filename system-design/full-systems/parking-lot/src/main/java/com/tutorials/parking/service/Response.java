package com.tutorials.parking.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a gate, pay station or app gets back: an HTTP status and a JSON body. The service layer
 * speaks in these so that the same answer can be stored for idempotent replay and sent by the
 * HTTP layer unchanged.
 *
 * @param status   HTTP status
 * @param body     JSON body
 * @param replayed served from the idempotency store
 * @author Animesh Kumar Dubey
 */
public record Response(int status, Map<String, Object> body, boolean replayed) {

    /**
     * @param status status
     * @param body   body
     */
    public Response(int status, Map<String, Object> body) {
        this(status, body, false);
    }

    /** @return true for 2xx */
    public boolean ok() {
        return status >= 200 && status < 300;
    }

    /**
     * @param key field
     * @return the field as a string, or null
     */
    public String str(String key) {
        Object v = body.get(key);
        return v == null ? null : v.toString();
    }

    /**
     * @param key field
     * @return the field as a long, or 0
     */
    public long num(String key) {
        Object v = body.get(key);
        return v instanceof Number n ? n.longValue() : 0;
    }

    /**
     * An error answer.
     *
     * @param status  status
     * @param code    machine-readable code
     * @param message message
     * @return the response
     */
    public static Response error(int status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", code);
        m.put("message", message);
        return new Response(status, m);
    }

    /** @return the same answer marked as a replay */
    public Response asReplay() {
        return new Response(status, body, true);
    }
}
