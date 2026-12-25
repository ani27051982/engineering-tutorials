package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Example 2: the admin system is away for an hour. Three ways for a data server to get its
 * settings, once without and once with a restart of all servers in that hour.
 *
 * @author Animesh Kumar Dubey
 */
final class ControlPlaneDown {

    private static final int SERVERS = 2;
    private static final int BEFORE = 10;
    private static final int OUTAGE = 60;
    private static final int AFTER = 10;
    private static final int RESTART = BEFORE + 30;

    private enum Way {
        ASK("ask on every request"), CACHE("keep answers for 60 seconds"),
        MEMORY("keep the last good answer in memory"), FILE("run from the last good file"),
        FILE_NO_STORE("the same, object store away too");

        private final String label;

        Way(String label) {
            this.label = label;
        }
    }

    private final World w = new World(Layout.small(), World.shop(20));
    private final Way way;
    private final boolean restart;
    private final List<MemoryDisk> disks = new ArrayList<>();
    private final List<World.Server> servers = new ArrayList<>();
    private Live answer;
    private boolean down;
    private long asked;

    private ControlPlaneDown(Way way, boolean restart) {
        this.way = way;
        this.restart = restart;
    }

    static Map<String, Object> run() {
        List<Object> rows = new ArrayList<>();
        for (boolean restart : new boolean[] {false, true}) {
            for (Way way : Way.values()) {
                rows.add(new ControlPlaneDown(way, restart).play());
            }
        }
        return map("servers", SERVERS, "outage_minutes", OUTAGE, "restart_after_minutes", RESTART - BEFORE, "rows",
                rows);
    }

    /** What a control plane that is asked directly would answer: the settings of now, or nothing. */
    private Live ask() {
        asked++;
        if (down) {
            return null;
        }
        if (answer == null) {
            answer = new Live(SettingsFile.write(w.layout, Group.REST, 1, w.clock.nowMs(), 0,
                    w.db.newest().settings(), w.key), Live.Source.STORE);
        }
        return answer;
    }

    /**
     * A copy in memory. As a cache, the way most programs have it, it throws the answer away after 60 seconds,
     * whether there is a new one or not. As a last good answer, it asks every five seconds and keeps what it has.
     */
    private Supplier<Live> inMemory(int i, boolean keepLastGood) {
        return new Supplier<>() {
            private Live kept;
            private long until;

            @Override
            public Live get() {
                if (w.clock.nowMs() >= until || kept == null) {
                    Live now = ask();
                    kept = now == null && keepLastGood ? kept : now;
                    // The first answer ends early, so that not all caches run out in the same second.
                    long lifeMs = keepLastGood ? 5_000 : until == 0 ? 5_000 + i * 30_000L : 60_000;
                    until = w.clock.nowMs() + lifeMs;
                }
                return kept;
            }
        };
    }

    private World.Server start(int i) {
        return switch (way) {
            case ASK -> w.server(this::ask);
            case CACHE -> w.server(inMemory(i, false));
            case MEMORY -> w.server(inMemory(i, true));
            default -> {
                World.Server s = w.server(w.agent("gateway-" + i, w.checks(Group.REST), disks.get(i), null));
                s.agent.start();
                yield s;
            }
        };
    }

    private Map<String, Object> play() {
        Publisher publisher = w.publisher("publisher-1", StepHook.none());
        publisher.cycle();
        for (int i = 0; i < SERVERS; i++) {
            disks.add(w.disk());
            servers.add(start(i));
        }
        int minutes = BEFORE + OUTAGE + AFTER;
        long[] failed = new long[minutes / 10];
        long requests = 0;
        for (int second = 0; second < minutes * 60; second++) {
            int minute = second / 60;
            down = minute >= BEFORE && minute < BEFORE + OUTAGE;
            w.store.setDown(down && way == Way.FILE_NO_STORE);
            if (restart && second == RESTART * 60) {
                for (int i = 0; i < SERVERS; i++) {
                    servers.set(i, start(i));
                }
            }
            if (!down && second % 5 == 0) {
                publisher.cycle();
            }
            for (World.Server s : servers) {
                if (way == Way.FILE || way == Way.FILE_NO_STORE) {
                    s.tick();
                }
                requests++;
                String key = World.keyOf("c-" + (1 + requests % 20));
                failed[minute / 10] += s.send(key, "GET", "/catalog/" + second).status() == 200 ? 0 : 1;
            }
            w.clock.advance(1_000);
        }
        long all = Arrays.stream(failed).sum();
        boolean survives = way == Way.FILE || way == Way.FILE_NO_STORE || way == Way.MEMORY && !restart;
        claim(survives == (all == 0), way + " failed " + all);
        List<Object> share = new ArrayList<>();
        for (long f : failed) {
            share.add(Examples.percent(f, requests / failed.length));
        }
        return map("way", way.label, "all_servers_restarted", restart, "requests", requests, "failed", all,
                "failed_pct_per_10_minutes", share, "questions_to_the_control_plane", asked);
    }
}
