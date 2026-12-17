package com.tutorials.payments.webhook;

import com.tutorials.payments.http.Json;
import java.util.Map;

/**
 * A provider event, parsed only after its signature was verified.
 *
 * @param id          the event id (deduplicate on it: delivery is at least once)
 * @param type        {@code charge.succeeded} or {@code charge.failed}
 * @param chargeId    the provider's charge id
 * @param paymentId   our payment id (the idempotency key we sent)
 * @param amountMinor amount
 * @param currency    currency
 *
 * @author Animesh Kumar Dubey
 */
public record WebhookEvent(String id, String type, String chargeId, String paymentId, long amountMinor,
                           String currency) {

    /**
     * @param rawBody verified JSON body
     * @return the event
     * @throws IllegalArgumentException if a field is missing
     */
    public static WebhookEvent parse(String rawBody) {
        Map<String, Object> m = Json.parseObject(rawBody);
        return new WebhookEvent(str(m, "id"), str(m, "type"), str(m, "chargeId"), str(m, "paymentId"),
                m.get("amountMinor") instanceof Long l ? l : 0, str(m, "currency"));
    }

    private static String str(Map<String, Object> m, String field) {
        if (m.get(field) instanceof String s && !s.isBlank()) {
            return s;
        }
        throw new IllegalArgumentException("webhook field " + field + " is required");
    }
}
