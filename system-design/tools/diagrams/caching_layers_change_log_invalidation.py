"""Diagrams of system-design/caching-layers/change-log-invalidation (Java 21).

architecture: client, app server, database with its commit log, the invalidator (reader, one
              queue per cache node, packets, saved position) and the cache nodes; then the
              rule that each part keeps.
algorithms:   (1) a crash at every step of the write path and of the invalidator;
              (2) the version rule against slow fills, reordered and repeated deletes;
              (3) downtime, replay and when the position is saved;
              (4) a cache node that was cut off: hints, flush, TTL, gate.
scaling:      (1) the virtual-clock load test, six ways to delete keys; (2) batching: packets
              against delay at two write rates; (3) stale reads per second while the
              invalidator is down.

Every number drawn is read from caching-layers/change-log-invalidation/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "caching-layers/change-log-invalidation"
RED, GREEN, AMBER, BLUE = (PAL[k][0] for k in ("red", "green", "amber", "blue"))


def _lines(c, x, y, items, size=15, step=22, width=830, gap=0):
    """Wrapped lines of (text, color, bold) or plain strings. Returns the next y."""
    for item in items:
        text, color, bold = (item, INK, False) if isinstance(item, str) else item
        for part in wrap(text, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=color)
            y += step
        y += gap
    return y


def _table(c, y, cols, rows, size=15, step=30):
    """Header and rows. ``cols`` is (x, title); a cell is a string or (string, color)."""
    for x, title in cols:
        c.text(x, y, title, 14, bold=True, color=QUIET)
    y += 26
    for row in rows:
        for (x, _), cell in zip(cols, row):
            text, color = cell if isinstance(cell, tuple) else (cell, INK)
            c.text(x, y, text, size, bold=isinstance(cell, tuple), color=color)
        y += step
    return y


def _count(n):
    """A number of stale things: green when there are none."""
    return f"{n:,}", GREEN if n == 0 else RED


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    setup = golden(PATTERN, "load_test.json")["setup"]
    c = Canvas(1140, "Change-log invalidation: the commit log deletes the cache keys",
               "caching-layers/change-log-invalidation/ (Java 21). A write is finished when it is in the database; "
               "the cache follows from the log.")
    blue, green, amber = PAL["blue"][0], PAL["green"][0], PAL["amber"][0]
    client = box(c, 30, 200, 240, 340, "Client", ["GET /items/{id}", "PUT /items/{id}"], "gray", title_size=20,
                 line_size=16)
    _lines(c, 30, 358, [
        ("Load test", INK, True), f"{setup['requestsPerSecond']:,} requests/s,",
        f"{setup['cacheNodes']} cache nodes,", f"{setup['items']:,} items,", f"log lag {setup['logLagMs']} ms",
    ], size=16, step=24, width=300)
    app = box(c, 370, 170, 710, 370, "App server", ["read: cache first,", "then database and fill",
                                                    "write: commit, then", "delete keys (optional)"], "blue",
              title_size=20, line_size=16)

    # Each rule is written inside the layer that keeps it.
    zone(c, 1010, 130, 1770, 530, "Cache nodes on a hash ring", "blue")
    for i in range(3):
        x = 1030 + i * 250
        box(c, x, 180, x + 220, 370, f"cache-{i + 1}",
            ["entries, each with", "the version it", "was read at", "tombstones", "floor"], "blue",
            title_size=19, line_size=16)
    y = _lines(c, 1030, 386, [
        ("Rule: refuse a fill that was read before the newest delete of its key.", blue, True),
        "Order and repeats do not matter.",
    ], size=16, step=24, width=720)
    _lines(c, 1030, y + 10, [
        ("Node that was cut off: serve nothing until hints or a flush are done", blue, True),
        "and the log is settled up to its return.",
    ], size=16, step=24, width=720)

    zone(c, 30, 520, 740, 1040, "Database", "green")
    _lines(c, 50, 712, [
        ("Rule: the row and its log record are one commit,", green, True),
        "so there is no change without a record.",
    ], size=16, step=24, width=280)
    table = box(c, 370, 570, 710, 690, "items table", ["rows by id and category"], "green", title_size=19,
                line_size=16)
    log = box(c, 370, 850, 710, 990, "commit log", ["partitions, read by position", "row before, row after,",
                                                    "commit version"], "green", title_size=19, line_size=16)

    zone(c, 1010, 620, 1770, 1040, "Invalidator", "amber")
    _lines(c, 1030, 664, [
        ("Rule: save a position only when everything before it is acknowledged, or saved as a hint.", amber, True),
        "A crash repeats deletes and loses none.",
    ], size=16, step=23, width=236)
    reader = box(c, 1030, 850, 1225, 990, "Reader", ["next records;", "change to keys:", "item, categories"],
                 "amber", title_size=19, line_size=16)
    queues = box(c, 1292, 850, 1488, 990, "Queues", ["one per cache node;", "one delete per key,",
                                                     "highest version"], "amber", title_size=19, line_size=16)
    packets = box(c, 1292, 670, 1488, 790, "Packets", ["50 deletes or 5 ms,", "whichever is first"], "amber",
                  title_size=19, line_size=16)
    ack = box(c, 1555, 670, 1750, 790, "Settled?", ["position moves past", "acknowledged", "deletes only"], "amber",
              title_size=19, line_size=16)
    store = box(c, 1555, 850, 1750, 990, "Checkpoint", ["position, hints for", "dead nodes, flushes;", "one write"],
                "purple", title_size=19, line_size=16)

    c.arrow([(client.x1, client.cy), (app.x0, client.cy)])
    c.arrow([(app.x1, 220), (1010, 220)], "get, fill with version", at=(852, 220), label_size=17)
    c.arrow([(app.x1, 320), (1010, 320)], "delete key (fast path)", at=(852, 320), dash=True, label_size=17)
    c.arrow([(app.cx, app.y1), (app.cx, table.y0)], "read, commit", at=(app.cx, 446), label_size=17)
    c.arrow([(table.cx, table.y1), (log.cx, log.y0)], "same commit", at=(table.cx, 765), label_size=17)
    c.arrow([(log.x1, 920), (reader.x0, 920)], "tail from the position", at=(875, 920), label_size=17)
    c.arrow([(reader.x1, 920), (queues.x0, 920)])
    c.text_c((reader.x1 + queues.x0) / 2, 900, "keys", 16, color=QUIET)
    c.arrow([(queues.cx, queues.y0), (packets.cx, packets.y1)])
    c.arrow([(packets.cx, packets.y0), (packets.cx, 530)], "deletes", at=(packets.cx, 582), label_size=17)
    c.arrow([(packets.x1, 730), (ack.x0, 730)])
    c.text_c((packets.x1 + ack.x0) / 2, 710, "acks", 16, color=QUIET)
    c.arrow([(ack.cx, ack.y1), (store.cx, store.y0)])
    c.text(ack.cx + 12, 807, "save", 16, color=QUIET)
    c.arrow([(store.cx, store.y1), (store.cx, 1016), (reader.cx, 1016), (reader.cx, reader.y1)],
            "after a crash: start from here", at=(1390, 1016), color=PAL["purple"][0], dash=True, label_size=17)
    legend(c, [("gray", "client"), ("blue", "request path, cache"), ("green", "database"), ("amber", "invalidator"),
               ("purple", "durable state"), ("arrow", "main path"), ("dash", "optional"),
               ("dash-purple", "restart")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
STEP = {"REQUEST_RECEIVED": "request received", "COMMITTED": "commit", "KEY_DELETED": "one more key deleted",
        "BEFORE_ANSWER": "before the answer", "RECORD_QUEUED": "record queued", "PACKET_BUILT": "packet built",
        "DELETE_APPLIED": "one more delete applied", "PACKET_ACKED": "packet acknowledged",
        "POSITION_SAVED": "position saved"}


def _crash(c, x):
    zone(c, 20, 130, 890, 800, "1. A crash at every step (crash_at_every_step.json)", "red")
    c.text(40, 172, "One write makes 3 keys old. The app server dies after:", 15, bold=True)
    app = x["appServerDies"]["deleteFromTheApp"]
    log = {r["diesAfter"]: len(r["staleKeys"]) for r in x["appServerDies"]["deleteFromTheLog"]}
    rows = []
    for r in app:
        if r["diesAfter"] != "no crash":
            rows.append((STEP[r["diesAfter"]], "yes" if r["committed"] else "no", _count(len(r["staleKeys"])),
                         _count(log.get(r["diesAfter"], 0))))
    y = _table(c, 202, [(60, "step"), (330, "committed"), (460, "stale: app deletes"), (660, "stale: log deletes")],
               rows, step=26)
    inv = x["invalidatorDies"]
    c.text(40, y + 14, f"Two writes, {inv['deletesNeeded']} old keys. The invalidator dies after:", 15, bold=True)
    rows = []
    for i, r in enumerate(inv["runs"]):
        if r["diesAfter"] != "no crash":
            rows.append((f"{i + 1}. {STEP[r['diesAfter']]}", f"{r['staleWhileDead']}", _count(r["staleAfterReplay"]),
                         f"{r['deletesApplied']}"))
    _table(c, y + 44, [(60, "step"), (330, "stale while dead"), (510, "after the replay"),
                       (690, "deletes applied")], rows, step=26)


def _versions(c, x):
    zone(c, 910, 130, 1780, 800, "2. The version rule (out_of_order.json)", "blue")
    y = 172
    for title, key in (("A fill arrives after the delete", "slowFill"),
                       ("Deletes from two log partitions, in the wrong order", "twoLogPartitions")):
        good, bad = x[key]["versions"], x[key]["noVersions"]
        c.text(930, y, title, 15, bold=True)
        y += 28
        for i, event in enumerate(good["events"][:-1]):
            chip(c, 940, y, f"{i + 1}. {event}", "gray", size=14, h=28, pad=8)
            y += 34
        for label, r in (("with versions", good), ("without", bad)):
            stale = len(r["staleKeys"])
            c.text(950, y + 2, label, 15, bold=True)
            c.text(1090, y + 2, r["events"][-1] + (", an old value stays cached" if stale else ", nothing old"), 15,
                   color=RED if stale else GREEN)
            y += 26
        y += 16
    good, bad = x["repeatedDelete"]["versions"], x["repeatedDelete"]["noVersions"]
    c.text(930, y, "The same delete again, after the key was filled", 15, bold=True)
    c.text(950, y + 28, "with versions", 15, bold=True)
    c.text(1090, y + 28, f"the entry stays, {good['extraDatabaseReads']} extra database reads", 15, color=GREEN)
    c.text(950, y + 54, "without", 15, bold=True)
    c.text(1090, y + 54, f"the fresh entry is lost, {bad['extraDatabaseReads']} extra database read", 15, color=RED)
    late = x["fillAfterTheTombstoneIsGone"]
    _lines(c, 930, y + 94, [
        (f"The tombstone lives {late['tombstoneTtlMs'] // 1000} s, the fill needs {late['fillArrivesAfterMs'] // 1000} "
         "s", INK, True),
        f"The node keeps the highest version it has forgotten, the floor: {late['floor']}. The fill was read at "
        f"version {late['fillVersion']}, so it is refused.",
    ], width=820)


def _downtime(c, x):
    zone(c, 20, 820, 890, 1330, "3. Downtime and replay (downtime_and_replay.json)", "amber")
    d = x["fiveSecondsDown"]
    c.text(40, 862, f"{d['writesPerSecond']:,} writes/s on 2,000 cached items while the invalidator is down:", 15,
           bold=True)
    y = 892
    c.text(60, y, "down", 14, bold=True, color=QUIET)
    c.text(140, y, "stale keys", 14, bold=True, color=QUIET)
    c.text(700, y, "log records", 14, bold=True, color=QUIET)
    y += 26
    for t in d["timeline"]:
        w = 480 * t["staleKeys"] / 2_020
        c.text(60, y + 2, f"{t['downForMs'] // 1000} s", 15)
        c.rect(140, y, 140 + w, y + 22, 4, PAL["red"][1], PAL["red"][0], 1.4)
        c.text(148 + w, y + 2, f"{t['staleKeys']:,}", 15, bold=True, color=RED)
        c.text(700, y + 2, f"{t['logRecordsWaiting']:,}", 15)
        y += 29
    y = _lines(c, 40, y + 6, [
        (f"Replay at {d['replayRecordsPerSecond']:,} records/s: caught up after {d['caughtUpAfterMs']} ms, "
         f"{d['staleKeysAfterCatchUp']} stale keys. {d['keysToDelete']:,} deletes became {d['deletesSent']:,} in "
         f"{d['packets']} packets.", GREEN, True),
    ], width=830, gap=8)
    a = x["positionSaved"]["afterTheAcknowledgement"]
    b = x["positionSaved"]["beforeTheDeletesAreSent"]
    y = _table(c, y, [(40, "position saved"), (330, "crash positions tried"), (540, "runs with stale keys"),
                      (740, "repeated")],
               [("before the deletes", f"{b['crashPositions']}", _count(b["runsThatLeaveStaleKeys"]),
                 f"{b['deletesRepeatedOverAllRuns']}"),
                ("after they are acknowledged", f"{a['crashPositions']}", _count(a["runsThatLeaveStaleKeys"]),
                 f"{a['deletesRepeatedOverAllRuns']}")], step=26)
    t = x["logRemovedDuringTheDowntime"]
    _lines(c, 40, y + 8, [
        f"The log was cut while it was down: nobody knows what was missed, so all {t['nodesFlushed']} nodes are "
        f"flushed. Stale keys: {t['staleKeysBefore']} before, {t['staleKeysAfter']} after.",
    ], width=830)


def _node(c, x):
    zone(c, 910, 820, 1780, 1330, "4. A cache node was cut off and comes back (node_down.json)", "purple")
    first = x["hintsFit"]
    _lines(c, 930, 862, [
        (f"cache-2 holds {first['entriesOnTheNode']} entries and misses deletes for {first['keysMissed']} of them.",
         INK, True),
        f"The log is not held up: {first['logRecordsHeldUp']} records wait for the dead node.",
    ], width=830)
    names = (("hintsFit", "hints fit"), ("boundPassedThenFlush", "too many: flush the node"),
             ("boundPassedThenTtl", "too many: wait for the TTL"), ("hintsFitButNoGate", "hints fit, no gate"))
    rows = []
    for key, label in names:
        r = x[key]
        rows.append((label, ("old value", RED) if r["firstReadIsStale"] else ("from database", GREEN),
                     f"{r['entriesLeft']}", _count(r["staleKeysAfter"]), f"{r['databaseReadsToRefillTheNode']}"))
    y = _table(c, 922, [(930, "what happens"), (1190, "first read"), (1340, "entries kept"), (1470, "stale after"),
                        (1600, "reads to refill")], rows, step=32)
    _lines(c, 930, y + 14, [
        ("Hints", INK, True),
        "Deletes for a dead node are saved with the position: at most a fixed number of keys, the highest version of "
        "each.",
        ("Gate", INK, True),
        "A node that was away serves nothing until the invalidator opens it. Until then its keys are read from the "
        "database.",
        ("Flush", INK, True),
        "Above the bound the list is dropped, and everything read before the last missed version goes. The other "
        "nodes keep their entries.",
    ], width=830, gap=3)


def algorithms() -> Canvas:
    c = Canvas(1420, "Change-log invalidation: crashes, order, replay, dead nodes",
               "Every number is from a worked example in caching-layers/change-log-invalidation/tests/regression/"
               "golden/ (make golden).")
    _crash(c, golden(PATTERN, "crash_at_every_step.json"))
    _versions(c, golden(PATTERN, "out_of_order.json"))
    _downtime(c, golden(PATTERN, "downtime_and_replay.json"))
    _node(c, golden(PATTERN, "node_down.json"))
    legend(c, [("green", "nothing stale"), ("red", "stale data"), ("gray", "event"), ("blue", "cache"),
               ("amber", "invalidator"), ("purple", "dead node")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load(c, x):
    s = x["setup"]
    zone(c, 20, 130, 1780, 626, f"1. Load test on a virtual clock: {s['requestsPerSecond']:,} requests/s for "
                                f"{s['seconds']} s, {s['writePercent']:g}% writes, {s['appCrashPercentOfWrites']:g}% "
                                "of writes lose their app server (load_test.json)", "blue")
    cols = [(40, "who deletes"), (320, "stale reads"), (720, "longest staleness"), (920, "delete packets"),
            (1290, "useful deletes"), (1450, "DB reads/s"), (1580, "stale keys left")]
    groups = (("The invalidator runs all the time", x["invalidatorRuns"]),
              (f"The invalidator is down from second {s['invalidatorStopsAtSecond']} to "
               f"{s['invalidatorIsBackAtSecond']}", x["invalidatorStopsForTwoSeconds"]))
    peak_stale = max(r["staleReads"] for _, g in groups for r in g)
    peak_packets = max(r["packets"] for _, g in groups for r in g)
    y = 176
    for title, rows in groups:
        c.text(40, y, title, 16, bold=True, color=BLUE)
        y += 28
        for cx, h in cols:
            c.text(cx, y, h, 14, bold=True, color=QUIET)
        y += 24
        for r in rows:
            c.text(40, y + 2, r["strategy"], 15, bold=True)
            w = max(3, 300 * r["staleReads"] / peak_stale)
            c.rect(320, y, 320 + w, y + 22, 4, PAL["red"][1], RED, 1.4)
            c.text(328 + w, y + 2, f"{r['staleReads']:,}", 15, bold=True, color=RED)
            ms = r["longestStaleMs"]
            c.text(720, y + 2, f"{ms:.1f} ms" if ms < 100 else f"{ms / 1000:.1f} s", 15, bold=True,
                   color=GREEN if ms < 20 else AMBER if ms < 3_000 else RED)
            w = max(3, 270 * r["packets"] / peak_packets)
            c.rect(920, y, 920 + w, y + 22, 4, PAL["blue"][1], BLUE, 1.4)
            c.text(928 + w, y + 2, f"{r['packets']:,}", 15, bold=True, color=BLUE)
            c.text(1290, y + 2, f"{r['usefulPercent']:g}%", 15)
            c.text(1450, y + 2, f"{r['dbReadsPerSecond']}", 15)
            left, color = _count(r["staleKeysAtEnd"])
            c.text(1580, y + 2, left, 15, bold=True, color=color)
            y += 28
        y += 14


def _batching(c, x):
    zone(c, 20, 646, 1080, 1150, "2. Batching: packets against delay (batching.json)", "amber")
    y = 690
    for key, title in (("writesPerSecond1000", "1,000 writes/s"), ("writesPerSecond10000", "10,000 writes/s")):
        rows = x[key]
        c.text(40, y, f"{title}, 2 keys each, 4 cache nodes", 15, bold=True)
        y += 25
        for cx, h in ((40, "batch, delay"), (200, "packets in 2 s"), (640, "deletes per packet"),
                      (820, "mean delay"), (950, "longest")):
            c.text(cx, y, h, 14, bold=True, color=QUIET)
        y += 23
        peak = max(r["packets"] for r in rows)
        for r in rows:
            c.text(40, y + 1, f"{r['batchSize']}, {r['flushDelayMs']} ms", 14)
            w = max(3, 340 * r["packets"] / peak)
            c.rect(200, y, 200 + w, y + 18, 4, PAL["amber"][1], AMBER, 1.4)
            c.text(208 + w, y + 1, f"{r['packets']:,}", 14, bold=True, color=AMBER)
            c.text(640, y + 1, f"{r['deletesPerPacket']:g}", 14)
            c.text(820, y + 1, f"{r['meanDelayMs']:g} ms", 14)
            c.text(950, y + 1, f"{r['longestDelayMs']:g} ms", 14)
            y += 24
        y += 16


def _outage(c, x):
    zone(c, 1100, 646, 1780, 1150, "3. Stale reads per second around the stop", "red")
    s = x["setup"]
    rows = {r["strategy"]: r["staleBySecond"] for r in x["invalidatorStopsForTwoSeconds"]}
    names = (("log deletes, batched", "red"), ("both", "green"))
    first, last = 5, 13
    peak = max(max(rows[n][first:last + 1]) for n, _ in names)
    base, height = 980, 220
    slot = 600 / (last - first + 1)
    c.line([(1130, base), (1750, base)], QUIET, 2)
    for i, second in enumerate(range(first, last + 1)):
        x0 = 1140 + i * slot
        for j, (name, kind) in enumerate(names):
            v = rows[name][second]
            h = max(2, height * v / peak)
            bx = x0 + 4 + j * 28
            c.rect(bx, base - h, bx + 25, base, 2, PAL[kind][1], PAL[kind][0], 1.4)
            c.text(bx + 12.5, base - h - 19, f"{v:,}", 11, anchor="m", color=PAL[kind][0])
        c.text(x0 + 32, base + 6, str(second), 14, anchor="m", color=QUIET)
    c.text(1440, base + 28, "second of the run", 14, anchor="m", color=QUIET)
    chip(c, 1130, 688, "log deletes, batched", "red", size=14, h=28, pad=10)
    chip(c, 1320, 688, "both", "green", size=14, h=28, pad=10)
    _lines(c, 1120, base + 62, [
        f"While the invalidator is down (seconds {s['invalidatorStopsAtSecond']} and "
        f"{s['invalidatorIsBackAtSecond'] - 1}), every write leaves old keys if only the log deletes them. With "
        "app deletes as well, only the keys of dead app servers stay old, until the replay.",
    ], width=640)


def scaling() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1240, "Change-log invalidation at scale: staleness, packets, database load",
               "Numbers from the simulation and examples in caching-layers/change-log-invalidation/tests/regression/"
               "golden/ (make golden).")
    _load(c, load)
    _batching(c, golden(PATTERN, "batching.json"))
    _outage(c, load)
    legend(c, [("red", "stale data"), ("green", "none, or short"), ("blue", "packets"), ("amber", "batching")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
