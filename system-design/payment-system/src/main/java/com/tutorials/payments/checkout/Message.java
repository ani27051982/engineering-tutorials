package com.tutorials.payments.checkout;

import java.util.Map;

/**
 * A command or event between the checkout services. The id is assigned once, when the
 * message is written to the sender's outbox, so every redelivery carries the same id and
 * a consumer can recognise it.
 *
 * @param id      unique id, for example {@code orders-7}
 * @param type    {@code ChargeRequested}, {@code PaymentCaptured}, ...
 * @param orderId the order (saga) it belongs to
 * @param data    payload
 *
 * @author Animesh Kumar Dubey
 */
public record Message(String id, String type, String orderId, Map<String, Object> data) {

    /**
     * @param key payload field
     * @return its value as a long
     */
    public long longField(String key) {
        return ((Number) data.get(key)).longValue();
    }

    /**
     * @param key payload field
     * @return its value as a string
     */
    public String stringField(String key) {
        Object v = data.get(key);
        return v == null ? null : v.toString();
    }
}
