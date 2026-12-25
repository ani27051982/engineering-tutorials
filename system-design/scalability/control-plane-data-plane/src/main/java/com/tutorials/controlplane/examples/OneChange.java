package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.AdminTokens;
import com.tutorials.controlplane.control.ControlPlane;
import com.tutorials.controlplane.control.Role;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.data.HopSigner;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Example 1: one change on its way from an operator to the requests, one request, and what both
 * doors refuse.
 *
 * @author Animesh Kumar Dubey
 */
final class OneChange {

    private static final String NOT_A_LOGIN = "x";

    private final World w;
    private final ControlPlane control;
    private final AdminTokens tokens;
    private final World.Server first;
    private final World.Server other;
    private final List<Object> steps = new ArrayList<>();
    private final long began;

    private OneChange() {
        Settings s = World.shop(0).withCustomer("acme", World.customer("acme"))
                .withCustomer("globex", World.customer("globex"))
                .withCustomer("oldco", new Customer("oldco", "basic", 10,
                        new ApiKey(Hashing.sha256Hex(World.keyOf("oldco")), World.START - 1_000), null))
                .withCustomer("leakco", World.customer("leakco"));
        w = new World(Layout.small(), s);
        tokens = new AdminTokens("a login key for the examples".getBytes(StandardCharsets.US_ASCII), w.clock);
        control = new ControlPlane(new ControlPlane.Parts(w.db, w.store, w.checks(Group.REST), w.key, tokens, w.clock,
                () -> "a new random key", Rollout.Rule.standard(), 3 * World.ROUND_MS), "start-1");
        control.round();
        first = w.server(w.agent("gateway-1", w.checks(Group.FIRST), w.disk(), null));
        other = w.server(w.agent("gateway-2", w.checks(Group.REST), w.disk(), null));
        first.agent.start();
        other.agent.start();
        began = w.clock.nowMs();
    }

    static Map<String, Object> run() {
        OneChange x = new OneChange();
        x.theChange();
        return map("change", x.steps, "requests", x.requests(), "refused_by_the_admin_gateway", x.adminRefusals());
    }

    private Http.Reply admin(String token, String call, Object body) {
        String[] part = call.split(" ");
        byte[] bytes = body == null ? new byte[0] : Json.write(body).getBytes(StandardCharsets.UTF_8);
        return control.admin().handle(new Http.Request(part[0], part[1], "", n -> "Bearer " + token, bytes));
    }

    private void step(String who, String what, String result) {
        String key = World.keyOf("acme");
        steps.add(map("at_s", (w.clock.nowMs() - began) / 1000.0, "who", who, "what", what, "result", result,
                "first_group", first.send(key, "GET", "/catalog/gift-cards").text().contains("gift-cards") ? "on"
                        : "off", "first_group_version", first.agent.live().version(),
                "others", other.send(key, "GET", "/catalog/gift-cards").text().contains("gift-cards") ? "on"
                        : "off", "others_version", other.agent.live().version()));
    }

    private void theChange() {
        String editor = tokens.issue("eddie", Role.EDITOR, 3_600_000);
        String publisher = tokens.issue("pat", Role.PUBLISHER, 3_600_000);
        step("", "before", "");
        step("eddie, editor", "starts a draft", admin(editor, "POST /admin/drafts", null).text());
        step("eddie, editor", "switches gift-cards on in it", admin(editor, "POST /admin/drafts/1/changes",
                map("op", "set_switch", "name", "gift-cards", "on", true)).text());
        step("eddie, editor", "lets it be checked", admin(editor, "POST /admin/drafts/1/validate", null).text());
        step("pat, publisher", "publishes it", admin(publisher, "POST /admin/drafts/1/publish",
                map("note", "gift cards")).text());
        w.clock.advance(3_000);
        step("publisher-1", "writes the next pair of files", control.round().name().toLowerCase());
        w.clock.advance(4_000);
        first.agent.poll();
        other.agent.poll();
        step("both agents", "read their files", "in use");
        for (int i = 0; i < 100; i++) {
            first.send(World.keyOf("acme"), "GET", "/catalog/7");
            other.send(World.keyOf("acme"), "GET", "/catalog/7");
        }
        long[] counts = first.gateway.sinceLastChange();
        first.agent.report(counts[0], counts[1]);
        w.clock.advance(120_000);
        control.round();
        step("rollout", "looks at the first group", "version " + w.db.wanted(Group.REST).number()
                + " for all servers");
        w.clock.advance(4_000);
        control.round();
        w.clock.advance(4_000);
        other.agent.poll();
        step("both agents", "read their files", "in use");
        claim(other.send(World.keyOf("acme"), "GET", "/catalog/gift-cards").status() == 200, "the change has arrived");
    }

    private Map<String, Object> request(String what, Http.Reply reply) {
        Matcher m = Pattern.compile("\"(?:reason|server)\":\"([a-z0-9_-]+)\"").matcher(reply.text());
        String seen = w.lastCall == null ? "nothing" : w.lastCall.customer() + ", " + w.lastCall.method() + " "
                + w.lastCall.target();
        w.lastCall = null;
        return map("what", what, "status", reply.status(), "answer", m.find() ? m.group(1) : "", "backend_saw", seen);
    }

