package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.Customer;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.Route;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Example 5: files that no server should believe, a publisher that dies, and two publishers at
 * once. Which check stops each file, and what would happen without it.
 *
 * @author Animesh Kumar Dubey
 */
final class BadFiles {

    private static final int CUSTOMERS = 40;
    private static final Customer GONE = World.customer("exco");
    private static final Customer STRANGER = World.customer("mallory");

    private final World w = new World(Layout.small(), World.shop(CUSTOMERS));
    private final byte[] older;
    private final byte[] good;

    /** Version 4 still has the customer exco; version 5, which all servers have, does not. */
    private BadFiles() {
        w.commit(World.shop(CUSTOMERS));
        w.commit(World.shop(CUSTOMERS));
        w.commit(World.shop(CUSTOMERS).withCustomer(GONE.name(), GONE));
        older = file(Group.REST, 4, w.db.newest().settings(), w.key);
        w.commit(World.shop(CUSTOMERS));
        good = file(Group.REST, 5, w.db.newest().settings(), w.key);
    }

    private byte[] file(Group group, long version, Settings settings, SigningKey key) {
        return SettingsFile.write(w.layout, group, version, w.clock.nowMs(), 0, settings, key).bytes();
    }

    static Map<String, Object> run() {
        BadFiles x = new BadFiles();
        Settings shop = World.shop(CUSTOMERS);
        byte[] flipped = x.file(Group.REST, 6, shop, x.w.key);
        // Inside the key hash of the first customer: 3,200 bytes of header, backends and routes, then name and plan.
        flipped[3_200 + 50] ^= 1;
        List<Object> files = new ArrayList<>();
        files.add(x.bad("cut short after 5,000 bytes", Check.FORMAT,
                Arrays.copyOf(x.file(Group.REST, 6, shop, x.w.key), 5_000)));
        files.add(x.bad("one bit flipped", Check.CHECKSUM, flipped));
        files.add(x.bad("signed with another key", Check.SIGNATURE, x.file(Group.REST, 6,
                shop.withCustomer(STRANGER.name(), STRANGER), SigningKey.generate())));
        files.add(x.bad("meant for the first group", Check.GROUP, x.file(Group.FIRST, 6, shop
                .withCustomer("c-1", null), x.w.key)));
        files.add(x.bad("an older version, sent again", Check.VERSION, x.older));
        files.add(x.bad("a customer without a key", Check.SCHEMA, x.file(Group.REST, 6, shop.withCustomer("c-1",
                new Customer("c-1", "basic", 10, null, null)), x.w.key)));
        files.add(x.bad("a route to an unknown backend", Check.REFERENCES, x.file(Group.REST, 6,
                shop.withRoute("/orders", new Route("/orders", "ordres", "")), x.w.key)));
        files.add(x.bad("nearly empty: 1 customer of 40", Check.SHRUNK, x.file(Group.REST, 6, World.shop(1),
                x.w.key)));
        return map("customers", CUSTOMERS, "files", files, "publisher_dies", publisherDies(), "two_publishers",
                List.of(twoPublishers(true), twoPublishers(false)));
    }

    /** Lets a server that has version 5 find the file: with all checks, without one, and without any. */
    private Map<String, Object> bad(String what, Check expected, byte[] bytes) {
        Object[] all = offer(bytes, Set.of());
        claim(all[0].equals(expected.name().toLowerCase()), what + " was stopped by " + all[0]);
        Object[] withoutOne = offer(bytes, EnumSet.of(expected));
        Object[] without = offer(bytes, EnumSet.allOf(Check.class));
        return map("file", what, "refused_by", all[0], "says", all[1], "without_this_check", withoutOne[2],
                "without_any_check", without[2]);
    }

    private Object[] offer(byte[] bytes, Set<Check> missing) {
        FileChecks checks = w.checks(Group.REST).without(missing);
        MemoryDisk disk = w.disk();
        put("settings-rest-good", good, 5);
        World.Server s = w.server(w.agent("gateway-1", checks, disk, null));
        s.agent.start();
        put("settings-rest-bad", bytes, 6);
        Agent.Outcome outcome = s.agent.poll();
        if (outcome == Agent.Outcome.REFUSED) {
            claim(s.agent.live().version() == 5 && failedPct(s) == 0, "the last good file keeps serving");
            String check = s.agent.refusals().keySet().iterator().next().name().toLowerCase();
            String says = s.agent.problem();
            // The id of the key is random, and the golden file is not.
            return new Object[] {check, says.substring(says.indexOf(": ", says.indexOf(": ") + 1) + 2)
                    .replaceAll("[0-9a-f]{16}", "..."), "refused by " + check};
        }
        List<String> harm = new ArrayList<>();
        if (failedPct(s) > 0) {
            harm.add(failedPct(s) + "% of the requests fail");
        }
        for (Customer c : List.of(GONE, STRANGER)) {
            if (s.send(World.keyOf(c.name()), "GET", "/orders").status() == 200) {
                harm.add(c.name() + " gets in");
            }
        }
        return new Object[] {"nothing", "", String.join(", ", harm)};
    }

