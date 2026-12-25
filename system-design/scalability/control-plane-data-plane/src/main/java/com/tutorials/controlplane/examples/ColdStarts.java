package com.tutorials.controlplane.examples;

import static com.tutorials.controlplane.examples.Examples.claim;
import static com.tutorials.controlplane.support.Json.map;

import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.data.Live;
import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.support.StepHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Example 3: servers start while there is no control plane. What each of them finds, what it
 * serves, how old that is, and how long it takes.
 *
 * @author Animesh Kumar Dubey
 */
final class ColdStarts {

    private static final long CALL_MS = 40;
    private static final long TIMEOUT_MS = 1_000;
    private static final long DISK_MS = 5;
    private static final long MINUTE = 60_000;
    private static final long DAY = 24 * 60 * MINUTE;

    private enum DiskState { GOOD, OLD, DAMAGED, EMPTY }

    private final World w = new World(Layout.small(), World.shop(20), CALL_MS, TIMEOUT_MS);
    private final byte[] image;
    private final byte[] threeDaysOld;
    private final byte[] last;

    /** Version 3 is in the release image, 5 is three days old, 7 is the last one before the outage. */
    private ColdStarts() {
        Publisher publisher = w.publisher("publisher-1", StepHook.none());
        w.commit(World.shop(21));
        w.commit(World.shop(22));
        image = file();
        w.clock.advance(6 * DAY);
        w.commit(World.shop(23));
        w.commit(World.shop(24));
        threeDaysOld = file();
        w.clock.advance(3 * DAY);
        w.commit(World.shop(25));
        w.commit(World.shop(26));
        last = file();
        publisher.cycle();
        // The control plane is gone from here on. An hour later the servers are started again.
        w.clock.advance(60 * MINUTE);
    }

    private byte[] file() {
        return SettingsFile.write(w.layout, Group.REST, w.db.newest().number(), w.clock.nowMs(), 0,
                w.db.newest().settings(), w.key).bytes();
    }

    static Map<String, Object> run() {
        List<Object> rows = new ArrayList<>();
        for (boolean store : new boolean[] {true, false}) {
            for (DiskState disk : DiskState.values()) {
                rows.add(new ColdStarts().one(disk, store, true));
            }
        }
        rows.add(new ColdStarts().one(DiskState.EMPTY, false, false));
        return map("store_call_ms", CALL_MS, "store_timeout_ms", TIMEOUT_MS, "disk_ms", DISK_MS, "starts", rows,
                "nothing_at_all", nothing(), "fleet", List.of(new ColdStarts().fleet(true),
                        new ColdStarts().fleet(false)));
    }

    private MemoryDisk disk(DiskState state) {
        MemoryDisk disk = new MemoryDisk(w.clock, DISK_MS);
        if (state != DiskState.EMPTY) {
            Examples.sure(() -> disk.save(Agent.SETTINGS, state == DiskState.OLD ? threeDaysOld : last));
        }
        if (state == DiskState.DAMAGED) {
            disk.damage(Agent.SETTINGS);
        }
        return disk;
    }

    private Map<String, Object> one(DiskState state, boolean storeUp, boolean withImage) {
        MemoryDisk disk = disk(state);
        w.store.setDown(!storeUp);
        World.Server s = w.server(w.agent("gateway-1", w.checks(Group.REST), disk, withImage ? image : null));
        long began = w.clock.nowMs();
        boolean ready = s.agent.start();
        long took = w.clock.nowMs() - began;
        Live live = s.agent.live();
        int status = s.send(World.keyOf("c-1"), "GET", "/catalog/1").status();
        claim((status == 200) == ready, "a server that is ready answers, and only that one");
        return map("disk", state.name().toLowerCase(), "store", storeUp ? "there" : "away", "image",
                withImage ? "version 3" : "none", "ready", ready, "version", ready ? live.version() : 0, "from",
                ready ? live.source().name().toLowerCase() : "", "age_minutes", s.agent.ageMs() / MINUTE,
                "start_took_ms", took, "status_of_a_request", status);
    }

    /** A server with nothing at all waits, gets no traffic, and is there soon after the store has come back. */
    private static Map<String, Object> nothing() {
        ColdStarts x = new ColdStarts();
        World.Server s = x.w.server(x.w.agent("gateway-1", x.w.checks(Group.REST), x.disk(DiskState.EMPTY), null));
        x.w.store.setDown(true);
        s.agent.start();
        long began = x.w.clock.nowMs();
        long back = 0;
        while (!s.agent.ready()) {
            if (back == 0 && x.w.clock.nowMs() - began >= 10 * MINUTE) {
                x.w.store.setDown(false);
                back = x.w.clock.nowMs();
            }
            x.w.clock.advance(100);
            s.tick();
        }
        return map("store_back_after_minutes", (back - began) / MINUTE, "ready_ms_after_that",
                x.w.clock.nowMs() - back, "version", s.agent.live().version());
    }

    private Map<String, Object> fleet(boolean storeUp) {
        w.store.setDown(!storeUp);
        int[] from = new int[Live.Source.values().length];
        int wrong = 0;
        long slowest = 0;
        for (int i = 0; i < 200; i++) {
            DiskState state = i < 8 ? DiskState.EMPTY : i < 20 ? DiskState.DAMAGED : DiskState.GOOD;
            World.Server s = w.server(w.agent("gateway-" + i, w.checks(Group.REST), disk(state), image));
            long began = w.clock.nowMs();
            s.agent.start();
            slowest = Math.max(slowest, w.clock.nowMs() - began);
            from[s.agent.live().source().ordinal()]++;
            wrong += s.send(World.keyOf("c-1"), "GET", "/orders").status() == 200 ? 0 : 1;
        }
        return map("store", storeUp ? "there" : "away", "servers", 200, "new_servers", 8, "damaged_disks", 12,
                "from_disk", from[0], "from_store", from[1], "from_image", from[2], "failed_requests", wrong,
                "slowest_start_ms", slowest);
    }
}
