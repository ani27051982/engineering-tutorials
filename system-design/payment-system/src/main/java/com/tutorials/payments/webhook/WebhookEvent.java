package com.tutorials.payments.webhook;

import com.tutorials.payments.http.Json;
import java.util.Map;

/**
 * A provider event, parsed only after its signature was verified.
 *
 * @param id          the event id (deduplicate on it: delivery is at least once)
 * @param type        what happened; we act on {@code charge.succeeded} and {@code charge.failed}
 * @param chargeId    the provider's charge id (null for any other type)
 * @param paymentId   our payment id, the idempotency key we sent (null for any other type)
 * @param amountMinor amount (0 for any other type)
 * @param currency    currency (null for any other type)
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
        String id = str(m, "id");
        String type = str(m, "type");
        if (!type.equals("charge.succeeded") && !type.equals("charge.failed")) {
            return new WebhookEvent(id, type, null, null, 0, null); // other types have other fields
        }
        if (!(m.get("amountMinor") instanceof Long amount)) {
            throw new IllegalArgumentException("webhook field amountMinor is required");
        }
        return new WebhookEvent(id, type, str(m, "chargeId"), str(m, "paymentId"), amount, str(m, "currency"));
    }

    /** @return true for the two types that settle a payment; every other type is acknowledged and ignored */
    public boolean settlesACharge() {
        return paymentId != null;
    }

    private static String str(Map<String, Object> m, String field) {
        if (m.get(field) instanceof String s && !s.isBlank()) {
            return s;
        }
        throw new IllegalArgumentException("webhook field " + field + " is required");
    }
}
