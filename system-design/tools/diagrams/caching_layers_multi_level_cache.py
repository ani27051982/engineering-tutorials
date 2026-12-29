"""Diagrams of system-design/caching-layers/multi-level-cache (Rust): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
caching-layers/multi-level-cache/tests/regression/golden/*.json, so the
images show what the lesson code produced (invalidation windows, admission
policies, hit-ratio curves, TTL jitter, the 50-instance load test and the L2
node failure runs).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "caching-layers/multi-level-cache"

GRID = (226, 230, 236)
SHADE = (254, 243, 199)


def _g(name):
    return golden(PATTERN, name + ".json")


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


def _axes(c: Canvas, x0, y0, x1, y1, xticks, yticks, xpos, ypos, xfmt, yfmt, shade=None, shade_label=None):
    """Axes, grid and tick labels; xpos/ypos map data to pixels."""
    if shade:
        a, b = xpos(shade[0]), xpos(shade[1])
        c.rect(a, y0, b, y1, 0, SHADE)
        if shade_label:
            c.text((a + b) / 2, y0 + 8, shade_label, 14, color=PAL["amber"][0], anchor="m")
    for v in yticks:
        y = ypos(v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(13) / 2, yfmt(v), 13, color=QUIET, anchor="r")
    for v in xticks:
        c.text(xpos(v), y1 + 8, xfmt(v), 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)


def _lin(a0, a1, p0, p1):
    return lambda v: p0 + (p1 - p0) * (v - a0) / (a1 - a0)


def _log(a0, a1, p0, p1):
    return lambda v: p0 + (p1 - p0) * (math.log10(v) - math.log10(a0)) / (math.log10(a1) - math.log10(a0))


def _n(v):
    return f"{v:,}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1236, "Multi-level cache: L1 in every instance, a shared L2 cluster, the database",
               "caching-layers/multi-level-cache/ (Rust, standard library). Reads stop at the first level that has "
               "the key; writes go to the database and L2, then invalidate every L1.")
    blue = PAL["blue"][0]

    def instance(y0, name):
        zone(c, 40, y0, 700, y0 + 165, name, "blue", size=17)
        h = box(c, 56, y0 + 38, 186, y0 + 150, "HTTP", ["GET, PUT", "/items/{id}", "request id"], "blue",
                title_size=18, line_size=16)
        l1 = box(c, 238, y0 + 38, 484, y0 + 150, "L1 near cache (l1.rs)",
                 ["W-TinyLFU, 1,000 entries", "TTL 10 s +-10%, versions"], "teal", title_size=18, line_size=16)
        sf = box(c, 536, y0 + 38, 684, y0 + 150, "single-flight", ["coalesce.rs:", "one fetch", "per key"], "purple",
                 title_size=17, line_size=16)
        c.arrow([(h.x1, l1.cy), (l1.x0, l1.cy)])
        c.arrow([(l1.x1, l1.cy - 20), (sf.x0, l1.cy - 20)])
        c.arrow([(sf.x0, l1.cy + 24), (l1.x1, l1.cy + 24)], dash=True)
        return h, l1, sf

    zone(c, 20, 190, 720, 632, "Instances 1 to 49, all alike (fleet.rs, server.rs)", "blue")
    _, l1a, sfa = instance(232, "instance 1")
    _, _, sfb = instance(417, "instance 49")
    c.text(370, 596, "... 47 more, each with its own L1", 16, color=QUIET, anchor="m")
    c.text_c(212, l1a.cy - 16, "1", 17, color=blue, bold=True)
    c.text_c(510, l1a.cy - 36, "miss", 16, color=QUIET)
    c.text_c(510, l1a.cy + 40, "4", 17, color=blue, bold=True)

    bus = box(c, 20, 712, 720, 802, "Invalidation bus (bus.rs)",
              ["(key, version) to every instance but the writer", "1 ms + exp(4 ms); a message can be lost"], "purple",
              title_size=19, line_size=16)
    hw, l1w, _ = instance(872, "instance 0, the writer")
    c.text_c(212, l1w.cy - 16, "C", 17, color=blue, bold=True)

    zone(c, 830, 190, 1370, 690, "L2: shared cluster (l2.rs)", "green")
    _para(c, 848, 228, "Consistent hashing, 128 virtual nodes each, every key written to 2 distinct nodes. "
                       "Writes and fills are set-if-newer.", 505, 16, step=22)
    for k in range(6):
        col, row = k % 3, k // 3
        x0, y0 = 850 + col * 170, 310 + row * 115
        hot = k == 5
        box(c, x0, y0, x0 + 160, y0 + 95, f"node {k}", ["15,000 entries"] + (["holds key 1"] if hot else []),
            "red" if hot else "green", title_size=17, line_size=16)
    _para(c, 848, 548, "Failure detector: a dead node costs one timeout per request for 0.5 s, then the client "
                       "skips it and reads the other copy. It rejoins empty.", 505, 16, step=22)
    c.text(848, 636, "TTL 5 min +-10%, negative entries 30 s", 17, bold=True, color=PAL["green"][0])

    db = box(c, 1450, 250, 1770, 450, "Database (db.rs)",
             ["rows with a version each", "24 connections,", "1.5 ms + exp(1 ms) a query", "write = new version"],
             "amber", title_size=19, line_size=17)
    sim = box(c, 1450, 526, 1712, 694, "Simulation (sim.rs)",
              ["virtual clock, 50 instances,", "Zipf keys, stale-read check;", "real L1, L2, bus, database;",
               "Mattson hit-ratio curves", "(mattson.rs) size L1 and L2"], "gray", title_size=18, line_size=16)

    # Read path of instances 1 and 49: L2, then the database, then the fills.
    c.arrow([(sfa.x1, 300), (830, 300)])
    c.text_c(775, 284, "2 get", 17, color=blue, bold=True)
    c.arrow([(sfa.x1, 356), (830, 356)], dash=True)
    c.text_c(775, 340, "4 fill", 17, color=blue, bold=True)
    c.arrow([(sfb.x1, sfb.cy), (830, sfb.cy)])
    c.text_c(775, sfb.cy - 16, "2 get", 17, color=blue, bold=True)
    c.arrow([(sfa.cx, sfa.y0), (sfa.cx, 158), (1610, 158), (1610, db.y0)], "3 on an L2 miss: one database query",
            at=(1110, 158), label_color=blue)
    # Write path of instance 0: database, L2, its own L1, then the bus.
    c.arrow([(700, 990), (1735, 990), (1735, db.y1)], "A write the row, version + 1", at=(1240, 990),
            label_color=blue)
    c.arrow([(700, 930), (870, 930), (870, 690)])
    c.text(884, 905, "B set in L2, only if newer", 17, color=blue)
    c.arrow([(361, 872), (361, bus.y1)])
    c.text(375, 828, "D publish (key, version)", 17, color=blue)
    c.arrow([(361, bus.y0), (361, 632)], dash=True)
    c.text(375, 662, "each L1 drops an older version, keeps a floor", 17, color=QUIET)
    # The load test drives the same levels without HTTP.
    c.arrow([(sim.x0, sim.cy), (1370, sim.cy)], color=blue, dash=True)
    c.arrow([(1570, sim.y0), (1570, db.y1)], color=blue, dash=True)

    for x, title, steps in ((900, "Read", ["1  look in the instance's own L1", "2  one fetch per key goes to L2",
                                           "3  on an L2 miss, ask the database", "4  fill L2 (only if newer), "
                                                                                 "then L1"]),
                            (1310, "Write", ["A  the database makes version + 1", "B  set in L2, if newer",
                                             "C  put in the writer's own L1", "D  tell every other L1 on the bus"])):
        c.text(x, 725, title, 18, bold=True, color=blue)
        for i, s in enumerate(steps):
            c.text(x, 755 + i * 28, s, 17, color=QUIET)

    met = box(c, 830, 1022, 1770, 1110, "GET /metrics (metrics.rs)",
              ["reads by level, lookups, DB queries, L2 requests per node, invalidations, stale fills refused"],
              "gray", title_size=18, line_size=17)
    c.arrow([(hw.cx, hw.y1), (hw.cx, 1070), (met.x0, 1070)], "exposes", at=(420, 1070), label_size=17)
    legend(c, [("blue", "request path"), ("teal", "L1"), ("green", "L2"), ("amber", "database"),
               ("purple", "coalescing and invalidation"), ("red", "the node that fails"), ("gray", "metrics, load test"),
               ("arrow", "call"), ("dash", "fill or message"), ("dash-blue", "drives in the load test")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _invalidation_panel(c: Canvas) -> None:
    inv = _g("invalidation")
    b = inv["broadcast"]
    zone(c, 20, 140, 890, 720, "1. Invalidation and its bound (invalidation.json)", "purple")
    _para(c, 40, 176, f"{b['instances']} instances hold version 1; instance 0 writes version 2 at "
                      f"{b['write_at_ms'] / 1000:.0f} s and the bus loses the message to instance "
                      f"{b['bus']['lost_to_instance']}. How long does each one serve version 1 (log scale)?",
          830, 15, step=21)
    x0, x1 = 230, 860
    xp = _log(1, 20_000, x0, x1)
    d = b["delivered_window_ms"]
    rows = [("writer", 1, "green", "0 ms: it put its own write in L1"),
            ("delivered, median", d["median"], "teal", f"{d['median']} ms"),
            ("delivered, slowest", d["max"], "teal", f"{d['max']} ms"),
            ("message lost", b["lost_message_window_ms"], "red", f"{_n(b['lost_message_window_ms'])} ms, until its TTL"),
            ("bound: TTL x 1.1", b["lost_message_bound_ms"], "amber", f"{_n(b['lost_message_bound_ms'])} ms")]
    y = 250
    for v in [1, 10, 100, 1_000, 10_000]:
        c.line([(xp(v), y - 6), (xp(v), y + 5 * 34)], GRID, 1.2)
        c.text(xp(v), y + 5 * 34 + 4, f"{v:,} ms" if v < 1000 else f"{v // 1000} s", 13, color=QUIET, anchor="m")
    for name, v, kind, label in rows:
        c.text(40, y + 3, name, 14)
        w = xp(max(v, 1)) - x0
        stroke, fill = PAL[kind]
        c.rect(x0, y, x0 + max(w, 3), y + 22, 4, fill, stroke, 1.8)
        lx = x0 + max(w, 3) + 8
        if lx > 700:
            c.text(x0 + w - 8, y + 3, label, 13, color=stroke, anchor="r")
        else:
            c.text(lx, y + 3, label, 13, color=QUIET)
        y += 34
    y += 40
    c.text(40, y, "Races that versions settle:", 15, bold=True)
    y += 30
    race = inv["slow_fill_race"]
    l2r = inv["l2_fill_race"]
    ryw = inv["read_your_writes"]
    items = [
        ("slow L1 fill of v1 lands after the invalidation of v2",
         f"versioned: refused, fresh at {race[0]['fresh_from_ms']} ms",
         f"plain: stale until {race[1]['stale_until_ms'] / 1000:.1f} s"),
        ("slow L2 fill of v1 lands after the write of v2",
         f"versioned: L2 keeps v{l2r[0]['l2_serves_version']}",
         f"plain: v{l2r[1]['l2_serves_version']} for every instance, 5 min"),
        ("writer reads right after its write",
         f"write-through: v{ryw[0]['writer_reads_version']}",
         f"bus only: v{ryw[1]['writer_reads_version']} until the TTL"),
        ("messages for v3, v2, v3 arrive in that order",
         "v2 message ignored",
         f"keeps v{inv['reordered_messages']['held_at_end']}"),
    ]
    for what, good, bad in items:
        c.text(40, y, what, 14)
        y += 24
        g = chip(c, 60, y, good, "green", size=13, h=24, pad=8)
        chip(c, g.x1 + 12, y, bad, "red" if not bad.startswith("keeps") else "green", size=13, h=24, pad=8)
        y += 32


def _admission_panel(c: Canvas) -> None:
    a = _g("admission")
    zone(c, 910, 140, 1780, 720, "2. Eviction and admission (admission.json)", "teal")
    t = a["trace"]
    _para(c, 930, 176, f"One instance's {_n(t['reads'])} reads ({t['mix']}). No TTL here: only which keys stay. "
                       f"Best possible (infinite cache): {t['best_possible_pct']}%.", 830, 15, step=21)
    x0, y0, x1, y1 = 1000, 260, 1750, 470
    yp = _lin(0, 70, y1, y0)
    _axes(c, x0, y0, x1, y1, [], [0, 20, 40, 60], lambda v: v, yp, str, lambda v: f"{v:.0f}%")
    rows = a["by_size"]
    gw = (x1 - x0) / len(rows)
    kinds = [("lru_pct", "gray"), ("slru_pct", "amber"), ("w_tinylfu_pct", "teal")]
    for i, r in enumerate(rows):
        gx = x0 + i * gw + 14
        for j, (k, kind) in enumerate(kinds):
            stroke, fill = PAL[kind]
            bx = gx + j * 38
            c.rect(bx, yp(r[k]), bx + 32, y1, 3, fill, stroke, 1.6)
        c.text(gx + 55, y1 + 8, f"{_n(r['size'])} entries", 13, color=QUIET, anchor="m")
        c.text(gx + 95, yp(r["w_tinylfu_pct"]) - 20, f"{r['w_tinylfu_pct']:.1f}", 12, color=PAL["teal"][0], anchor="m")
        c.text(gx + 16, yp(r["lru_pct"]) - 20, f"{r['lru_pct']:.1f}", 12, color=QUIET, anchor="m")
    y = 510
    y = _para(c, 930, y, "Gray LRU, amber segmented LRU, teal W-TinyLFU (1% window, a 4-bit count-min sketch that "
                         "halves after 10 x capacity reads, then every 5 x). The Mattson curve equals the real LRU at every size.",
              830, 15, step=21)
    y += 6
    c.text(930, y, "Hit ratio at 1,000 entries as crawler traffic grows:", 15, bold=True)
    y += 28
    for r in a["scan_resistance_at_1000"]:
        c.text(930, y, f"{r['crawler_share_pct']}% one-off reads", 14)
        c.text(1160, y, f"LRU {r['lru_pct']:.1f}%", 14, color=QUIET)
        c.text(1320, y, f"SLRU {r['slru_pct']:.1f}%", 14, color=PAL["amber"][0])
        c.text(1500, y, f"W-TinyLFU {r['w_tinylfu_pct']:.1f}%", 14, color=PAL["teal"][0])
        y += 24


def _sizing_panel(c: Canvas) -> None:
    s = _g("sizing")
    zone(c, 20, 740, 890, 1320, "3. Sizing each level from hit-ratio curves (sizing.json)", "blue")
    _para(c, 40, 776, "Stack distances (Mattson, one pass with a Fenwick tree) give the LRU hit ratio at every "
                      "size at once. L1 from one instance's trace; L2 from the stream of L1 misses.", 830, 15, step=21)
    x0, y0, x1, y1 = 110, 850, 860, 1090
    xp = _log(100, 100_000, x0, x1)
    yp = _lin(0, 100, y1, y0)
    _axes(c, x0, y0, x1, y1, [125, 1_000, 10_000, 90_000], [0, 25, 50, 75, 100], xp, yp,
          lambda v: f"{v:,}", lambda v: f"{v:.0f}%")
    l1 = s["l1_curve_instance_0"]
    l2 = s["l2_curve_on_l1_misses"]
    c.line([(xp(r["size"]), yp(r["hit_pct"])) for r in l1], PAL["teal"][0], 3)
    c.line([(xp(r["size"]), yp(r["hit_pct"])) for r in l2], PAL["blue"][0], 3)
    for r in l1:
        c.circle(xp(r["size"]), yp(r["hit_pct"]), 4, PAL["teal"][0])
    for r in l2:
        c.circle(xp(r["size"]), yp(r["hit_pct"]), 4, PAL["blue"][0])
    c.line([(xp(s["l1_size"]), y0), (xp(s["l1_size"]), y1)], PAL["teal"][0], 1.6, dash=True)
    c.line([(xp(s["l2_size"]), y0), (xp(s["l2_size"]), y1)], PAL["blue"][0], 1.6, dash=True)
    c.text(xp(s["l1_size"]) + 6, y0 + 4, f"L1 {_n(s['l1_size'])}", 13, color=PAL["teal"][0])
    c.text(xp(s["l2_size"]) - 6, y0 + 4, f"L2 {_n(s['l2_size'])}", 13, color=PAL["blue"][0], anchor="r")
    c.text(x0 + 10, y1 - 60, "L1, one instance (teal)", 13, color=PAL["teal"][0])
    c.text(x0 + 10, y1 - 40, "L2, on L1 misses, warm (blue)", 13, color=PAL["blue"][0])
    m = s["memory"]
    y = 1128
    y = _para(c, 40, y, f"Each L1 doubling adds about {l1[3]['gain_from_doubling_pts']:.1f} points (Zipf has no knee), "
                        f"so L1 is set by memory: {_n(s['l1_size'])} entries = {m['l1_mb_per_instance']} MB per instance, "
                        f"{s['l1_hit_pct_fleet']}% of reads. L2 sees {_n(s['l2_reads_per_s'])} reads/s; the smallest size "
                        f"under {_n(s['db_budget_per_s'])} database reads/s is {_n(s['l2_size'])} keys "
                        f"({_n(s['db_reads_per_s'])}/s), {m['l2_mb_cluster']} MB with 2 copies, "
                        f"{m['l2_mb_per_node_6_nodes']} MB per node on 6 nodes.", 830, 15, step=21)
    cold = {r["size"]: r["hit_pct"] for r in s["cold_start_l2_curve_same_sizes"]}
    y += 8
    _para(c, 40, y, f"The L2 curve starts warm (the 40,000 hottest items preloaded, as in the load test). Counted "
                    f"from empty it reads {cold[s['l2_size']]}% at {_n(s['l2_size'])} instead of {s['l2_hit_pct']}%: "
                    "a short trace overstates the misses of a long-lived cache. The L1 curve flattens at 8,000 only "
                    "because one instance's 20 s trace has no more distinct keys.", 830, 15, step=21)


def _expiry_panel(c: Canvas) -> None:
    e = _g("expiry")
    zone(c, 910, 740, 1780, 1320, "4. TTL jitter and negative caching (expiry.json)", "amber")
    _para(c, 930, 776, "10,000 keys loaded at the same moment with a 60 s TTL: reloads per second when they expire.",
          830, 15, step=21)
    x0, y0, x1, y1 = 1010, 820, 1750, 1000
    xp = _lin(46, 74, x0, x1)
    yp = _log(100, 10_000, y1, y0)
    _axes(c, x0, y0, x1, y1, [48, 54, 60, 66, 72], [100, 1_000, 10_000], xp, yp, lambda v: f"{v} s",
          lambda v: f"{v:,}")
    kinds = {0: "red", 10: "amber", 20: "teal"}
    for j in e["ttl_jitter_10000_keys_ttl_60s"]:
        kind = kinds[j["jitter_pct"]]
        stroke, fill = PAL[kind]
        for sec, n in j["per_second"]:
            cx = xp(sec + 0.5)
            off = {0: -8, 10: 0, 20: 8}[j["jitter_pct"]]
            c.rect(cx + off - 4, yp(n), cx + off + 4, y1, 1, fill, stroke, 1.2)
    y = 1036
    for j in e["ttl_jitter_10000_keys_ttl_60s"]:
        kind = kinds[j["jitter_pct"]]
        chip(c, 930, y, f"jitter {j['jitter_pct']}%", kind, size=13, h=24, pad=8)
        c.text(1060, y + 3, f"peak {_n(j['peak_reloads_in_one_second'])} reloads in one second, spread over "
                            f"{j['seconds_with_expiries']} s", 14, color=QUIET)
        y += 30
    y += 10
    c.text(930, y, "20,000 reads of 1,000 missing ids from 50 instances: database reads", 15, bold=True)
    y += 28
    names = {(0, 0): "no negative entries", (2000, 0): "L1 only, 2 s", (0, 30000): "L2 only, 30 s",
             (2000, 30000): "L1 2 s + L2 30 s"}
    for r in e["negative_caching_20000_reads_of_1000_missing_ids"]:
        name = names[(r["l1_negative_ttl_ms"], r["l2_negative_ttl_ms"])]
        c.text(930, y + 2, name, 14)
        kind = "red" if r["db_reads"] > 10_000 else "green"
        _bar(c, 1130, y, 0.027 * r["db_reads"], 20, kind, _n(r["db_reads"]), 13)
        y += 26


def algorithms() -> Canvas:
    c = Canvas(1420, "Multi-level cache: invalidation, admission, sizing, expiry",
               "Every number is read from caching-layers/multi-level-cache/tests/regression/golden/ (scripted "
               "operations and a virtual clock).")
    _invalidation_panel(c)
    _admission_panel(c)
    _sizing_panel(c)
    _expiry_panel(c)
    legend(c, [("teal", "L1 / W-TinyLFU / jitter 20%"), ("blue", "L2"), ("green", "correct"),
               ("amber", "SLRU / bound / jitter 10%"), ("gray", "LRU"), ("red", "stale or overloaded"),
               ("purple", "invalidation")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
LOAD_KIND = {"L2 only": "gray", "L1 LRU + L2": "amber", "L1 W-TinyLFU + L2": "teal",
             "L1 W-TinyLFU + L2, TTL only": "red"}
FAIL_KIND = {"L2 only, 1 copy, no coalescing": "red", "L2 only, 1 copy, coalescing": "amber",
             "L1 + L2, 1 copy, coalescing": "blue", "L1 + L2, 2 copies, coalescing": "green"}


def _load_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    zone(c, 20, 140, 890, 720, "1. 50 instances, 50,000 reads/s (loadtest.json)", "blue")
    _para(c, 40, 176, f"{w['duration_ms'] // 1000} s on a virtual clock, Zipf s = {w['zipf_s']} over "
                      f"{_n(w['catalog'])} items, {w['crawler_pct']:.0f}% crawler, {w['write_pct']}% writes. "
                      "Same reads for every configuration.", 830, 15, step=21)
    y = 250
    metrics = [("L2 network requests per second", "l2_requests_per_s", 70_000, lambda v: _n(v)),
               ("database reads per second", "db_qps", 70_000, lambda v: _n(v)),
               ("read p50", "p50_us", 500, lambda v: f"{v / 1000:.2f} ms")]
    for title, key, scale, fmt in metrics:
        c.text(40, y, title, 15, bold=True)
        y += 26
        for cfg in lt["configs"]:
            kind = LOAD_KIND[cfg["name"]]
            v = cfg[key]
            _bar(c, 290, y, 480 * v / scale, 18, kind, fmt(v), 13)
            c.text(40, y + 1, cfg["name"].replace("L1 W-TinyLFU + L2, TTL only", "W-TinyLFU, TTL only"), 13,
                   color=QUIET)
            y += 22
        y += 14
    base = lt["configs"][0]
    tiny = [x for x in lt["configs"] if x["name"] == "L1 W-TinyLFU + L2"][0]
    cut = 100 * (1 - tiny["l2_requests_per_s"] / base["l2_requests_per_s"])
    _para(c, 40, y, f"W-TinyLFU L1 removes {cut:.0f}% of the L2 traffic and the network hop from "
                    f"{tiny['l1_hit_pct']:.0f}% of the reads; it does not reduce database reads (L1 holds almost "
                    "only what L2 also holds). That is L2's job.", 830, 15, step=21)


def _stale_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 910, 140, 1780, 720, "2. Stale reads after writes, and memory", "teal")
    _para(c, 930, 176, "A read is stale if it returns an older version than one already committed when the read "
                       "started. 2,014 writes in the run.", 830, 15, step=21)
    y = 250
    for x, h in [(930, "configuration"), (1330, "L1 hit"), (1450, "stale"), (1560, "per million"), (1760, "oldest")]:
        c.text(x, y, h, 14, bold=True, anchor="l" if x == 930 else "r")
    for cfg in lt["configs"]:
        y += 30
        kind = LOAD_KIND[cfg["name"]]
        c.line([(930, y + 9), (952, y + 9)], PAL[kind][0], 4)
        c.text(960, y, cfg["name"], 14)
        c.text(1330, y, f"{cfg['l1_hit_pct']:.1f}%", 14, anchor="r")
        c.text(1450, y, _n(cfg["stale_reads"]), 14, anchor="r")
        c.text(1560, y, f"{cfg['stale_per_million']:,.1f}", 14, anchor="r")
        c.text(1760, y, f"{cfg['stale_max_ms'] / 1000:.1f} s", 14, anchor="r")
    y += 50
    tiny = [x for x in lt["configs"] if x["name"] == "L1 W-TinyLFU + L2"][0]
    ttl = [x for x in lt["configs"] if x["name"].endswith("TTL only")][0]
    y = _para(c, 930, y, f"Invalidation cuts stale reads {ttl['stale_reads'] // max(tiny['stale_reads'], 1)}x. "
                         f"What is left are L1 hits in the few ms before a message arrives, and L1 hits after one "
                         f"of the {tiny['invalidations_lost']} lost messages (0.2% loss), which end by the L1 TTL "
                         "(11 s at most).", 830, 15, step=21)
    y += 14
    c.text(930, y, "Memory", 15, bold=True)
    y += 28
    l1_fleet_mb = tiny["l1_kb_per_instance"] * 50 / 1000
    l2_mb = 1.12 * tiny["l2_entries"] / 1000
    _bar(c, 930, y, 3 * l1_fleet_mb, 20, "teal",
         f"L1: {tiny['l1_kb_per_instance']:,} KB per instance, {l1_fleet_mb:.0f} MB for 50", 13)
    y += 30
    _bar(c, 930, y, 3 * l2_mb, 20, "green",
         f"L2: {_n(tiny['l2_entries'])} entries = {l2_mb:.0f} MB, {l2_mb / 6:.1f} MB per node", 13)


def _failure_panel(c: Canvas) -> None:
    f = _g("l2_failure")
    fl = f["failure"]
    zone(c, 20, 740, 1200, 1300, "3. An L2 node dies at 6 s and returns empty at 14 s (l2_failure.json)", "red")
    _para(c, 40, 776, f"Node {fl['node']} holds the hottest key. Database reads per second for each "
                      "configuration (same reads):", 1140, 15, step=21)
    x0, y0, x1, y1 = 110, 820, 1170, 1100
    xp = _lin(0, 20, x0, x1)
    yp = _lin(0, 10_000, y1, y0)
    _axes(c, x0, y0, x1, y1, [0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20], [0, 2_500, 5_000, 7_500, 10_000], xp, yp,
          lambda v: f"{v} s", lambda v: f"{v:,}", shade=(fl["dies_at_ms"] / 1000, fl["back_empty_at_ms"] / 1000),
          shade_label="node down")
    for cfg in f["configs"]:
        stroke = PAL[FAIL_KIND[cfg["name"]]][0]
        pts = [(xp(i + 0.5), yp(v)) for i, v in enumerate(cfg["db_reads_per_s"])]
        c.line(pts, stroke, 3)
        for p in pts:
            c.circle(p[0], p[1], 3.5, stroke)
    y = 1140
    for cfg in f["configs"]:
        stroke = PAL[FAIL_KIND[cfg["name"]]][0]
        c.line([(40, y + 9), (64, y + 9)], stroke, 4)
        c.text(72, y, cfg["name"], 14)
        c.text(560, y, f"DB reads that second {_n(cfg['db_reads_per_s'][6])}", 14, color=QUIET)
        c.text(800, y, f"p99 that second {cfg['p99_us_per_s'][6] / 1000:.0f} ms", 14, color=QUIET)
        c.text(1170, y, f"{_n(cfg['l2_timeouts'])} timeouts", 14, color=QUIET, anchor="r")
        y += 26


def _ring_panel(c: Canvas) -> None:
    f = _g("l2_failure")
    r = f["rebalance_100000_keys"]
    zone(c, 1220, 740, 1780, 1300, "4. Changing the L2 cluster", "green")
    y = 780
    c.text(1240, y, "Keys that move (of 100,000):", 15, bold=True)
    y += 30
    for name, v, kind in [("add a 7th node, ring", r["add_7th_node_moved_pct"], "green"),
                          ("remove a node, ring", r["remove_a_node_moved_pct"], "green"),
                          ("hash mod 6 -> 7", r["hash_mod_6_to_7_moved_pct"], "red")]:
        c.text(1240, y + 2, name, 14)
        _bar(c, 1420, y, 2.6 * v, 20, kind, f"{v:.1f}%", 13)
        y += 30
    y += 10
    lt = _g("loadtest")
    hot = lt["configs"][0]["l2_hottest_node_pct"]
    y = _para(c, 1240, y, f"With 128 virtual nodes the busiest of 6 nodes takes {hot:.1f}% of L2 requests "
                          "(16.7% is even). The hottest key still lives on 2 nodes: L1 is what spreads it, "
                          "every instance keeps its own copy.", 520, 15, step=21)
    y += 10
    y = _para(c, 1240, y, "With one copy a node loss costs twice: its sixth of the keys is refetched when it dies "
                          "and again when it returns empty (the 14 s bump). A second copy, with twice "
                          "the memory per node (30,000 entries here), turns the loss into a non-event (green line): "
                          "reads fail over at once, at the cost of one timeout each until the 0.5 s detection, and "
                          "the empty node refills from the other copy.", 520, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1400, "Multi-level cache at scale: 50 instances, one L2 cluster, one database",
               "Virtual clock, seed 42, the same 999,198 reads for every configuration. Numbers from "
               "caching-layers/multi-level-cache/tests/regression/golden/.")
    _load_panel(c)
    _stale_panel(c)
    _failure_panel(c)
    _ring_panel(c)
    legend(c, [("gray", "L2 only"), ("amber", "L1 LRU / coalescing"), ("teal", "L1 W-TinyLFU"),
               ("red", "TTL only / no coalescing"), ("blue", "L1 + L2, 1 copy"), ("green", "2 copies")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
