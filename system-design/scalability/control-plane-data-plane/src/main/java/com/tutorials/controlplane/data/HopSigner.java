package com.tutorials.controlplane.data;

import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.TimeSource;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Signs calls from a gateway to a backend, and checks them there. A backend serves nobody else, so
 * nobody who reaches its port can skip the gateway or choose a customer. The signature covers the
 * receiver, the request, the customer, the time and a number that is good for one call.
 *
 * @author Animesh Kumar Dubey
 */
public final class HopSigner {

    /** How old a call may be. Within this time each number is accepted once. */
    static final long WINDOW_MS = 10_000;

    /**
     * A call from a gateway to a backend.
     *
     * @param backend   name of the service that it is for
     * @param address   the one server that it is for. Without it, a recorded call could be sent once more to
     *                  every other server of the service, because each server remembers only its own numbers
     * @param method    such as GET
     * @param target    path and query as they are sent
     * @param customer  who is calling, as the key says
     * @param plan      their plan
     * @param features  the features that are on, with commas
     * @param requestId goes through all logs
     * @param version   the settings that the gateway used
     * @param at        when it was sent
     * @param nonce     a number that is used once
     * @param body      the body
     */
    public record Call(String backend, String address, String method, String target, String customer, String plan,
                       String features, String requestId, long version, long at, String nonce, byte[] body) {

        private String text() {
            return String.join("\n", backend, address, method, target, customer, plan, features, requestId,
                    Long.toString(version), Long.toString(at), nonce,
                    HexFormat.of().formatHex(Hashing.sha256(body, body.length)));
        }
    }

    private final List<byte[]> keys;
    private final TimeSource clock;
    private final Map<String, Long> seen = new LinkedHashMap<>();

    /**
     * Creates a signer and checker. Every backend server needs its own, because it remembers the numbers.
     *
     * @param keys  shared keys. The first one signs, all of them are accepted, so that a key can be changed
     * @param clock for the age of a call
     */
    public HopSigner(List<byte[]> keys, TimeSource clock) {
        this.keys = List.copyOf(keys);
        this.clock = clock;
    }

    /**
     * Signs a call.
     *
     * @param call the call
     * @return the signature
     */
    public String sign(Call call) {
        return HexFormat.of().formatHex(Hashing.hmac(keys.get(0), call.text()));
    }

    /**
     * Checks a call.
     *
     * @param call      what arrived, with the name and the address of this server in it
     * @param signature the signature that came with it
     * @return false if it was not signed by a gateway for this server, is too old, or was here before
     */
    public synchronized boolean check(Call call, String signature) {
        byte[] sent = signature == null || !signature.matches("[0-9a-f]{64}") ? new byte[0]
                : HexFormat.of().parseHex(signature);
        long now = clock.nowMs();
        if (keys.stream().noneMatch(key -> MessageDigest.isEqual(Hashing.hmac(key, call.text()), sent))
                || Math.abs(now - call.at()) > WINDOW_MS) {
            return false;
        }
        // The map is in the order of arrival, so only its head is looked at. The clock of a gateway may be ahead by
        // the window, so a number is remembered twice as long.
        Iterator<Long> arrivals = seen.values().iterator();
        while (arrivals.hasNext() && arrivals.next() < now - 2 * WINDOW_MS) {
            arrivals.remove();
        }
        return seen.putIfAbsent(call.nonce(), now) == null;
    }
}
