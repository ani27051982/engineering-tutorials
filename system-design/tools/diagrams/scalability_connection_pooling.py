"""Diagrams of system-design/scalability/connection-pooling (Java): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
scalability/connection-pooling/tests/regression/golden/*.json, so the images
show what the lesson code produced on its virtual clock (the pool-size sweep,
acquire timeouts and fairness, lifetimes with and without jitter, validation,
the fleet against max_connections, the reconnect storm, read-your-writes and
the load test).

Author: Animesh Kumar Dubey
"""

from decimal import ROUND_HALF_UP, Decimal

from render_diagrams import (EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

PATTERN = "scalability/connection-pooling"

GRID = (226, 230, 236)


def _g(name):
    return golden(PATTERN, name + ".json")


def _n(value, places=0):
    """Rounds halves up, as the lesson's Java tables do (Python's own format rounds them to even)."""
    return f"{Decimal(str(value)).quantize(Decimal(1).scaleb(-places), ROUND_HALF_UP):,}"


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _row(c: Canvas, y, cells, size=15, bold=False):
    """cells: (x, text, anchor) triples on one line."""
    for x, s, anchor in cells:
        c.text(x, y, s, size, bold=bold, anchor=anchor)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1300, "Connection pooling: one application instance, its pools and the databases",
               "scalability/connection-pooling/ (Java 21). A pool per shard and role, a small reports pool, and a "
               "pooler for big fleets.")
    teal, blue, purple = PAL["teal"][0], PAL["blue"][0], PAL["purple"][0]
    zone(c, 20, 130, 1200, 946, "Application instance (PoolHttpServer, PoolSystem)", "blue")
    hd = box(c, 80, 180, 360, 300, "HTTP handler", ["X-Request-Id, JSON log line", "POST /orders,",
                                                    "GET /orders/{user}"], "blue", title_size=20, line_size=16)
    rt = box(c, 560, 180, 1020, 300, "ShardRouter", ["hash slot (64) -> shard", "read-your-writes: replica or primary"],
             "purple", title_size=20, line_size=17)
    zone(c, 440, 366, 1180, 780, "ConnectionPool (x 4)", "teal", size=18)
    c.text(724, 376, "one per shard and role", 17, color=teal)
    wq = box(c, 456, 416, 766, 566, "acquire(requestId, origin)",
             ["idle? hand out the most recent", "else wait in a queue (FIFO or", "LIFO) until the acquire timeout"],
             "teal", title_size=19, line_size=16)
    lk = box(c, 870, 416, 1164, 566, "Lease (borrowed)",
             ["leak timer: warns with origin", "(on in the reports pool); broken", "-> close, flush, retry once"], "amber",
             title_size=19, line_size=16)
    hk = box(c, 456, 632, 766, 762, "Housekeeping", [
        "every 1 s: refill to min idle;", "lifetime, idle timeout, keepalive:", "off here, on in the examples"],
             "teal", title_size=19, line_size=16)
    cr = box(c, 870, 632, 1164, 762, "Creator", ["at most 4 opens at a time,", "connect timeout, back-off with",
                                                 "jitter after a refused connect"], "teal", title_size=19, line_size=16)
    mt = box(c, 80, 420, 360, 600, "GET /metrics, /pools", ["active, idle, pending,", "timeouts, created,",
                                                            "closed by reason,", "wait p99"], "gray", title_size=19,
             line_size=17)
    rp = box(c, 80, 796, 540, 916, "Reports pool (bulkhead)",
             ["2 connections, 100 ms wait,", "leak threshold 2 s, on a replica"], "red", title_size=20, line_size=17)
    c.text(570, 872, "Every pool is a fixed size (min idle = max) unless told otherwise;", 16, color=QUIET)
    c.text(570, 896, "checkout pools 8 each: 2 shards x 2 roles x 8 + 2 = 34 sessions.", 16, color=QUIET)

    zone(c, 1300, 130, 1780, 760, "Databases (DatabaseServer)", "green")
    c.text(1318, 168, "8 cores each; a session costs 10 MB and", 16, color=QUIET)
    c.text(1318, 192, "5.5 ms to open (TCP, TLS, auth, start)", 16, color=QUIET)
    dbs = [("s0-primary", "writes, max_connections 100"), ("s0-replica", "reads, 20 ms behind"),
           ("s1-primary", "writes, max_connections 100"), ("s1-replica", "reads, 20 ms behind")]
    dbb = [box(c, 1360, 236 + i * 112, 1730, 320 + i * 112, name, [note], "green", title_size=19, line_size=16)
           for i, (name, note) in enumerate(dbs)]

    zone(c, 20, 996, 1780, 1184, "At fleet scale", "blue")
    fl = box(c, 80, 1050, 400, 1160, "50 instances", ["one pool of 20 each:", "1,000 connections wanted"],
             "blue", title_size=20, line_size=17)
    pb = box(c, 720, 1050, 1080, 1160, "PgBouncer-style pooler", ["transaction pooling"], "teal", title_size=20,
             line_size=17)
    one = box(c, 1360, 1050, 1730, 1160, "one database", ["max_connections 500", "20 server sessions"], "green",
              title_size=20, line_size=17)

    c.arrow([(hd.x1, 240), (rt.x0, 240)])
    c.text_c(460, 222, "orders", 17, color=QUIET)
    c.arrow([(700, rt.y1), (700, wq.y0)])
    c.text(714, 326, "acquire", 17, color=QUIET)
    c.arrow([(hd.x0, 240), (50, 240), (50, rp.cy), (rp.x0, rp.cy)])
    c.text(62, 700, "GET /reports", 17, color=QUIET)
    c.arrow([(220, hd.y1), (220, mt.y0)])
    c.text(234, 350, "GET /metrics", 17, color=QUIET)
    c.arrow([(440, 510), (mt.x1, 510)], color=blue, dash=True)
    c.text_c(400, 492, "counts", 17, color=blue)
    c.arrow([(260, rp.y0), (260, mt.y1)], color=blue, dash=True)
    c.text(274, 700, "counts", 17, color=blue)
    # inside the pool: a connection is opened, handed out, given back
    c.arrow([(wq.x1, 450), (lk.x0, 450)], color=teal)
    c.text_c(818, 432, "hand out", 17, color=teal)
    c.arrow([(lk.x0, 500), (wq.x1, 500)], color=teal)
    c.text_c(818, 482, "close()", 17, color=teal)
    c.arrow([(cr.x0, 660), (818, 660), (818, 546), (wq.x1, 546)], color=teal)
    c.text(828, 590, "new connection", 17, color=teal)
    c.arrow([(610, hk.y0), (610, wq.y1)], dash=True)
    c.text(598, 588, "closes idle", 17, color=QUIET, anchor="r")
    c.arrow([(hk.x1, 730), (cr.x0, 730)])
    c.text_c(818, 712, "refill", 17, color=QUIET)
    # statements go to one database per pool, sessions are opened by the creator
    c.line([(lk.x1, 490), (1250, 490)], EDGE, 3)
    c.line([(1250, dbb[0].cy), (1250, dbb[3].cy)], EDGE, 3)
    for b in dbb:
        c.arrow([(1250, b.cy), (b.x0, b.cy)])
    c.text_c(1250, 260, "queries", 17, color=QUIET)
    c.arrow([(cr.x1, 720), (1300, 720)], dash=True)
    c.text(1212, 730, "opens", 17, color=QUIET)
    c.arrow([(rp.x1, rp.cy), (1755, rp.cy), (1755, dbb[1].cy), (dbb[1].x1, dbb[1].cy)], "report statements",
            at=(1400, rp.cy), label_size=17)
    c.arrow([(300, 946), (300, fl.y0)], color=purple, dash=True)
    c.text(314, 960, "many such instances", 17, color=purple)
    c.arrow([(fl.x1, fl.cy), (pb.x0, pb.cy)])
    c.text_c(560, 1087, "1,000 client connections", 17, color=QUIET)
    c.arrow([(pb.x1, pb.cy), (one.x0, one.cy)])
    c.text_c(1220, 1087, "transactions", 17, color=QUIET)
    legend(c, [("blue", "application"), ("purple", "shard router"), ("teal", "connection pool, pooler"),
               ("amber", "borrowed connection"), ("red", "reports pool"), ("green", "database"), ("gray", "metrics"),
               ("arrow", "call, statement"), ("arrow-teal", "connection handed over"),
               ("dash", "opens or closes a session"), ("dash-blue", "read at scrape"),
               ("dash-purple", "one of many instances")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _sizing_panel(c: Canvas) -> None:
    s = _g("sizing_and_waiting")
    zone(c, 20, 130, 890, 700, "1. How big? Formula, Little's law, measured (sizing_and_waiting.json)", "blue")
    y = _para(c, 40, 168, f"Formula: 8 cores x 2 + 1 spindle = {s['formula']}. Little's law: 4,000 requests/s x "
                          f"{s['holdMs']} ms held = {s['littlesLawBusy']} busy on average. Measured: 400 clients "
                          "hammering the database through one pool of each size:", 830, 15, step=21)
    rows = s["closedLoop"]
    top = max(r["throughputPerSec"] for r in rows)
    y += 8
    for r in rows:
        kind = "green" if r["size"] == s["bestSize"] else ("amber" if r["size"] == s["formula"] else (
            "red" if r["size"] >= 64 else "blue"))
        c.text(90, y + 2, str(r["size"]), 14, anchor="r")
        w = 430 * r["throughputPerSec"] / top
        _bar(c, 100, y, w, 20, kind)
        c.text(100 + w + 8, y + 2, f"{_n(r['throughputPerSec'])} q/s", 14, color=QUIET)
        c.text(860, y + 2, f"p99 {_n(r['p99Ms'])} ms", 14, color=QUIET, anchor="r")
        y += 30
    _para(c, 40, y + 8, f"The peak is {s['bestSize']} connections; past it, more sessions only contend for the "
                        "same 8 cores and p99 explodes.", 830, 15, step=21)


def _waiting_panel(c: Canvas) -> None:
    s = _g("sizing_and_waiting")
    zone(c, 910, 130, 1780, 700, "2. Acquire timeout and queue order under overload", "amber")
    _para(c, 930, 168, "Pool of 17, 9,000 requests/s for 3 s (capacity about 6,000), clients give up after 1 s:",
          830, 15, step=21)
    y = 220
    _row(c, y, [(930, "acquire timeout", "l"), (1300, "good", "r"), (1410, "late", "r"), (1530, "timed out", "r"),
                (1640, "p99", "r"), (1760, "drained", "r")], 14, True)
    for r in s["acquireTimeout"]:
        y += 34
        kind = "red" if r["late"] else "green"
        chip(c, 930, y - 6, r["config"], kind, size=14, h=28, pad=8)
        _row(c, y, [(1300, f"{r['ok']:,}", "r"), (1410, f"{r['late']:,}", "r"),
                    (1530, f"{r['rejectedOrTimedOut']:,}", "r"), (1640, f"{_n(r['p99Ms'])} ms", "r"),
                    (1760, f"{r['drainedAtMs']:,} ms", "r")], 14)
    y += 44
    y = _para(c, 930, y, "Unbounded waiting looks kind but does work for clients that already left (late) and "
                         "keeps queueing after the burst; failing fast keeps p99 low and lets clients retry.",
              830, 15, step=21)
    y += 14
    c.text(930, y, "FIFO or LIFO waiters, acquire timeout 1 s, clients give up after 500 ms:", 15, bold=True)
    y += 30
    _row(c, y, [(930, "order", "l"), (1100, "rate/s", "r"), (1260, "good", "r"), (1390, "late", "r"),
                (1530, "p50", "r"), (1660, "p99", "r")], 14, True)
    for r in s["fairness"]:
        y += 30
        kind = "green" if r["config"] == "LIFO" else "blue"
        chip(c, 930, y - 5, r["config"], kind, size=14, h=26, pad=8)
        _row(c, y, [(1100, f"{r['rate']:,}", "r"), (1260, f"{r['ok']:,}", "r"), (1390, f"{r['late']:,}", "r"),
                    (1530, f"{r['p50Ms']:.2f} ms", "r"), (1660, f"{_n(r['p99Ms'])} ms", "r")], 14)
    _para(c, 930, y + 40, "In overload FIFO serves the oldest waiters, whose clients are about to give up; LIFO "
                          "serves the freshest and sacrifices a few old ones.", 830, 15, step=21)


def _lifetime_panel(c: Canvas) -> None:
    life = _g("lifecycle")
    zone(c, 20, 720, 890, 1320, "3. Max lifetime and keeping idle connections alive (lifecycle.json)", "purple")
    _para(c, 40, 758, "50 instances x 20 opened at deploy, lifetime 20 s, 2,000 requests/s: most sessions opened "
                      "in any 100 ms around each expiry, cycles 1 to 4:", 830, 15, step=21)
    y = 820
    kinds = {0.0: "red", 2.5: "amber", 10.0: "green"}
    for r in life["maxLifetime"]:
        c.text(40, y + 22, f"jitter {r['jitterPct']:g}%", 15, bold=True)
        x = 180
        for cy in r["cycles"]:
            h = 70 * cy["maxOpensPer100ms"] / 140
            _bar(c, x, y + 70 - h, 44, h, kinds[r["jitterPct"]])
            c.text(x + 22, y + 74, str(cy["maxOpensPer100ms"]), 13, color=QUIET, anchor="m")
            x += 60
        c.text(860, y + 22, f"smallest pool {r['smallestPool']} of 20", 14, color=QUIET, anchor="r")
        y += 108
    v = life["validation"]
    y += 4
    c.text(40, y, "Firewall drops idle > 350 s; 20 requests every 10 min for 1 h:", 15, bold=True)
    y += 28
    _row(c, y, [(40, "validation", "l"), (330, "errors", "r"), (470, "p99", "r"), (600, "pings", "r"),
                (760, "silent drops", "r")], 14, True)
    for r in v:
        y += 28
        kind = "red" if r["errors"] else "green"
        chip(c, 40, y - 5, r["validation"], kind, size=14, h=26, pad=8)
        p99 = _n(r["p99Ms"], 0 if r["p99Ms"] >= 10 else 1)
        _row(c, y, [(330, str(r["errors"]), "r"), (470, f"{p99} ms", "r"), (600, str(r["pings"]), "r"),
                    (760, str(r["silentDrops"]), "r")], 14)


def _leak_panel(c: Canvas) -> None:
    life = _g("lifecycle")
    fp = _g("fleet_and_pooler")
    zone(c, 910, 720, 1780, 1320, "4. Leaks, and what transaction pooling breaks", "red")
    b, f = life["leak"]["buggy"], life["leak"]["fixed"]
    y = _para(c, 930, 758, f"Pool of 10, 1% of requests take an export path that forgets close() on its error "
                           f"branch: {b['leaked']} leaked, pool exhausted at {b['exhaustedAtSec']} s, then "
                           f"{b['acquireTimeouts']:,} of {b['requests']:,} requests timed out. With close() in "
                           f"finally: {f['leaked']} leaked, {f['acquireTimeouts']} timeouts.", 830, 15, step=21)
    y += 8
    c.text(930, y, "The leak warning, 2 s after the borrow, names the borrower:", 15, bold=True)
    y += 28
    for line in ["WARN connection leak suspected  pool=app conn=db#7 requestId=req-37",
                 "origin=OrderExport.exportCsv(OrderExport.java:42)",
                 "       <- ReportController.export(ReportController.java:17)"]:
        c.text(930, y, line, 13, mono=True)
        y += 22
    y += 18
    c.text(930, y, "100 clients on 10 server sessions, 2,000 SHOW and EXECUTE each:", 15, bold=True)
    y += 28
    _row(c, y, [(930, "pooler mode", "l"), (1460, "wrong SET", "r"), (1600, "no stmt", "r"),
                (1760, "makespan", "r")], 14, True)
    for r in fp["transactionPooling"]:
        y += 30
        kind = "red" if r["wrongSettings"] and r["missingStatements"] else ("amber" if r["wrongSettings"] else "green")
        chip(c, 930, y - 5, r["mode"], kind, size=14, h=26, pad=8)
        _row(c, y, [(1460, f"{r['wrongSettings']:,}", "r"), (1600, f"{r['missingStatements']:,}", "r"),
                    (1760, f"{_n(r['makespanMs'])} ms", "r")], 14)
    _para(c, 930, y + 40, "Transaction mode hands each transaction any session: SET leaks between clients and "
                          "prepared statements vanish. Tracking fixes statements; session mode fixes both but "
                          "no longer multiplexes.", 830, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1420, "Connection pooling: sizing, waiting, lifetimes, leaks",
               "Every number is read from scalability/connection-pooling/tests/regression/golden/ (virtual clock, "
               "fixed seeds).")
    _sizing_panel(c)
    _waiting_panel(c)
    _lifetime_panel(c)
    _leak_panel(c)
    legend(c, [("green", "best / fixed"), ("amber", "formula / partial"), ("blue", "measured / FIFO"),
               ("red", "collapse / bug"), ("purple", "lifetimes")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_panel(c: Canvas) -> None:
    lt = _g("load_test")
    w = lt["workload"]
    zone(c, 20, 130, 1780, 520, "1. Load test: 10 instances, one database, a burst and a failover (load_test.json)",
         "blue")
    _para(c, 40, 168, f"{_n(w['ratePerSec'])} queries/s for {w['durationMs'] // 1000} s, burst to "
                      f"{_n(w['burstPerSec'])}/s from {w['burstFromMs'] // 1000} s to {w['burstToMs'] // 1000} s, "
                      f"failover at {w['failoverAtMs'] // 1000} s (down {w['failoverDownMs']} ms), max_connections "
                      f"{w['maxConnections']}, clients give up after {w['deadlineMs']} ms. Same arrivals for every row.",
          1700, 15, step=21)
    y = 214
    _row(c, y, [(40, "configuration", "l"), (1010, "error %", "r"), (1150, "p50", "r"), (1290, "p99", "r"),
                (1430, "timeouts", "r"), (1560, "created", "r"), (1740, "db sessions", "r")], 14, True)
    top = max(r["goodputPerSec"] for r in lt["rows"])
    for r in lt["rows"]:
        y += 54
        err = r["errorRatePct"]
        kind = "green" if err == 0 else ("blue" if err < 5 else ("amber" if err < 20 else "red"))
        c.text(40, y + 4, r["config"], 15)
        w2 = 300 * r["goodputPerSec"] / top
        _bar(c, 400, y, w2, 26, kind, f"{_n(r['goodputPerSec'])}/s", 14)
        _row(c, y + 4, [(1010, f"{err:.2f}%", "r"), (1150, f"{_n(r['p50Ms'], 1)} ms", "r"),
                        (1290, f"{_n(r['p99Ms'])} ms", "r"), (1430, f"{r['acquireTimeouts']:,}", "r"),
                        (1560, f"{r['created']:,}", "r"), (1740, str(r["peakDbSessions"]), "r")], 14)


def _fleet_panel(c: Canvas) -> None:
    fp = _g("fleet_and_pooler")
    zone(c, 20, 540, 890, 1010, "2. 50 instances x 20 against max_connections 500", "amber")
    _para(c, 40, 578, "4,000 requests/s with a burst to 8,000/s, clients give up after 1 s. Sessions on the "
                      "database and what got through:", 830, 15, step=21)
    y = 640
    for r in fp["fleet"]:
        kind = "red" if r["errors"] > 20_000 else ("amber" if r["errors"] else "green")
        c.text(40, y, r["setup"], 16, bold=True)
        y += 28
        _bar(c, 60, y, 0.7 * r["dbSessions"], 22, "gray", f"{r['dbSessions']} sessions, {r['dbMemoryMb']:,} MB", 14)
        y += 28
        _bar(c, 60, y, 0.08 * r["goodputPerSec"], 22, kind,
             f"goodput {_n(r['goodputPerSec'])}/s, {r['errors']:,} errors", 14)
        y += 44
    _para(c, 40, y, "With 500 sessions the database runs 500 statements at once on 8 cores; the pooler keeps "
                    "20 busy and queues the rest in memory.", 830, 15, step=21)


def _failover_panel(c: Canvas) -> None:
    f = _g("failover")
    zone(c, 910, 540, 1780, 1010, "3. Failover: stale connections and the reconnect storm (failover.json)", "red")
    y = 578
    c.text(930, y, "One instance, pool 17, 3,000 requests/s; failover at 3 s:", 15, bold=True)
    y += 28
    _row(c, y, [(930, "handling", "l"), (1440, "down", "r"), (1540, "broken", "r"), (1650, "retried", "r"),
                (1760, "flushes", "r")], 14, True)
    for r in f["staleConnections"]:
        y += 28
        naive = r["config"].startswith("naive")
        chip(c, 930, y - 5, "naive" if naive else "flush + retry once", "red" if naive else "green", size=14, h=26,
             pad=8)
        _row(c, y, [(1440, f"{r['downtimeMs']} ms", "r"), (1540, str(r["broken"]), "r"),
                    (1650, str(r["retried"]), "r"), (1760, str(r["flushes"]), "r")], 14)
    y += 46
    c.text(930, y, "50 x 20 sessions; the new primary is down 1 s, then starts 4 at a time:", 15, bold=True)
    y += 30
    for r in f["reconnectStorm"]:
        naive = r["config"].startswith("fixed")
        kind = "red" if naive else "green"
        c.text(930, y, r["config"], 15)
        y += 26
        full = "never" if r["allPoolsFullAtSec"] is None else f"{r['allPoolsFullAtSec']} s"
        _bar(c, 950, y, min(400, 400 * r["connectAttempts"] / 341_683), 20, kind,
             f"{r['connectAttempts']:,} connects, pools full: {full}", 13)
        y += 26
        _bar(c, 950, y, 0.25 * r["goodputPerSec"], 20, kind, f"goodput {_n(r['goodputPerSec'])}/s", 13)
        y += 38


def _shard_panel(c: Canvas) -> None:
    s = _g("shards_and_replicas")
    zone(c, 20, 1030, 1780, 1320, "4. Pools per shard and replica (shards_and_replicas.json)", "teal")
    y = 1068
    c.text(40, y, "Read 5 ms and 200 ms after your own write (replica lag 30 ms):", 15, bold=True)
    y += 28
    _row(c, y, [(40, "read mode", "l"), (420, "stale", "r"), (560, "on replica", "r"), (740, "to primary", "r")],
         14, True)
    for r in s["readYourWrites"]:
        y += 30
        kind = "red" if r["staleReads"] else ("green" if r["replicaSharePct"] else "gray")
        chip(c, 40, y - 5, r["mode"], kind, size=14, h=26, pad=8)
        _row(c, y, [(420, f"{r['staleReads']:,}", "r"), (560, f"{_n(r['replicaSharePct'])}%", "r"),
                    (740, f"{r['primaryFallbacks']:,}", "r")], 14)
    _para(c, 40, y + 40, "Read-your-writes keeps the user's last write LSN and sends the read to the replica "
                         "only once the replica has applied it.", 820, 15, step=21)
    sk = s["skew"]
    y = 1068
    c.text(910, y, "Zipf users on 4 shards; a 32-connection budget re-divided by Little's law:", 15, bold=True)
    y += 28
    _row(c, y, [(910, "shard", "l"), (1080, "share", "r"), (1240, "pool", "r"), (1440, "wait p99", "r"),
                (1580, "new pool", "r"), (1760, "wait p99 after", "r")], 14, True)
    for r in sk["shards"]:
        y += 28
        hot = r["shard"] == sk["hottestShard"]
        c.text(910, y, f"s{r['shard']}" + (" (hot)" if hot else ""), 14, bold=hot)
        _row(c, y, [(1080, f"{_n(r['sharePct'], 1)}%", "r"), (1240, str(r["poolBefore"]), "r"),
                    (1440, f"{r['waitP99BeforeMs']:.2f} ms", "r"), (1580, str(r["poolAfter"]), "r"),
                    (1760, f"{r['waitP99AfterMs']:.2f} ms", "r")], 14)
    rb = sk["rebalance"]
    _para(c, 910, y + 36, f"Moving {rb['slotsMoved']} hash slots ({rb['keysMoved']} keys) off the hot shard: "
                          f"slots {rb['slotsBefore']} -> {rb['slotsAfter']}; {rb['readsFound']} of "
                          f"{rb['readsAfterMove']} users still found their rows.", 850, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1420, "Connection pooling at scale: fleets, failovers, shards and replicas",
               "Virtual clock, fixed seeds. Numbers from scalability/connection-pooling/tests/regression/golden/.")
    _load_panel(c)
    _fleet_panel(c)
    _failover_panel(c)
    _shard_panel(c)
    legend(c, [("green", "healthy / fixed"), ("blue", "small errors"), ("amber", "some errors / pooler"),
               ("red", "collapse / bug"), ("gray", "sessions"), ("teal", "shards")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