    private Http.Reply send(String key, String method, String path, String headerCustomer) {
        w.lastCall = null;
        return first.gateway.handle(new Http.Request(method, path, "", Map.of("Authorization",
                "Bearer " + key, "X-Customer", headerCustomer)::get, new byte[0]));
    }

    private List<Object> requests() {
        new StopListTool(w.store, w.stopListKey, w.clock, w.checks(Group.REST)).stopCustomer("leakco");
        first.agent.pollStopList();
        long calls = w.store.calls();
        String acme = World.keyOf("acme");
        List<Object> rows = new ArrayList<>();
        rows.add(request("an order", send(acme, "POST", "/orders", "acme")));
        String signature = w.lastSignature;
        HopSigner.Call recorded = w.lastRecorded;
        rows.add(request("a header that claims to be globex", send(acme, "GET", "/orders", "globex")));
        rows.add(request("a path that nobody serves", send(acme, "GET", "/ordersx", "acme")));
        rows.add(request("no key", send("", "GET", "/orders", "acme")));
        rows.add(request("a key that has ended", send(World.keyOf("oldco"), "GET", "/orders", "acme")));
        rows.add(request("a key on the stop list", send(World.keyOf("leakco"), "GET", "/orders", "acme")));
        rows.add(request("an operator's login", send(tokens.issue("pat", Role.PUBLISHER, 1_000), "GET", "/orders",
                "acme")));
        rows.add(request("straight to a backend, without a gateway", w.straightTo("orders-1:80", recorded, null)));
        rows.add(request("the order again, recorded on its way to orders-2", w.straightTo("orders-2:80", recorded,
                signature)));
        rows.add(request("the recorded order, sent to orders-1", w.straightTo("orders-1:80", recorded, signature)));
        rows.add(request("the recorded order, sent to another service", w.straightTo("payments-1:80", recorded,
                signature)));
        claim(w.store.calls() == calls, "no request has called the object store");
        rows.add(map("what", "calls to the control plane or the object store for all of these", "status", 0,
                "answer", Long.toString(w.store.calls() - calls), "backend_saw", ""));
        return rows;
    }

    private Map<String, Object> refusal(String who, String what, Http.Reply reply) {
        Map<String, Object> body = Json.parseFlat(reply.text());
        claim(reply.status() >= 400, who + " " + what + " was not refused");
        return map("who", who, "what", what, "status", reply.status(), "reason", body.get("reason"), "error",
                body.get("error"));
    }

    private List<Object> adminRefusals() {
        String editor = tokens.issue("eddie", Role.EDITOR, 3_600_000);
        String publisher = tokens.issue("pat", Role.PUBLISHER, 3_600_000);
        String over = tokens.issue("pat", Role.PUBLISHER, 1_000);
        w.clock.advance(1_000);
        List<Object> rows = new ArrayList<>();
        rows.add(refusal("acme", "their customer key at the admin gateway", admin(World.keyOf("acme"),
                "GET /admin/settings", null)));
        rows.add(refusal("somebody", "no login at all", admin(NOT_A_LOGIN, "GET /admin/settings", null)));
        rows.add(refusal("pat, publisher", "a login that has ended", admin(over, "GET /admin/settings", null)));
        // Two drafts from the same version. The second one to be published has not seen the first.
        admin(editor, "POST /admin/drafts", null);
        admin(editor, "POST /admin/drafts/2/changes", map("op", "set_switch", "name", "new-search", "on", true));
        admin(editor, "POST /admin/drafts", null);
        admin(editor, "POST /admin/drafts/3/changes", map("op", "put_route", "prefix", "/search", "backend",
                "search"));
        rows.add(refusal("eddie, editor", "publishes", admin(editor, "POST /admin/drafts/2/publish", null)));
        rows.add(refusal("pat, publisher", "a route to a backend that does not exist", admin(publisher,
                "POST /admin/drafts/3/publish", null)));
        admin(editor, "POST /admin/drafts/3/changes", map("op", "remove_route", "prefix", "/search"));
        admin(publisher, "POST /admin/drafts/2/publish", map("everywhere", true));
        rows.add(refusal("pat, publisher", "a draft from before somebody else's change", admin(publisher,
                "POST /admin/drafts/3/publish", null)));
        admin(editor, "POST /admin/drafts", null);
        Http.Reply last = null;
        for (int i = 0; last == null || last.status() == 200; i++) {
            w.clock.advance(100);
            last = admin(editor, "POST /admin/drafts/4/changes", map("op", "put_customer", "name", "n-" + i, "plan",
                    "basic", "perSecond", 5));
        }
        rows.add(refusal("eddie, editor", "one customer more than the file has slots", last));
        rows.add(map("who", "", "what", "lines in the audit log about refused calls", "status", 0, "reason",
                Integer.toString(admin(publisher, "GET /admin/audit", null).text().split("\"outcome\":\"4").length - 1),
                "error", ""));
        return rows;
    }
}
