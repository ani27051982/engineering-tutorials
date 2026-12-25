package com.tutorials.controlplane.backend;

import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.support.Json;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * One server of a small shop service such as {@code catalog} or {@code orders}. It answers paths
 * that begin with its own name, and only calls that a gateway has signed for it. Orders live in
 * memory.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShopBackend {

    private final String name;
    private final String server;
    private final HopSigner signer;
    private final Supplier<String> address;
    private final Map<String, Long> orders = new HashMap<>();

    /**
     * Creates the server.
     *
     * @param name    name of the service
     * @param server  name of this server, shown in the answers
     * @param signer  checks the calls
     * @param address the address of this server, as the settings have it
     */
    public ShopBackend(String name, String server, HopSigner signer, Supplier<String> address) {
        this.name = name;
        this.server = server;
        this.signer = signer;
        this.address = address;
    }

    /**
     * Answers a call that came over HTTP.
     *
     * @param r the request
     * @return the answer
     */
    public Http.Reply handle(Http.Request r) {
        List<String> h = Stream.of("X-Customer", "X-Plan", "X-Features", "X-Request-Id",
                "X-Settings-Version", "X-Sent-At", "X-Nonce").map(n -> r.header(n) == null ? "" : r.header(n)).toList();
        long version = h.get(4).matches("\\d{1,18}") ? Long.parseLong(h.get(4)) : 0;
        long at = h.get(5).matches("\\d{1,18}") ? Long.parseLong(h.get(5)) : 0;
        String target = r.path() + (r.query().isEmpty() ? "" : "?" + r.query());
        return answer(new HopSigner.Call(name, address.get(), r.method(), target, h.get(0), h.get(1), h.get(2),
                h.get(3), version, at, h.get(6), r.body()), r.header("X-Signature"));
    }

    /**
     * Answers a call.
     *
     * @param call      the call
     * @param signature its signature
     * @return the answer
     */
    public Http.Reply answer(HopSigner.Call call, String signature) {
        if (!call.backend().equals(name) || !call.address().equals(address.get())
                || !signer.check(call, signature)) {
            return Http.Reply.json(401, Json.map("reason", "unsigned", "error", "only gateways may call this server"));
        }
        String path = call.target().split("\\?", 2)[0];
        if (!path.equals("/" + name) && !path.startsWith("/" + name + "/")) {
            return Http.Reply.json(404, Json.map("reason", "wrong_service", "error", name
                    + " does not know this path"));
        }
        Map<String, Object> body = Json.map("service", name, "server", server, "customer", call.customer(), "plan",
                call.plan(), "features", call.features());
        if (call.method().equals("POST")) {
            synchronized (orders) {
                body.put("id", call.customer() + "-" + orders.merge(call.customer(), 1L, Long::sum));
            }
            return Http.Reply.json(201, body);
        }
        return Http.Reply.json(200, body);
    }
}
