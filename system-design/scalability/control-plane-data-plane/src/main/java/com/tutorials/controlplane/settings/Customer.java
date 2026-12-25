package com.tutorials.controlplane.settings;

/**
 * A customer with up to two keys, so that a key can be changed without a gap: the new one works
 * already, and the old one still does.
 *
 * @param name      name of the customer
 * @param plan      name of the plan, passed on to the backends
 * @param perSecond requests per second that one gateway lets through
 * @param key       the key
 * @param oldKey    the key before it, or null
 * @author Animesh Kumar Dubey
 */
public record Customer(String name, String plan, int perSecond, ApiKey key, ApiKey oldKey) {
}
