package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.settings.ApiKey;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Example 7: the honest part. What does not work while the control plane is away, above all taking
 * a key back, and what two remedies cost.
 *
 * @author Animesh Kumar Dubey
 */
final class WhatWaits {

    private static final int CUSTOMERS = 20;
    /** The control plane goes away in minute 0 and comes back in minute 60. The wishes come in minute 10. */
    private static final int BACK = 3_600;
    private static final int WISH = 600;
    private static final int END = 4_200;
    private static final long MINUTE = 60_000;

    private final World w = new World(Layout.small(), World.shop(CUSTOMERS));
    private final Publisher publisher = w.publisher("publisher-1", StepHook.none());
    private final List<World.Server> servers = new ArrayList<>();
    private int refusedCustomers;
    private int failed;

    private WhatWaits(long keyLifeMs) {
        if (keyLifeMs > 0) {
            // Keys are renewed after half of their life. The worst moment for an outage is just before that.
            w.commit(renewed(w.db.newest().settings(), w.clock.nowMs() + keyLifeMs / 2));
        }
        publisher.cycle();
        for (int i = 0; i < 2; i++) {
            servers.add(w.server(w.agent("gateway-" + i, w.checks(Group.REST), w.disk(), null)));
            servers.get(i).agent.start();
        }
    }

    private static Settings renewed(Settings s, long until) {
        Settings out = s;
        for (Customer c : s.customers()) {
            out = out.withCustomer(c.name(), new Customer(c.name(), c.plan(), c.perSecond(),
                    new ApiKey(c.key().hash(), until), null));
        }
        return out;
    }

    static Map<String, Object> run() {
        return map("outage_minutes", BACK / 60, "wish_in_minute", WISH / 60, "waits", waits(),
                "revoked_key", List.of(revoke("nothing special", 0, false),
                revoke("keys that live 15 minutes", 15 * MINUTE, false),
                revoke("keys that live 1 hour", 60 * MINUTE, false),
                revoke("keys that live 4 hours", 240 * MINUTE, false), revoke("a stop list", 0, true)));
    }

    /** One second: the control plane if it is there, the agents, and one request of every customer. */
    private void second(int now, Settings wish, long keyLifeMs, String expectedToFail) {
        if (now >= BACK) {
            if (now == BACK) {
                Settings s = wish == null ? w.db.newest().settings() : wish;
                w.commit(keyLifeMs > 0 ? renewed(s, w.clock.nowMs() + keyLifeMs) : s);
            }
            if (now % 5 == 0) {
                publisher.cycle();
            }
        }
        for (World.Server s : servers) {
            s.tick();
            // The loop of the stop list turns every second. Here it matters only around the wish.
            if (Math.abs(now - WISH) < 30) {
                s.agent.pollStopList();
            }
        }
        for (int c = 1; c <= CUSTOMERS; c++) {
            String name = "c-" + c;
            int status = servers.get((now + c) % 2).send(World.keyOf(name), "GET", "/orders").status();
            if (status != 200 && !name.equals(expectedToFail)) {
                refusedCustomers += status == 401 ? 1 : 0;
                failed++;
            }
        }
    }

    /** In minute 10 a new customer signs up, and a server of the orders service dies and is replaced. */
    private static List<Object> waits() {
        WhatWaits x = new WhatWaits(0);
        Settings wish = World.shop(CUSTOMERS).withCustomer("newco", World.customer("newco"))
                .withBackend("orders", new Backend("orders", List.of("orders-2:80", "orders-3:80")));
        int customer = 0;
        int server = 0;
        for (int now = 0; now < END; now++) {
            if (now == WISH) {
                x.w.deadBackends.add("orders-1:80");
            }
            x.second(now, wish, 0, "");
            if (server == 0 && x.w.lastLog.contains("\"server\":\"orders-3:80\"")) {
                server = now;
            }
            if (now >= WISH && customer == 0 && x.servers.stream().allMatch(s -> s.send(World.keyOf("newco"), "GET",
                    "/orders").status() == 200)) {
                customer = now;
            }
            x.w.clock.advance(1_000);
        }
        claim(customer >= BACK && server >= BACK && x.failed == 0, "both wait, and nobody else notices");
        return List.of(map("what", "a new customer", "works_after_minutes", minutes(customer - WISH),
                "failed_requests_of_others", x.failed), map("what", "a server in place of a dead backend server",
                "works_after_minutes", minutes(server - WISH), "failed_requests_of_others", x.failed));
    }

    /** The key of c-1 has leaked in minute 10. */
    private static Map<String, Object> revoke(String remedy, long keyLifeMs, boolean stopList) {
        WhatWaits x = new WhatWaits(keyLifeMs);
        Settings wish = World.shop(CUSTOMERS).withCustomer("c-1", null);
        StopListTool tool = new StopListTool(x.w.store, x.w.stopListKey, x.w.clock, x.w.checks(Group.REST));
        int last = 0;
        for (int now = 0; now < END; now++) {
            if (stopList && now == WISH) {
                tool.stopCustomer("c-1");
            }
            x.second(now, wish, keyLifeMs, "c-1");
            for (World.Server s : x.servers) {
                last = s.send(World.keyOf("c-1"), "GET", "/orders").status() == 200 ? now : last;
            }
            x.w.clock.advance(1_000);
        }
        double perDay = keyLifeMs == 0 ? 0 : 24.0 * 60 * MINUTE / (keyLifeMs / 2);
        return map("remedy", remedy, "leaked_key_works_for_minutes", minutes(Math.max(0, last + 1 - WISH)),
                "refused_requests_of_good_customers_pct", Examples.percent(x.refusedCustomers, (double) END
                        * (CUSTOMERS - 1)), "good_customers_out_for_minutes",
                minutes(x.refusedCustomers / (CUSTOMERS - 1)), "renewals_a_day_for_10000_customers",
                Math.round(perDay * 10_000));
    }

    private static double minutes(int seconds) {
        return Math.round(seconds / 6.0) / 10.0;
    }
}
