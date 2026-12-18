package com.tutorials.degradation.engine;

/**
 * One request for a product page.
 *
 * @param requestId correlation id (logged with every line about this request)
 * @param region    serving region
 * @param sku       product
 * @param user      user id
 * @author Animesh Kumar Dubey
 */
public record PageRequest(String requestId, String region, String sku, String user) {
}