    private void put(String object, byte[] bytes, long version) {
        Examples.sure(() -> {
            w.store.put(object, bytes);
            w.store.put(Pointer.name(Group.REST), new Pointer(object, 1, version, version).bytes());
        });
    }

    private static double failedPct(World.Server s) {
        int failed = 0;
        String[] paths = {"/catalog/1", "/orders", "/payments"};
        for (int c = 1; c <= CUSTOMERS; c++) {
            for (String path : paths) {
                failed += s.send(World.keyOf("c-" + c), "GET", path).status() == 200 ? 0 : 1;
            }
        }
        return Examples.percent(failed, CUSTOMERS * paths.length);
    }

    /** Kills the publisher after each of its steps while it publishes version 6. */
    private static List<Object> publisherDies() {
        List<Object> rows = new ArrayList<>();
        for (int n = 1; ; n++) {
            BadFiles x = new BadFiles();
            World w = x.w;
            w.publisher("publisher-0", StepHook.none()).cycle();
            World.Server running = w.server(w.agent("gateway-1", w.checks(Group.REST), w.disk(), null));
            running.agent.start();
            w.commit(World.shop(CUSTOMERS + 1));
            w.clock.advance(4 * World.ROUND_MS);
            CrashPlan crash = new CrashPlan(n);
            w.store.setHook(crash);
            try {
                w.publisher("publisher-1", crash).cycle();
                return rows;
            } catch (SimulatedCrash dead) {
                w.store.setHook(StepHook.none());
            }
            Agent.Outcome outcome = running.agent.poll();
            World.Server fresh = w.server(w.agent("gateway-2", w.checks(Group.REST), w.disk(), null));
            fresh.agent.start();
            claim(outcome == Agent.Outcome.IN_USE && fresh.agent.ready(), "nobody ever reads half a file");
            long seen = running.agent.live().version();
            w.clock.advance(4 * World.ROUND_MS);
            Publisher.Outcome next = w.publisher("publisher-2", StepHook.none()).cycle();
            running.agent.poll();
            rows.add(map("dies_after", crash.trace().get(n - 1), "group", 2 * n <= stepsPerCycle() ? "first" : "rest",
                    "servers_then_have", seen, "new_server_has", fresh.agent.live().version(), "next_publisher",
                    next.name().toLowerCase(), "servers_later_have", running.agent.live().version()));
        }
    }

    private static int stepsPerCycle() {
        CrashPlan all = new CrashPlan(0);
        BadFiles x = new BadFiles();
        x.w.store.setHook(all);
        x.w.publisher("publisher-1", all).cycle();
        return all.trace().size();
    }

    /**
     * The first publisher falls asleep one step before it moves the pointer to version 5. Meanwhile its lease
     * ends, a second one takes over and publishes version 6. Then the first one wakes up.
     */
    private static Map<String, Object> twoPublishers(boolean compare) {
        World w = new BadFiles().w;
        ObjectStore store = compare ? w.store : new CarelessStore(w.store);
        Publisher second = new Publisher("publisher-2", w.db, store, w.layout, w.key, w.clock, 3 * World.ROUND_MS,
                StepHook.none());
        World.Server running = w.server(w.agent("gateway-1", w.checks(Group.REST), w.disk(), null));
        int[] asleep = {0};
        Publisher first = new Publisher("publisher-1", w.db, store, w.layout, w.key, w.clock, 3 * World.ROUND_MS,
                step -> {
                    if (step.equals("the file is written aside") && ++asleep[0] == 2) {
                        w.clock.advance(4 * World.ROUND_MS);
                        w.commit(World.shop(CUSTOMERS + 1));
                        second.cycle();
                        running.agent.start();
                    }
                });
        Publisher.Outcome outcome = first.cycle();
        long before = running.agent.live().version();
        Agent.Outcome poll = running.agent.poll();
        World.Server fresh = w.server(w.agent("gateway-2", w.checks(Group.REST), w.disk(), null));
        fresh.agent.start();
        claim(running.agent.live().version() == before, "a running server never goes back");
        claim(compare == (fresh.agent.live().version() == 6), "compare-and-set protects new servers");
        return map("pointer", compare ? "compare-and-set" : "just written", "sleeper_ends_with",
                outcome.name().toLowerCase(), "running_server_had", before, "its_next_round",
                poll == Agent.Outcome.IN_USE ? "in use" : "refused by "
                        + running.agent.refusals().keySet().iterator().next().name().toLowerCase(),
                "running_server_has", running.agent.live().version(), "new_server_has",
                fresh.agent.live().version());
    }
}
