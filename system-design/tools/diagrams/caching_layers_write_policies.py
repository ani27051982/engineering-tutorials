"""Diagrams of system-design/caching-layers/write-policies (Java 21).

architecture: client, HTTP API and one deployment per policy: a partitioned cache tier on a
              consistent-hash ring (entries with TTLs, tombstones, leases, a dirty buffer with
              its write-ahead log and replica copies), the slow database, the background
              workers and the version source; then each policy's read path, write path and
              when the database has a write.
algorithms:   (1) the cache-aside race and its fixes, two writers, the thundering herd;
              (2) write-back: coalescing and batching, flush on eviction, ordering per key,
              back-pressure; (3) durability on a node crash; (4) write-through partial
              failures and write-around.
scaling:      (1) the virtual-clock load test (two workloads, eight policies);
              (2) consistent hashing: balance, keys moved, hot keys;
              (3) what each policy does when a cache node is lost or rejoins.

Every number drawn is read from caching-layers/write-policies/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from decimal import ROUND_HALF_UP, Decimal

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "caching-layers/write-policies"

NODE_KIND = {"cache-1": "blue", "cache-2": "amber", "cache-3": "green", "cache-4": "purple"}


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800, gap=0):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold); ``gap`` pixels after each
    item. Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
        y += gap
    return y


def _ms(v: float) -> str:
    return f"{v:g} ms"


def _round(v: float, digits: int, scale: int = 1) -> str:
    """Halves go up, as in the table `make load-test` prints (Python's format rounds 83.25 to 83.2)."""
    return f"{(Decimal(str(v)) * scale).quantize(Decimal(1).scaleb(-digits), ROUND_HALF_UP):,}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    side = golden(PATTERN, "policies_side_by_side.json")
    lt = golden(PATTERN, "load_test.json")
    c = Canvas(1316, "Cache write policies: one cache tier, eight ways to read and write through it",
               "caching-layers/write-policies/ (Java 21). Each policy is its own deployment: a consistent-hash "
               "cache cluster in front of a slow database.")
    setup = lt["setup"]
    cl = box(c, 30, 140, 250, 260, "Client", ["GET /items/{id}", "PUT /items/{id}", "?policy=..."], "gray",
             title_size=20, line_size=16)
    api = box(c, 340, 140, 660, 260, "HTTP API and service", ["X-Request-Id, JSON logs,", "503 + Retry-After; runs the",
                                                              "operations of every policy"],
              "blue", title_size=20, line_size=16)
    chk = box(c, 830, 140, 1200, 260, "Consistency checker", ["counts stale reads: older than",
                                                              "an acknowledged write (lost writes:",
                                                              "only in the simulation and tests)"], "purple",
              title_size=20, line_size=16)
    met = box(c, 1340, 140, 1770, 260, "GET /metrics", ["served by the HTTP API: latency per policy,",
                                                        "stale reads, dirty entries, database calls,",
                                                        "pending invalidations"], "purple", title_size=20,
              line_size=16)
    pol = box(c, 30, 350, 310, 560, "Policy", ["one per deployment:", "read path + write path.", "An Operation makes one",
                                               "round trip per step."], "blue", title_size=20, line_size=17)
    ver = box(c, 110, 630, 310, 765, "Version source", ["strictly increasing,", "taken when a write", "starts (like an "
                                                                                                      "HLC)"],
              "teal", title_size=19, line_size=16)
    c.arrow([(cl.x1, 200), (api.x0, 200)])
    c.arrow([(api.x1, 200), (chk.x0, 200)], "every result", label_size=16)
    c.arrow([(chk.x1, 200), (met.x0, 200)], "counters", label_size=16)
    c.arrow([(420, api.y1), (420, 288), (170, 288), (170, pol.y0)])
    c.arrow([(210, pol.y1), (210, ver.y0)])
    c.text(222, 585, "next()", 16, color=QUIET)

    zone(c, 420, 350, 1180, 765, "Cache tier: 3 nodes on a hash ring, 100 virtual nodes each", "blue")
    for i, nid in enumerate(["cache-1", "cache-2", "cache-3"]):
        x0 = 436 + i * 248
        box(c, x0, 395, x0 + 232, 590, nid, ["entries: value + version,", "LRU, TTL", "tombstones + leases",
                                             "write-back dirty buffer", "write-ahead log",
                                             "replicas of a peer"], "blue", title_size=19, line_size=16)
    _lines(c, 440, 605, [
        ("owner(key) = first virtual node clockwise of hash(key); the next distinct node holds the replica.",
         INK, False),
        ("A node lost: its keys move to the next nodes; the rest stay put (about 1/N of the keys move).",
         QUIET, False),
        (f"Round trip {_ms(setup['cacheRttMs'])}; log append {_ms(setup['walAppendMs'])} (the log models a disk in "
         "memory).", QUIET, False),
    ], size=17, step=24, width=720, gap=4)
    fl = box(c, 1280, 395, 1500, 550, "Flusher", ["write-back: a batch", "every interval or when", "it is full; evicted",
                                                  "records first"], "amber", title_size=19, line_size=16)
    rep = box(c, 1280, 595, 1500, 765, "Repairers", ["invalidation retries", "(jittered back-off);", "refresh-ahead",
                                                     "reloads of hot keys"], "amber", title_size=19, line_size=16)
    db = box(c, 1600, 350, 1770, 765, "Database", ["in memory, slow:", f"read {_ms(setup['dbReadMs'])},",
                                                   f"write {_ms(setup['dbWriteMs'])}", "(+-25%);",
                                                   f"{setup['dbTailProbability']:.0%} of calls",
                                                   f"{setup['dbTailMultiplier']:g}x slower;", "failures",
                                                   "injectable;", "last writer wins", "by version"], "green",
             title_size=20, line_size=17)
    c.arrow([(pol.x1, 470), (420, 470)])
    c.text_c(365, 452, "get, set,", 16, color=QUIET)
    c.text_c(365, 488, "delete", 16, color=QUIET)
    c.arrow([(pol.x1, 390), (365, 390), (365, 318), (1685, 318), (1685, db.y0)], "read on a miss, write",
            at=(800, 318), label_size=17)
    c.arrow([(1180, 472), (fl.x0, 472)], dash=True)
    c.text_c(1230, 454, "dirty", 16, color=QUIET)
    c.arrow([(fl.x1, 472), (db.x0, 472)], dash=True)
    c.text_c(1550, 454, "batch", 16, color=QUIET)
    c.arrow([(rep.x0, 680), (1180, 680)], dash=True)
    c.text_c(1230, 662, "repair", 16, color=QUIET)
    c.arrow([(rep.x1, 680), (db.x0, 680)], dash=True)
    c.text_c(1550, 662, "reload", 16, color=QUIET)

    zone(c, 30, 820, 1770, 1200, "What each policy does (policies_side_by_side.json: one write, then reads)",
         "gray")
    c.arrow([(70, pol.y1), (70, 820)], color=PAL["blue"][0], dash=True)
    c.text(82, 785, "details of each policy", 16, color=PAL["blue"][0])
    rows = [
        ("cache-aside", "app reads cache, on a miss DB, then fills", "DB, then delete the key"),
        ("cache-aside-leases", "a miss takes a lease; others wait", "DB, then delete (cancels leases)"),
        ("read-through", "the cache loads a miss (single-flight)", "write-around: DB, then tombstone"),
        ("write-through", "read-through", "DB, then update the cache"),
        ("refresh-ahead", "read-through + reload hot keys early", "write-through"),
        ("write-back", "cache (dirty buffer wins)", "cache only; flushed later"),
        ("write-back-wal", "same", "cache + local log append"),
        ("write-back-replicated", "same", "cache + copy on the next node"),
    ]
    cols = [(50, "policy"), (330, "read path"), (800, "write path"), (1250, "write ms"), (1390, "DB has it at ack"),
            (1600, "after 1 s")]
    for x, h in cols:
        c.text(x, 862, h, 16, bold=True, color=PAL["blue"][0])
    for i, (pid, rd, wr) in enumerate(rows):
        y = 893 + i * 33
        s = side[pid]
        write = next(o for o in s["ops"] if o["op"].startswith("write"))
        kind = "amber" if pid.startswith("write-back") else "green"
        c.text(50, y, pid, 16, bold=True)
        c.text(330, y, rd, 16, color=INK)
        c.text(800, y, wr, 16, color=INK)
        c.text(1250, y, f"{write['ms']:g}", 16, bold=True, color=PAL[kind][0])
        at_ack = s["databaseHasTheWriteWhenAcked"]
        c.text(1390, y, "yes" if at_ack else "no", 16, bold=True, color=PAL["green" if at_ack else "amber"][0])
        c.text(1600, y, "yes" if s["databaseHasTheWriteAfter1s"] else "no", 16, color=INK)
    c.text(50, 1162, "cache-aside-versioned (versioned fills + tombstones) behaves like cache-aside here; "
                     "the bug variants (set-after-write, cache-first, TTL-only) are in the tests.", 16, color=QUIET)
    legend(c, [("blue", "request path, cache"), ("green", "database"), ("amber", "background work"),
               ("teal", "versions"), ("purple", "checks, metrics"), ("gray", "outside, results"), ("arrow", "call"),
               ("dash", "background"), ("dash-blue", "details")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _race(c, r):
    zone(c, 20, 140, 890, 680, "1. Cache-aside race and its fixes (cache_aside_race.json)", "red")
    tl = r["slowReaderVsWriter"]["cache-aside"]["timeline"]
    y = 182
    for i, s in enumerate(tl[:4]):
        kind = "red" if "accepted" in s else "gray" if s.startswith("reader") else "blue"
        chip(c, 40, y, f"{i + 1}. {s}", kind, size=14, h=28, pad=8)
        y += 36
    y += 6
    c.text(40, y, "Same race, next read returns:", 15, bold=True)
    y += 28
    for pid in ("cache-aside", "cache-aside-versioned", "cache-aside-leases", "read-through"):
        x = r["slowReaderVsWriter"][pid]
        bad = x["staleUntilTtl"]
        c.text(60, y, pid, 15, bold=True)
        c.text(290, y, f"v{x['nextReadVersion']}", 15, bold=True, color=PAL["red" if bad else "green"][0])
        why = "stale until the TTL" if bad else f"fill refused; cache holds {x['cachedAfterRace']}"
        c.text(340, y, why, 15, color=PAL["red" if bad else "green"][0])
        y += 26
    tw = r["twoWriters"]
    y += 12
    y = _lines(c, 40, y, [
        (f"Two writers, the first pauses before its cache call. Set-after-write: database "
         f"{tw['cache-aside-set']['database']}, cache {tw['cache-aside-set']['cacheAfterBothWrites']} (stale). "
         f"Delete-after-write: cache {tw['cache-aside']['cacheAfterBothWrites']}.", INK, False),
    ], size=15, step=22, width=830)
    herd = r["twentyReadersOfAColdKey"]
    y += 8
    c.text(40, y, "20 readers of one cold key: database reads", 15, bold=True)
    y += 30
    for pid, kind in (("cache-aside", "red"), ("cache-aside-leases", "green"), ("read-through", "green")):
        n = herd[pid]["databaseReads"]
        c.text(60, y + 3, pid, 15)
        w = 26 * n
        c.rect(290, y, 290 + w, y + 24, 5, PAL[kind][1], PAL[kind][0], 1.6)
        extra = "" if n > 1 else f" ({herd[pid]['servedByWaitingForTheFirst']} waited, slowest " \
                                 f"{herd[pid]['slowestReaderMs']:g} ms)"
        c.text(300 + w, y + 3, f"{n}{extra}", 15, bold=True, color=PAL[kind][0])
        y += 32


def _write_back(c, wb):
    zone(c, 910, 140, 1780, 680, "2. Write-back: coalesce, batch, evict, order, push back (write_back.json)",
         "amber")
    co = wb["coalescingAndBatching"]
    t, b = co["write-through"], co["write-back"]
    c.text(930, 182, f"{b['writes']:,} writes to 50 hot keys in 1 s:", 15, bold=True)
    y = 212
    peak = t["dbRowsWritten"]
    for label, v, kind in (("write-through: DB calls", t["dbWriteCalls"], "green"),
                           ("write-back: DB calls", b["dbWriteCalls"], "amber"),
                           ("write-through: rows", t["dbRowsWritten"], "green"),
                           ("write-back: rows", b["dbRowsWritten"], "amber")):
        c.text(950, y + 3, label, 15)
        w = max(4, 400 * v / peak)
        c.rect(1180, y, 1180 + w, y + 24, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(1188 + w, y + 3, f"{v:,}", 15, bold=True, color=PAL[kind][0])
        y += 32
    c.text(950, y + 2, f"{b['rowsSavedPercent']:g}% of row writes saved; write p50 {t['writeP50Ms']:g} ms vs "
                       f"{b['writeP50Ms']:g} ms.", 15, bold=True, color=PAL["amber"][0])
    ev = wb["eviction"]
    od = wb["orderingPerKey"]
    bp = wb["backPressure"]
    _lines(c, 930, y + 40, [
        (f"Eviction (10 slots, 15 dirty writes): flush first, {ev['flushOnEviction']['lostWrites']} lost; drop the "
         f"evicted record, {ev['dropOnEviction']['lostWrites']} lost (each miss fill evicts another).", INK, False),
        (f"Two flushes of one key in flight, the older lands last: unordered with an unconditional database ends "
         f"at {od['unordered, unconditional DB']['databaseEndsAt']} "
         f"({od['unordered, unconditional DB']['versionRegressions']} regression). One flush per key in flight: "
         f"{od['one flush per key in flight']['databaseEndsAt']}. Conditional database: "
         f"{od['unordered, conditional DB']['databaseEndsAt']}.", INK, False),
        (f"Buffer full (100), 150 writes: REJECT accepts {bp['REJECT']['accepted']} and answers "
         f"{bp['REJECT']['refusedWith503']} with 503; FLUSH_INLINE accepts {bp['FLUSH_INLINE']['accepted']}, the "
         f"writer that hit the limit waits {bp['FLUSH_INLINE']['slowestWriteMs']:g} ms for a flush.", INK, False),
    ], size=15, step=22, width=830, gap=12)


def _crash(c, wb):
    zone(c, 20, 700, 890, 1100, "3. A node with dirty records crashes (write_back.json)", "purple")
    nc = wb["nodeCrash"]
    n = nc["write-back"]["dirtyOnTheCrashedNode"]
    c.text(40, 742, f"3 nodes, 300 writes; cache-1 holds {n} dirty records when it dies.", 15, bold=True)
    cols = [(40, "durability"), (260, "stale before"), (400, "rows saved at"), (620, "stale after"),
            (760, "lost")]
    for x, h in cols:
        c.text(x, 776, h, 14, bold=True, color=PAL["purple"][0])
    c.text(260, 796, "detection", 14, bold=True, color=PAL["purple"][0])
    c.text(620, 796, "detection", 14, bold=True, color=PAL["purple"][0])
    rows = (("none", nc["write-back"], "-"),
            ("write-ahead log", nc["write-back-wal"],
             f"restart: {nc['write-back-wal']['walRecordsReplayedAtRestart']} replayed"),
            ("replica on next node", nc["write-back-replicated"],
             f"detection: {nc['write-back-replicated']['replicaRowsWrittenAtDetection']} written"))
    y = 830
    for label, x, saved in rows:
        c.text(40, y, label, 15, bold=True)
        c.text(260, y, str(x["staleReadsBeforeDetection"]), 15, color=PAL["amber"][0])
        c.text(400, y, saved, 15)
        c.text(620, y, str(x["staleReadsAfterDetection"]), 15,
               color=PAL["amber" if x["staleReadsAfterDetection"] else "green"][0])
        c.text(760, y, str(x["lostWrites"]), 15, bold=True, color=PAL["red" if x["lostWrites"] else "green"][0])
        y += 32
    _lines(c, 40, y + 14, [
        ("Until the failure detector removes the node, its keys are read from the database, which does not have "
         "the dirty records yet: every policy pays that window.", QUIET, False),
        ("The log saves the data but keeps it out of reach until the node restarts; the replica writes it to "
         "the database as soon as the failure is detected.", QUIET, False),
    ], size=15, step=22, width=830, gap=10)


def _through(c, wt):
    zone(c, 910, 700, 1780, 1100, "4. Write-through partial failures, write-around (write_through_failures.json)",
         "green")
    cf = wt["databaseOkCacheFails"]
    df = wt["cacheOkDatabaseFails"]
    wa = wt["writeAround"]

    def reads(rs):
        return ", ".join(f"{r['value']}" for r in rs)

    _lines(c, 930, 742, [
        ("Database written, cache update fails (TTL 30 s). Reads right after, 1 s later, after the TTL:", INK,
         True),
        (f"ignore the error: {reads(cf['ignoreTheCacheError']['reads'])} "
         f"({cf['ignoreTheCacheError']['staleReads']} stale reads)", PAL["red"][0], False),
        (f"queue the invalidation and retry: {reads(cf['withInvalidationRetry']['reads'])} "
         f"({cf['withInvalidationRetry']['invalidationsRepaired']} repaired)", PAL["green"][0], False),
        ("Cache written, database write fails (the client gets an error). Reads right after, after the TTL:",
         INK, True),
        (f"cache first: {reads(df['write-through-cache-first']['reads'])}: the cache serves a value the "
         "database never stored", PAL["red"][0], False),
        (f"database first: {reads(df['write-through']['reads'])}: nothing to undo", PAL["green"][0], False),
        ("Write-around (TTL 5 s). Reads right after the write, after the TTL:", INK, True),
        (f"rely on the TTL: {reads(wa['write-around-ttl-only']['reads'])}", PAL["red"][0], False),
        (f"invalidate on write (read-through): {reads(wa['read-through']['reads'])}", PAL["green"][0], False),
    ], size=15, step=26, width=830)


def algorithms() -> Canvas:
    c = Canvas(1190, "Cache write policies: races, write-back mechanics, crashes, partial failures",
               "Every line is a worked example from caching-layers/write-policies/tests/regression/golden/ "
               "(make golden); v0, v1, v2 are versions.")
    _race(c, golden(PATTERN, "cache_aside_race.json"))
    wb = golden(PATTERN, "write_back.json")
    _write_back(c, wb)
    _crash(c, wb)
    _through(c, golden(PATTERN, "write_through_failures.json"))
    legend(c, [("green", "correct outcome, fix"), ("red", "anomaly"), ("amber", "write-back, waiting"),
               ("blue", "writer"), ("purple", "durability"), ("gray", "reader step")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_table(c, lt):
    s = lt["setup"]
    zone(c, 20, 140, 1780, 886, f"1. Virtual clock: 5,000 requests/s for 10 s, {s['cacheNodes']} cache nodes x "
                                f"{s['entriesPerNode']:,} entries, TTL {s['ttlMs'] // 1000} s, one node crash "
                                "(load_test.json)", "blue")
    cols = [(40, "policy"), (290, "read p99 ms"), (620, "write p50 / p99"), (820, "hit %"),
            (920, "DB write calls/s"), (1250, "rows/s"), (1360, "stale reads"), (1560, "lost writes")]
    rows = lt["results"]
    peak_rd = max(r["readP99Ms"] for r in rows)
    peak_wr = max(r["dbWritesPerSec"] for r in rows)
    y = 192
    for wl in [w["name"] for w in lt["workloads"]]:
        w = next(x for x in lt["workloads"] if x["name"] == wl)
        c.text(40, y, f"workload {wl}: {w['readFraction']:.0%} reads, Zipf {w['zipfS']:g} over "
                      f"{w['keys']:,} items", 16, bold=True, color=PAL["blue"][0])
        y += 30
        for x, h in cols:
            c.text(x, y, h, 14, bold=True, color=QUIET)
        y += 26
        for r in [x for x in rows if x["workload"] == wl]:
            back = r["policy"].startswith("write-back")
            kind = "amber" if back else "green"
            c.text(40, y + 3, r["policy"], 15, bold=True)
            bw = max(3, 230 * r["readP99Ms"] / peak_rd)
            c.rect(290, y, 290 + bw, y + 22, 4, PAL["blue"][1], PAL["blue"][0], 1.4)
            c.text(298 + bw, y + 3, f"{r['readP99Ms']:g}", 14, bold=True, color=PAL["blue"][0])
            c.text(620, y + 3, f"{r['writeP50Ms']:g} / {r['writeP99Ms']:g}", 15, color=PAL[kind][0], bold=back)
            c.text(820, y + 3, _round(r["hitRatio"], 1, 100), 15)
            ww = max(3, 220 * r["dbWritesPerSec"] / peak_wr)
            c.rect(920, y, 920 + ww, y + 22, 4, PAL[kind][1], PAL[kind][0], 1.4)
            c.text(928 + ww, y + 3, _round(r["dbWritesPerSec"], 0), 14, bold=True, color=PAL[kind][0])
            c.text(1250, y + 3, _round(r["dbRowsPerSec"], 0), 15)
            st = r["staleReads"]
            c.text(1360, y + 3, f"{st:,}", 15, bold=st > 0, color=PAL["red" if st > 0 else "green"][0])
            lo = r["lostWrites"]
            c.text(1560, y + 3, f"{lo:,}", 15, bold=True, color=PAL["red" if lo else "green"][0])
            y += 32
        y += 12
    _lines(c, 40, y - 6, [
        f"Crash: {s['crash']}. Stale: a read older than an acknowledged write. Lost: acknowledged, never in the "
        "database. Plain cache-aside's stale reads come from the read/write race; every other policy's come from "
        "the node-loss window (without the crash they are 0).",
    ], size=14, step=20, width=1720)


def _ring(c, p):
    zone(c, 20, 906, 890, 1236, "2. Consistent hashing (partitioning.json)", "teal")
    bal = p["balance10000Keys4Nodes"]
    c.text(40, 948, "10,000 keys on 4 nodes, keys per node:", 15, bold=True)
    y = 980
    for label in ("1 vnodes", "10 vnodes", "100 vnodes"):
        b = bal[label]
        c.text(40, y + 4, label.replace("1 vnodes", "1 vnode"), 15)
        x = 180
        total = sum(b["keysPerNode"].values())
        for nid, n in b["keysPerNode"].items():
            w = 520 * n / total
            c.rect(x, y, x + w, y + 26, 3, PAL[NODE_KIND[nid]][1], PAL[NODE_KIND[nid]][0], 1.4)
            x += w
        c.text(714, y + 4, f"max {b['largestOverAverage']:g}x avg", 15, bold=True,
               color=PAL["green" if b["largestOverAverage"] < 1.1 else "red"][0])
        y += 38
    lose = p["loseCache2"]
    hot = p["hotKeysZipf11"]
    _lines(c, 40, y + 8, [
        (f"Lose cache-2: the ring moves {lose['keysMovedByTheRing']:,} keys (exactly its own); hash mod N "
         f"moves {lose['keysMovedByHashModN']:,}.", INK, False),
        (f"Hot keys (Zipf 1.1, {hot['requests']:,} requests): item-1 alone takes {hot['item1Requests']:,}; its "
         f"node {hot['item1Owner']} serves {hot['busiestNodeShare']:.1%} although it owns about 25% of keys. "
         "Virtual nodes cannot split one key.", INK, False),
    ], size=15, step=22, width=830)


def _node_loss(c, p):
    zone(c, 910, 906, 1780, 1236, "3. One node of three lost, per policy (partitioning.json)", "purple")
    nl = p["nodeLossPerPolicy"]
    first = next(iter(nl.values()))
    c.text(930, 948, f"{first['keysOnTheNode']} keys on cache-1; 600 reads around the loss cost "
                     f"{first['databaseReadsFor600Reads']} database reads.", 15, bold=True)
    cols = [(930, "policy"), (1200, "stale before"), (1360, "stale after"), (1520, "lost")]
    for x, h in cols:
        c.text(x, 980, h, 14, bold=True, color=PAL["purple"][0])
    y = 1008
    for pid, x in nl.items():
        c.text(930, y, pid, 15, bold=True)
        for col, key in ((1200, "staleReadsBeforeDetection"), (1360, "staleReadsAfterDetection"),
                         (1520, "lostWrites")):
            v = x[key]
            c.text(col, y, str(v), 15, bold=v > 0, color=PAL["red" if v else "green"][0])
        y += 28
    rj = p["nodeRejoins"]
    _lines(c, 930, y + 8, [
        (f"A cut-off node that rejoins with its old entries serves {rj['rejoinWithOldEntries']['readAfterRejoin']}"
         f" from {rj['rejoinWithOldEntries']['source']} (it missed the invalidation); rejoining empty serves "
         f"{rj['rejoinEmpty']['readAfterRejoin']}.", INK, False),
    ], size=15, step=22, width=830)


def scaling() -> Canvas:
    c = Canvas(1320, "Cache write policies at scale: latency, database load, staleness, node loss",
               "Numbers from the deterministic simulation and examples in "
               "caching-layers/write-policies/tests/regression/golden/ (make golden).")
    _load_table(c, golden(PATTERN, "load_test.json"))
    p = golden(PATTERN, "partitioning.json")
    _ring(c, p)
    _node_loss(c, p)
    legend(c, [("blue", "reads, cache-1"), ("green", "synchronous, correct, cache-3"),
               ("amber", "write-back, cache-2"), ("purple", "cache-4, node loss"), ("red", "anomaly"),
               ("teal", "ring")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
