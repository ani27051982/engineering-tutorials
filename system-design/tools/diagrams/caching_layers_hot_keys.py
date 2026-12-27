"""Diagrams of system-design/caching-layers/hot-keys (Python 3.12).

architecture: application servers with near cache, coalescing and the published hot list; the
              ring of 16 cache nodes with one overloaded by a celebrity key; copies key#0..N on
              other nodes, read replicas, sampled detectors, the origin, a sharded counter.
algorithms:   (1) detection: sketch and top-k accuracy, detection latency against sample rate
              and window; (2) partitioning: what vnodes, bounded load and copies do to one key;
              (3) adaptive re-splitting with and without hysteresis; (4) what each read
              mitigation costs in freshness.
scaling:      (1) the virtual-clock load test with a celebrity key (errors, busiest node,
              latency, staleness); (2) a hot write counter; (3) rate limiting one abusive key.

Every number drawn is read from caching-layers/hot-keys/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "caching-layers/hot-keys"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    w = sim["workload"]
    c = Canvas(1192, "Hot keys: one celebrity key against one cache node",
               "caching-layers/hot-keys/ (Python 3.12, standard library). Detect the hot key by sampling, then "
               "absorb it near the caller or spread it over copies.")
    small = {"title_size": 18, "line_size": 16}
    cl = box(c, 30, 150, 220, 350, "Clients", [f"{w['background_rate_per_s']:,.0f} reads/s Zipf", "+ celebrity",
                                               f"{w['celebrity_rate_per_s']:,.0f} reads/s", "likes: hot writes"],
             "gray", title_size=20, line_size=16)
    zone(c, 280, 130, 1530, 575, f"{w['app_nodes']} application servers (each one)", "blue")
    rl = box(c, 300, 224, 498, 372, "Rate limiter", ["per (client, key)", "token bucket;", "stops one abuser,",
                                                     "never per key"], "teal", **small)
    nc = box(c, 553, 224, 751, 372, "Near cache", ["hot keys only, LRU;", "no network hop;", "cost: stale up to",
                                                   "its TTL (500 ms)"], "teal", **small)
    ks = box(c, 806, 224, 1004, 372, "Key splitting", ["read one random", "copy key#i;", "N nodes share a key,",
                                                       "cost: writes x N"], "teal", **small)
    sf = box(c, 1059, 224, 1257, 372, "Coalescing", ["one fetch per key or", "copy in flight;", "cost: joiners may",
                                                     "be stale"], "teal", **small)
    wr = box(c, 1312, 224, 1510, 550, "Writes", ["PUT /items:", "1. write the origin", "2. set every copy,",
                                                 "only if newer", "(a shed update is", "retried, jittered)",
                                                 "POST /like:", "INCR on a random", "sub-counter"], "blue", **small)
    hl = box(c, 350, 440, 930, 550, "Hot list (published every 100 ms)",
             ["hot keys and their rate, from the detectors of all 16 nodes;", "turns on the near cache, sets the "
              "copies per key, adds replicas"], "amber", **small)
    rt = box(c, 990, 440, 1257, 550, "Router: hash ring", ["16 nodes x 64 vnodes:", "key or key#i to its node"],
             "blue", **small)
    met = box(c, 30, 420, 220, 575, "GET /metrics, /hot", ["node ops and sheds,", "hot keys, copies,",
                                                           "stale reads, p99"], "purple", title_size=16, line_size=16)
    org = box(c, 1586, 224, 1774, 372, "Origin database", ["source of truth,", "version per key"], "gray",
              title_size=17, line_size=16)
    c.arrow([(cl.x1, 300), (rl.x0, 300)])
    c.text_c(250, 282, "GET", 16, color=QUIET)
    c.arrow([(cl.x1, 192), (wr.cx, 192), (wr.cx, wr.y0)], "PUT /items, POST /like", at=(904, 192), label_size=17)
    c.arrow([(rl.x1, 300), (nc.x0, 300)])
    c.arrow([(nc.x1, 300), (ks.x0, 300)])
    c.text_c((nc.x1 + ks.x0) / 2, 282, "miss", 16, color=QUIET)
    c.arrow([(ks.x1, 300), (sf.x0, 300)])
    c.arrow([(sf.cx, sf.y1), (sf.cx, rt.y0)])
    c.arrow([(wr.x0, 495), (rt.x1, 495)])
    c.arrow([(wr.x1, 300), (org.x0, 300)])
    c.arrow([(280, 498), (met.x1, 498)])
    c.text_c(250, 480, "serves", 16, color=QUIET)
    amber = PAL["amber"][0]
    c.arrow([(nc.cx, hl.y0), (nc.cx, nc.y1)], color=amber, dash=True)
    c.text(nc.cx + 12, 396, "hot keys", 16, color=amber)
    c.arrow([(870, hl.y0), (870, ks.y1)], color=amber, dash=True)
    c.text(882, 396, "N copies", 16, color=amber)

    zone(c, 30, 635, 1770, 1074, "Cache tier", "green")
    det = box(c, 60, 690, 410, 1054, "Hot-key detector", ["one in each node, counts the",
                                                          "logical reads of its own keys:",
                                                          "10% sample, Count-Min sketch", "+ top-k, 1 s window;",
                                                          "hot above 20% of a node;", "celebrity found after "
                                                          f"{sim['reads'][0]['detected_after_ms']:.0f} ms"], "amber",
              title_size=19, line_size=17)
    c.arrow([(320, rl.y1), (320, det.y0)], color=amber, dash=True)
    c.text(308, 595, "report of every read", 16, color=amber, anchor="r")
    c.arrow([(385, det.y0), (385, hl.y1)], color=amber, dash=True)
    c.text(397, 595, "hot keys and rates", 16, color=amber)

    c.rect(460, 690, 1750, 864, 14, PAL["green"][1], PAL["green"][0], 1.6)
    hot_i = 7
    for i in range(16):
        x = 469 + i * 80
        b = box(c, x, 718, x + 72, 793, f"s{i:02d}", ["celeb" if i == hot_i else "keys"],
                "red" if i == hot_i else "green", title_size=16, line_size=16)
        if i == hot_i:
            hot = b
    c.text(469, 806, f"Without help the celebrity's owner gets {sim['reads'][0]['busiest_utilisation']:.1f}x its", 17,
           bold=True, color=PAL["red"][0])
    c.text(469, 832, "capacity: it sheds reads while 15 nodes have room.", 17, bold=True, color=PAL["red"][0])
    c.text(1090, 806, "16 nodes x 1,000 ops/s, each with a queue of 50 ms:", 17, color=QUIET)
    c.text(1090, 832, "an operation that would wait longer is shed (503).", 17, color=QUIET)
    c.arrow([(hot.cx, rt.y1), (hot.cx, hot.y0)])
    c.text(hot.cx - 12, 595, "celebrity, not split", 16, color=QUIET, anchor="r")
    c.arrow([(1200, rt.y1), (1200, 690)])
    c.text(1212, 595, "other keys, copies, sub-counters", 16, color=QUIET)
    c.arrow([(1680, 690), (1680, org.y1)])
    c.text(1692, 460, "miss:", 16, color=QUIET)
    c.text(1692, 482, "read it,", 16, color=QUIET)
    c.text(1692, 504, "then fill", 16, color=QUIET)

    cp = box(c, 460, 930, 880, 1054, "Copies: celebrity#0, #1, #2, #3 ...", ["on the next distinct nodes clockwise,",
                                                                            "reads pick one at random"], "teal",
             title_size=18, line_size=17)
    rp = box(c, 925, 930, 1207, 1054, "Read replicas", ["s07-r1..r7: more capacity;",
                                                        "reads pick s07 or one of",
                                                        "these; cost: replica lag"], "teal",
             title_size=18, line_size=17)
    ct = box(c, 1252, 930, 1750, 1054, "Sharded counter", ["celebrity#likes0..15: no hot write node;",
                                                           "cost: the count (their sum) lags"], "teal",
             title_size=18, line_size=17)
    teal = PAL["teal"][0]
    c.arrow([(cp.cx, 864), (cp.cx, cp.y0)], color=teal, dash=True)
    c.arrow([(ct.cx, 864), (ct.cx, ct.y0)], color=teal, dash=True)
    c.arrow([(hot.cx, hot.y1), (hot.cx, rp.y0)], dash=True)
    c.text(hot.cx + 12, 885, "writes, 20 ms lag", 16, color=QUIET)
    legend(c, [("blue", "routing, writes"), ("teal", "mitigation and its cost"), ("green", "cache node"),
               ("red", "overloaded node"), ("amber", "detection"), ("purple", "metrics"), ("gray", "outside"),
               ("arrow", "request"), ("dash-amber", "detection, hot list"), ("dash-teal", "held on the nodes"),
               ("dash", "replication")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _detection(c, d):
    zone(c, 20, 140, 890, 640, "1. Detection: estimate counts, keep candidates, slide a window", "amber")
    a = d["accuracy"]
    cm = a["count_min"]
    c.text(40, 180, f"{a['requests']:,} requests, {a['distinct_keys']:,} keys, 30% to one key", 15, color=QUIET)
    for x, h in ((40, "key"), (220, "exact"), (330, "count-min"), (470, "space-saving")):
        c.text(x, 210, h, 15, bold=True, color=PAL["amber"][0])
    for i, r in enumerate(a["top"][:4]):
        y = 240 + i * 28
        c.text(40, y, r["key"], 15)
        c.text(220, y, f"{r['exact']:,}", 15)
        c.text(330, y, f"{r['count_min']:,}", 15)
        c.text(470, y, f"{r['space_saving_256']:,} (+{r['space_saving_error']})", 15)
    _lines(c, 640, 210, [
        (f"Count-min {cm['depth']} x {cm['width']}: {cm['memory_bytes'] // 1024} KB, never under, mean "
         f"+{cm['mean_overcount']:.0f}.", QUIET, False),
        (f"Exact counters: {a['exact_memory_bytes'] / 1e6:.1f} MB.", QUIET, False),
    ], size=14, step=20, width=230)
    for x, h in ((40, "key rate"), (160, "sample"), (260, "window"), (380, "detected after"), (560, "false alarms")):
        c.text(x, 372, h, 15, bold=True, color=PAL["amber"][0])
    for i, r in enumerate(d["latency"]):
        y = 402 + i * 30
        c.text(40, y, f"{r['key_rate_per_s']:,}/s", 15)
        c.text(160, y, f"{r['sample_rate']:.0%}", 15)
        c.text(260, y, f"{r['window_ms']:,} ms", 15)
        det = r["detected_after_ms"]
        c.text(380, y, "never" if det is None else f"{det:,.0f} ms", 15, bold=True)
        fa = r["false_alarms"]
        c.text(560, y, str(fa), 15, bold=fa > 5, color=PAL["red"][0] if fa > 5 else INK)
    c.text(40, 614, f"Hot = above {d['threshold_per_s']:.0f}/s (20% of a node). Low sampling plus a short window = "
                    "false alarms.", 14, color=QUIET)


def _partitioning(c, p):
    zone(c, 910, 140, 1780, 640, "2. Partitioning one key: vnodes, bounded load, copies", "blue")
    c.text(930, 180, f"Celebrity {p['celebrity_rate_per_s']:,.0f}/s on 16 nodes of 1,000 ops/s (bar: busiest node, "
                     "line = full)", 15, color=QUIET)
    rows = [(f"vnodes {r['vnodes']}", r["busiest_utilisation"], f"keys {r['keys_max_over_mean']:.2f}")
            for r in p["rings"]]
    rows += [(r["placement"].replace(", placed by", " by").replace("one key, one shard (vnodes 64)", "one key, "
                                                                                                    "one node"),
              r["busiest_utilisation"],
              f"{r['shards_with_celebrity']} node" + ("s" if r["shards_with_celebrity"] > 1 else ""))
             for r in p["placements"]]
    full = 60
    for i, (label, u, note) in enumerate(rows):
        y = 214 + i * 40
        c.text(930, y + 3, label, 15, bold=True)
        kind = "red" if u > 1 else "amber" if u > 0.7 else "green"
        wbar = min(u, 5.5) * full
        c.rect(1240, y, 1240 + max(wbar, 3), y + 24, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(1240 + max(wbar, full + 4) + 8, y + 3, f"{u:.2f}", 15, bold=True, color=PAL[kind][0])
        c.text(1700, y + 3, note, 13, color=QUIET, anchor="r")
    c.line([(1240 + full, 206), (1240 + full, 214 + len(rows) * 40)], LIGHT, 2)
    s = p["add_shard"]
    c.text(930, 214 + len(rows) * 40 + 6, f"More vnodes balance keys, never one key. Adding a node moves "
                                           f"{s['share_moved']:.1%} of keys; the celebrity moves whole.", 14,
           color=QUIET)


def _resplit(c, p):
    zone(c, 20, 660, 890, 1100, "3. Adaptive re-splitting as the heat changes", "teal")
    c.text(40, 700, "Copies every 100 ms (rate: 0, then 4,800/s, 1,500/s with 15% noise, 150/s)", 15, color=QUIET)
    x0, y0, cw, ch = 120, 980, 3.6, 13
    for j, r in enumerate(p["resplit"]):
        kind = "green" if r["hysteresis"] else "red"
        pts = []
        for i, n in enumerate(r["copies_every_100ms"]):
            x = x0 + i * cw
            y = y0 - n * ch - (0 if j == 0 else 3)
            pts += [(x, y), (x + cw, y)]
        c.line(pts, PAL[kind][0], 3 if j == 0 else 2)
        c.text(560 + j * 0, 740 + j * 30, f"{'with' if r['hysteresis'] else 'without'} hysteresis: "
                                          f"{r['changes']} changes", 15, bold=True, color=PAL[kind][0])
    c.line([(x0, y0), (x0 + 200 * cw, y0)], LIGHT, 2)
    for n in (1, 8, 16):
        c.text(x0 - 10, y0 - n * ch - 9, str(n), 13, color=QUIET, anchor="r")
    for t in (0, 5, 10, 15, 20):
        c.text_c(x0 + t * 10 * cw, y0 + 16, f"{t} s", 13, color=QUIET)
    _lines(c, 40, 1020, [
        "Grow at once; shrink when half the copies are enough and the last change is 2 s old. A dropped copy "
        "stays on its node for up to 5 s, so the next write must delete it.",
    ], size=14, step=20, width=830)


def _freshness(c, k):
    zone(c, 910, 660, 1780, 1100, "4. What each read mitigation costs in freshness", "purple")
    n = k["near_cache"]
    c.text(930, 700, f"Near cache (TTL {n['near_ttl_ms']} ms), reads after a write:", 15, bold=True)
    x = 930
    for r in n["reads"]:
        b = chip(c, x, 730, f"+{r['ms_after_write']} v{r['version']}", "red" if r["stale_ms"] else "green",
                 size=13, h=28, pad=6)
        x = b.x1 + 6
    for j, r in enumerate(k["split_copies"]):
        y = 790 + j * 70
        label = "copies, session version" if r["session_min_version"] else "copies, random copy"
        c.text(930, y, f"{r['copies']} {label}: went back {r['went_back_in_time']} times", 15, bold=True,
               color=PAL["green" if not r["went_back_in_time"] else "red"][0])
        x = 930
        for v in r["versions_seen"]:
            c.rect(x, y + 28, x + 30, y + 52, 4, PAL["green" if v == 2 else "red"][1],
                   PAL["green" if v == 2 else "red"][0], 1.4)
            c.text_c(x + 15, y + 40, f"v{v}", 12)
            x += 34
    g, rl, co = k["version_guard"], k["replica_lag"], k["coalescing"]
    _lines(c, 930, 940, [
        (f"Late v2 after v3 on a copy: plain SET keeps v{g['plain_set']}, set-if-newer keeps v{g['set_if_newer']}.",
         QUIET, False),
        (f"{rl['replicas']} replicas, {rl['lag_ms']} ms lag: old value until +{rl['lag_ms']} ms after the write.",
         QUIET, False),
        (f"100 simultaneous misses: {co['off']['shard_operations']} node operations ({co['off']['shed']} shed) "
         f"without coalescing, {co['on']['shard_operations']} with it.", QUIET, False),
    ], size=15, step=24, width=830)


def algorithms() -> Canvas:
    c = Canvas(1190, "Hot keys: detect, partition, re-split, and the freshness bill",
               "Every number is a worked example from caching-layers/hot-keys/tests/regression/golden/ "
               "(make golden).")
    _detection(c, golden(PATTERN, "detection.json"))
    p = golden(PATTERN, "partitioning.json")
    _partitioning(c, p)
    _resplit(c, p)
    _freshness(c, golden(PATTERN, "consistency.json"))
    legend(c, [("green", "fresh or within capacity"), ("amber", "busy"), ("red", "stale, flapping or overloaded"),
               ("teal", "copies"), ("purple", "consistency"), ("blue", "partitioning")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load(c, sim):
    w = sim["workload"]
    rows = sim["reads"]
    zone(c, 20, 140, 1780, 640,
         f"1. Load test on a virtual clock: {w['background_rate_per_s']:,.0f} reads/s Zipf + a celebrity at "
         f"{w['celebrity_rate_per_s']:,.0f}/s from t = {w['celebrity_start_ms'] / 1000:g} s, 16 nodes x 1,000 ops/s",
         "teal")
    cols = [(40, "configuration"), (420, "errors"), (520, "detect"), (620, "copies"), (720, "stale")]
    for x, h in cols:
        c.text(x, 186, h, 15, bold=True, color=PAL["teal"][0])
    c.text(840, 186, "busiest node (line = full)", 15, bold=True, color=PAL["teal"][0])
    c.text(1300, 186, "read latency, log scale", 15, bold=True, color=PAL["teal"][0])
    lo, hi = math.log10(0.01), math.log10(100)

    def px(ms):
        return 1300 + (math.log10(min(max(ms, 0.01), 100)) - lo) / (hi - lo) * 440

    full = 76
    for i, r in enumerate(rows):
        y = 222 + i * 56
        c.text(40, y, r["name"], 15, bold=True)
        er = r["error_rate"]
        c.text(420, y, f"{er:.2%}", 15, bold=er > 0.01, color=PAL["red"][0] if er > 0.01 else INK)
        c.text(520, y, f"{r['detected_after_ms']:.0f} ms", 15)
        c.text(620, y, str(r["copies"]), 15)
        c.text(720, y, f"{r['stale_share']:.1%}", 15)
        u = r["busiest_utilisation"]
        kind = "red" if u > 1 else "amber" if u > 0.7 else "green"
        wbar = min(u, 5.5) * full
        c.rect(840, y, 840 + max(wbar, 3), y + 22, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(840 + max(wbar, full + 4) + 8, y + 2, f"{u:.2f}", 14, bold=True, color=PAL[kind][0])
        c.line([(1300, y + 11), (1740, y + 11)], LIGHT, 2)
        lat = r["latency_ms"]
        for ms, k in zip((lat["p50"], lat["p95"], lat["p99"]), ("green", "amber", "red")):
            c.circle(px(ms), y + 11, 7, PAL[k][0])
    c.line([(840 + full, 212), (840 + full, 222 + len(rows) * 56 - 20)], LIGHT, 2)
    for ms, label in ((0.01, "0.01"), (0.1, "0.1"), (1, "1 ms"), (10, "10"), (100, "100 ms")):
        c.text_c(px(ms), 222 + len(rows) * 56 - 10, label, 13, color=QUIET)
    none, both = rows[0], rows[4]
    _lines(c, 40, 222 + len(rows) * 56 + 20, [
        (f"No mitigation: {none['error_rate']:.0%} of reads shed, node load max/mean "
         f"{none['node_load_per_s']['max_over_mean']:.1f}. Near cache + splitting: {both['error_rate']:.2%} after "
         f"{both['detected_after_ms']:.0f} ms of detection, max/mean "
         f"{both['node_load_per_s']['max_over_mean']:.2f}; the near cache's price is stale reads up to its TTL. "
         "Markers: green p50, amber p95, red p99.", QUIET, False),
    ], size=15, step=22, width=1700)


def _counter(c, sim, k):
    rows = sim["counter"]
    zone(c, 20, 660, 1060, 1060, "2. A hot write key: 5,000 likes/s on one counter", "amber")
    for x, h in ((40, "configuration"), (420, "lost"), (530, "busiest node"), (800, "like p99"),
                 (930, "likes behind")):
        c.text(x, 704, h, 15, bold=True, color=PAL["amber"][0])
    for i, r in enumerate(rows):
        y = 740 + i * 46
        c.text(40, y, r["name"].replace("sharded counter, ", "sharded, "), 15, bold=True)
        lost = r["loss_rate"]
        c.text(420, y, f"{lost:.1%}", 15, bold=lost > 0, color=PAL["red"][0] if lost > 0 else PAL["green"][0])
        u = r["busiest_utilisation"]
        kind = "red" if u > 1 else "green"
        wbar = min(u, 5) * 40
        c.rect(530, y, 530 + wbar, y + 22, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(530 + wbar + 8, y + 2, f"{u:.2f}", 14, bold=True, color=PAL[kind][0])
        c.text(800, y, f"{r['like_latency_ms']['p99']:.1f} ms", 15)
        c.text(930, y, f"{r['count_behind']['mean']:,.0f}", 15)
    lu = k["lost_updates"]
    _lines(c, 40, 890, [
        (f"Read-modify-write from two servers lost {lu['read_modify_write']['lost']} of "
         f"{lu['read_modify_write']['likes_sent']:,} likes; an atomic INCR lost "
         f"{lu['atomic_incr']['lost']}.", QUIET, False),
        ("Aggregate every " + ", ".join(f"{r['aggregate_every_ms']:,.0f} ms: {r['mean_behind']:,.0f} behind, "
                                        f"{r['aggregation_reads_per_s']} reads/s" for r in k["aggregation"]) + ".",
         QUIET, False),
    ], size=15, step=22, width=1000)


def _abuse(c, rl):
    zone(c, 1080, 660, 1780, 1060, "3. One client, one key, 3,000 reads/s", "red")
    names = {"none": "no limit", "per_key": f"per key {rl['per_key_limit_per_s']:.0f}/s",
             "per_client_key": f"per (client, key) {rl['per_client_key_limit_per_s']:.0f}/s"}
    c.text(1100, 704, "share served: abuser vs celebrity fans", 15, bold=True, color=PAL["red"][0])
    for i, r in enumerate(rl["runs"]):
        y = 744 + i * 92
        c.text(1100, y, names[r["limit"]], 16, bold=True)
        for j, (who, sent, served, bad) in enumerate((("abuser", r["abuser_sent"], r["abuser_served"], True),
                                                      ("fans", r["celebrity_sent"], r["celebrity_served"], False))):
            share = served / sent
            yy = y + 28 + j * 26
            kind = ("red" if share > 0.5 else "green") if bad else ("green" if share > 0.95 else "red")
            c.text(1100, yy, who, 14, color=QUIET)
            c.rect(1170, yy, 1170 + max(3, 360 * share), yy + 20, 4, PAL[kind][1], PAL[kind][0], 1.4)
            c.text(1170 + max(3, 360 * share) + 8, yy + 1, f"{share:.0%}", 14, bold=True, color=PAL[kind][0])
    c.text(1100, 1020, "A per-key limit also refuses legitimate heat; limit the pair.", 14, color=QUIET)


def scaling() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    c = Canvas(1150, "Hot keys at scale: a celebrity, a hot counter, an abuser",
               "caching-layers/hot-keys/ (Python 3.12). Numbers from load_simulation.json, counters.json and "
               "rate_limiting.json (virtual clock, deterministic).")
    _load(c, sim)
    _counter(c, sim, golden(PATTERN, "counters.json"))
    _abuse(c, golden(PATTERN, "rate_limiting.json"))
    legend(c, [("green", "within capacity, fresh, served"), ("amber", "busy"),
               ("red", "overloaded, lost or refused"), ("teal", "load test")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
