package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.AuditLog;
import com.tutorials.controlplane.control.Fleet;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.control.SettingsService;
import com.tutorials.controlplane.settings.Backend;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Example 6: a change that passes every check and is still wrong. To all servers at once, or to a
 * small group first that is watched.
 *
 * @author Animesh Kumar Dubey
 */
final class WrongButValid {

    private static final int SERVERS = 20;
    private static final int IN_FIRST_GROUP = 2;
    private static final int MINUTES = 11;
    private static final int PERSON_NOTICES_AFTER = 600;
    /** Three requests out of ten are orders. */
    private static final String[] PATHS = {"/catalog/1", "/orders", "/catalog/2", "/payments", "/catalog/3",
        "/orders", "/catalog/4", "/catalog/5", "/orders", "/catalog/6"};

    private final World w = new World(Layout.small(), World.shop(20));
    private final AuditLog audit = new AuditLog(w.clock);
    private final SettingsService service = new SettingsService(w.db, w.layout, () -> "", w.clock);
    private final Rollout rollout = new Rollout(w.db, service, new Fleet(w.store), audit, w.clock,
            Rollout.Rule.standard());
    private final Publisher publisher = w.publisher("publisher-1", StepHook.none());
    private final List<World.Server> servers = new ArrayList<>();

    private WrongButValid() {
        publisher.cycle();
        for (int i = 0; i < SERVERS; i++) {
            Group group = i < IN_FIRST_GROUP ? Group.FIRST : Group.REST;
            servers.add(w.server(w.agent("gateway-" + (i + 1), w.checks(group), w.disk(), null)));
            servers.get(i).agent.start();
        }
    }

    static Map<String, Object> run() {
        Settings shop = World.shop(20);
        Settings wrong = shop.withRoute("/orders", new Route("/orders", "catalog", ""));
        Settings right = shop.withBackend("orders", new Backend("orders", List.of("orders-2:80", "orders-3:80")));
        List<Object> rows = List.of(new WrongButValid().play("orders go to the catalog", wrong, true),
                new WrongButValid().play("orders go to the catalog", wrong, false),
                new WrongButValid().play("a good change", right, true),
                new WrongButValid().play("a good change", right, false));
        return map("servers", SERVERS, "first_group", IN_FIRST_GROUP, "requests_per_second", SERVERS,
                "share_of_orders_pct", 30, "a_person_notices_after_s", PERSON_NOTICES_AFTER, "rows", rows);
    }

    private Map<String, Object> play(String change, Settings settings, boolean everywhere) {
        // One minute of ordinary traffic first, so that there is something to compare with.
        long[] sum = new long[2];
        run(0, 60, sum, new HashSet<>(), false);
        long began = w.clock.nowMs();
        long version = w.db.commit(1, settings, false, everywhere, "pat", change).number();
        long[] during = new long[2];
        Set<Integer> hit = new HashSet<>();
        long everybody = 0;
        long back = 0;
        for (int second = 0; second < MINUTES * 60; second++) {
            if (everywhere && !change.startsWith("a good") && second == PERSON_NOTICES_AFTER) {
                service.rollback(1, version, "pat");
            }
            run(second, second + 1, during, hit, true);
            if (everybody == 0 && servers.stream().allMatch(s -> s.agent.live().version() == version)) {
                everybody = w.clock.nowMs() - began;
            }
            if (back == 0 && servers.stream().allMatch(s -> s.agent.live().version() > version)) {
                back = w.clock.nowMs() - began;
            }
        }
        claim(change.startsWith("a good") == (during[1] == 0), change + ": " + during[1] + " failed");
        return map("change", change, "how", everywhere ? "all servers at once" : "first group first", "requests",
                during[0], "failed", during[1], "failed_pct", Math.round(10_000.0 * during[1] / during[0]) / 100.0,
                "servers_hit", hit.size(), "everywhere_after_s", everybody / 1_000, "back_after_s", back / 1_000,
                "decided_by", decision());
    }

    private String decision() {
        List<AuditLog.Entry> entries = audit.entries();
        return entries.isEmpty() ? "a person" : entries.getLast().what() + ": " + entries.getLast().outcome();
    }

    private void run(int from, int to, long[] sum, Set<Integer> hit, boolean watch) {
        for (int second = from; second < to; second++) {
            if (second % 5 == 0) {
                publisher.cycle();
                rollout.step();
            }
            for (int i = 0; i < SERVERS; i++) {
                servers.get(i).tick();
                String path = PATHS[(second + i) % PATHS.length];
                boolean ok = servers.get(i).send(World.keyOf("c-" + (1 + i)), "GET", path).status() == 200;
                sum[0]++;
                if (!ok) {
                    sum[1]++;
                    hit.add(i);
                }
            }
            w.clock.advance(1_000);
        }
        claim(watch || sum[1] == 0, "ordinary traffic does not fail");
    }
}
