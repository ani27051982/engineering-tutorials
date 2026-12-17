"""Third diagram of system-design/caching (Python): running the cache at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the caching lesson, next to the
architecture and algorithms images drawn in ``render_diagrams.py``. Every
number is read from caching/tests/regression/golden/*.json: the hit ratio
curves, the load-test results, the node-loss windows and the race counts.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, PAL, QUIET, Canvas, chip, golden, legend, line_height, zone

PATTERN = "caching"

POLICY_KIND = {"lru": "blue", "lfu": "purple", "tinylfu": "teal"}
POLICY_NAME = {"lru": "LRU", "lfu": "LFU", "tinylfu": "TinyLFU"}


def _curve_panel(c: Canvas) -> None:
    sz = golden("caching", "sizing_curve.json")
    curves, wl = sz["hit_ratio_curve"], sz["workload"]
    zone(c, 20, 140, 890, 650, "1. Hit ratio vs cache size (sizing_curve.json)", "purple")
    c.text(40, 176, f"{wl['requests']:,} requests, Zipf s={wl['zipf_s']} over {wl['keys']:,} keys; "
                    "LRU from one Mattson pass, LFU and TinyLFU simulated", 16, color=QUIET)
    x0, x1, y0, y1 = 120, 850, 560, 230  # plot box: y0 is the 0% line
    sizes = sorted(int(s) for s in curves["lru"])
    X = lambda s: x0 + (x1 - x0) * math.log2(s / sizes[0]) / math.log2(sizes[-1] / sizes[0])  # noqa: E731
    Y = lambda h: y0 - (y0 - y1) * h  # noqa: E731
    for pct in (0, 20, 40, 60, 80, 100):
        y = Y(pct / 100)
        c.line([(x0, y), (x1, y)], (226, 232, 240) if pct else EDGE, 1.5 if pct else 2)
        c.text(x0 - 12, y - line_height(15) / 2, f"{pct}%", 15, color=QUIET, anchor="r")
    for s in sizes:
        c.line([(X(s), y0), (X(s), y0 + 6)], EDGE, 2)
        c.text_c(X(s), y0 + 20, f"{s:,}", 15, color=QUIET)
    c.text_c((x0 + x1) / 2, y0 + 46, "cache size in entries (log scale: each step doubles)", 15, color=QUIET)
    for name in ("lru", "lfu", "tinylfu"):
        color = PAL[POLICY_KIND[name]][0]
        pts = [(X(s), Y(curves[name][str(s)])) for s in sizes]
        c.line(pts, color, 3.5)
        for p in pts:
            c.circle(p[0], p[1], 5, color)
    # Series labels in the empty upper-left corner of the plot.
    x = x0 + 16
    for name in ("lru", "lfu", "tinylfu"):
        x = chip(c, x, y1 + 6, POLICY_NAME[name], POLICY_KIND[name], size=15, h=28, pad=10).x1 + 10
    target = sz["size_for_target"]["70%"]
    c.text(x0 + 16, y1 + 46, "Entries for a 70% hit ratio: " + ", ".join(
        f"{POLICY_NAME[n]} {target[n]:,}" for n in ("lru", "tinylfu", "lfu")), 15)
    gains = sz["lru_gain_per_doubling"]
    c.text(x0 + 16, y1 + 72, f"LRU gains {min(gains) * 100:.0f} to {max(gains) * 100:.0f} points per doubling: "
                             "no knee before the working set fits", 15, color=QUIET)


def _load_panel(c: Canvas) -> None:
    sim = golden("caching", "load_simulation.json")
    rows = sim["policy_and_size"]
    cfg = rows[0]["config"]
    capacity = cfg["db_connections"] * 1000 / (cfg["db_base_ms"] + cfg["db_extra_ms"])
    zone(c, 910, 140, 1780, 650, "2. Load test: database load per policy and size (load_simulation.json)", "blue")
    c.text(930, 176, f"{cfg['qps']:,.0f} req/s, Zipf over {cfg['keys']:,} keys, {cfg['db_connections']} DB "
                     f"connections (~{capacity:,.0f} q/s), virtual clock", 16, color=QUIET)
    bx0, bx1 = 1135, 1520
    top = 250
    peak = max(r["db_qps"] for r in rows)
    B = lambda q: bx0 + (bx1 - bx0) * q / peak  # noqa: E731
    cap_x = B(capacity)
    c.line([(cap_x, top - 30), (cap_x, top + len(rows) * 62 - 8)], PAL["red"][0], 2.5, dash=True)
    c.text(cap_x - 6, top - 36, f"DB capacity ~{capacity / 1000:.1f}k q/s", 15, color=PAL["red"][0], anchor="r")
    for i, r in enumerate(rows):
        y = top + i * 62
        name = r["config"]["name"]
        kind = POLICY_KIND.get(r["config"]["policy"], "gray")
        c.text(930, y + 6, name, 16, bold=True)
        over = r["db_qps"] > capacity
        stroke, fill = PAL["red" if over else kind]
        c.rect(bx0, y, B(r["db_qps"]), y + 34, 4, fill, stroke, 2)
        label = f"{r['db_qps'] / 1000:.1f}k q/s"
        end = B(r["db_qps"])
        if end + 10 + 80 < bx1 + 10:
            # Keep the number clear of the dashed capacity line.
            lx = cap_x + 8 if end < cap_x < end + 8 + 80 else end + 8
            c.text(lx, y + 7, label, 15, color=QUIET)
        else:
            c.text(end - 8, y + 7, label, 15, anchor="r")
        lat = r["latency_ms"]
        c.text(1540, y - 2, f"p99 {lat['p99']:.1f} ms", 15, bold=True)
        c.text(1540, y + 20, f"hit {r['hit_ratio'] * 100:.1f}%, err {r['error_rate'] * 100:.1f}%", 15,
               color=PAL["red"][0] if r["error_rate"] else QUIET)
    c.text(930, 622, "Red bars exceed the database: queries are shed (errors) and p99 sits near the 50 ms limit.",
           15, color=QUIET)


def _node_loss_panel(c: Canvas) -> None:
    nl = golden("caching", "load_simulation.json")["node_loss"]
    windows, cfg = nl["windows"], nl["config"]
    zone(c, 20, 680, 890, 1190, "3. One of four cache nodes crashes (load_simulation.json)", "amber")
    c.text(40, 716, f"{cfg['shards']} LRU shards on a consistent-hash ring, {cfg['cache_entries']:,} entries in "
                    f"total; {nl['failed_node']} lost at {cfg['fail_node_at_s']:.1f} s", 16, color=QUIET)
    x0, x1, y0, y1 = 120, 860, 1100, 800
    peak = max(w["db_qps"] for w in windows)
    top_val = math.ceil(peak / 2000) * 2000
    Y = lambda v: y0 - (y0 - y1) * v / top_val  # noqa: E731
    for v in range(0, top_val + 1, 4000):
        c.line([(x0, Y(v)), (x1, Y(v))], (226, 232, 240) if v else EDGE, 1.5 if v else 2)
        c.text(x0 - 12, Y(v) - line_height(15) / 2, f"{v // 1000}k", 15, color=QUIET, anchor="r")
    step = (x1 - x0) / len(windows)
    crash = cfg["fail_node_at_s"]
    for i, w in enumerate(windows):
        bx = x0 + i * step + 8
        after = w["start_s"] >= crash
        stroke, fill = PAL["amber" if after else "blue"]
        c.rect(bx, Y(w["db_qps"]), bx + step - 16, y0, 4, fill, stroke, 2)
        c.text_c(bx + (step - 16) / 2, Y(w["db_qps"]) - 14, f"{w['db_qps'] / 1000:.1f}", 14, color=QUIET)
        if i % 2 == 0:
            c.text_c(x0 + i * step, y0 + 18, f"{w['start_s']:.1f} s", 14, color=QUIET)
    cx = x0 + step * crash / cfg["window_s"]
    c.line([(cx, y1 - 40), (cx, y0)], PAL["red"][0], 3)
    c.text(cx + 8, y1 - 46, "node crash: its keys miss on their new owners", 15, bold=True, color=PAL["red"][0])
    before = windows[int(crash / cfg["window_s"]) - 1]
    spike = windows[int(crash / cfg["window_s"])]
    c.text(40, 1136, f"DB q/s per {cfg['window_s']} s window, in thousands. Jump {before['db_qps']:,} -> "
                     f"{spike['db_qps']:,} q/s;", 15, color=QUIET)
    c.text(40, 1160, f"hit ratio {before['hit_ratio'] * 100:.1f}% -> {spike['hit_ratio'] * 100:.1f}%, then it "
                     "settles lower: a quarter of the cache memory is gone.", 15, color=QUIET)


def _race_panel(c: Canvas) -> None:
    races = golden("caching", "consistency_races.json")
    zone(c, 910, 680, 1780, 1190, "4. Stale fill race and its fixes (consistency_races.json)", "red")
    example = races["examples"]["stale_fill_delete_after_commit"]
    c.text(930, 716, "Cache-aside, delete after commit. Each chip is one step; time runs left to right.", 16,
           color=QUIET)
    lanes = {"R": 790, "W": 850}
    c.text(930, lanes["R"] + 5, "Reader", 16, bold=True)
    c.text(930, lanes["W"] + 5, "Writer", 16, bold=True)
    x = 1020
    for step in example["trace"]:
        actor, label = step.split(": ", 1)
        if label.startswith("done"):
            label = "delete k" if actor == "W" else f"set k = {label.split('-> ')[1]}"
        kind = "red" if label.startswith("set") else ("blue" if actor == "R" else "green")
        b = chip(c, x, lanes[actor], label, kind, size=15, h=30, pad=8)
        x = b.x1 + 12
    final = example["trace"][-1].split("-> ")[1]
    c.text(930, 896, f"Final cache: {final}, database: v2. Stale until the TTL expires.", 15, bold=True,
           color=PAL["red"][0])
    table = races["interleavings"]
    rows = [("delete_before_commit", "Delete before commit"), ("delete_after_commit", "Delete after commit"),
            ("double_delete", "+ delayed second delete"), ("versioned_sets", "Versioned sets (CAS)"),
            ("leases", "Leases"), ("update_on_write", "Update cache on write"),
            ("versioned_update_on_write", "Versioned update")]
    hx = (1250, 1480, 1660)
    y = 934
    c.text(930, y, "Strategy", 15, bold=True)
    c.text(hx[0], y, "reader + writer", 15, bold=True)
    c.text(hx[1], y, "2 writers", 15, bold=True)
    c.text(hx[2], y, "verdict", 15, bold=True)
    c.text(hx[0], y + 20, "stale / interleavings", 13, color=QUIET)
    for i, (key, name) in enumerate(rows):
        r = table[key]
        yy = y + 46 + i * 27
        bad = r["reader_writer_cold_stale"] + r["two_writers_stale"]
        c.text(930, yy, name, 15)
        c.text(hx[0], yy, f"{r['reader_writer_cold_stale']} / {r['reader_writer_cold_interleavings']}", 15, mono=True)
        c.text(hx[1], yy, f"{r['two_writers_stale']} / {r['two_writers_interleavings']}", 15, mono=True)
        # The delayed second delete only narrows the window (a reader slower
        # than the delay still wins), so it gets its own verdict.
        if key == "double_delete":
            verdict, kind = "rarer", "amber"
        else:
            verdict, kind = ("stale", "red") if bad else ("safe", "green")
        c.text(hx[2], yy, verdict, 15, bold=True, color=PAL[kind][0])


def scaling() -> Canvas:
    c = Canvas(1290, "Caching at scale: sizing, load, node loss, consistency",
               "Numbers read from caching/tests/regression/golden/: a seeded Zipf workload, the virtual-clock "
               "load test and every interleaving of the invalidation races.")
    _curve_panel(c)
    _load_panel(c)
    _node_loss_panel(c)
    _race_panel(c)
    legend(c, [("blue", "LRU / before the crash"), ("purple", "LFU"), ("teal", "TinyLFU"),
               ("amber", "after the crash"), ("red", "over capacity / stale"), ("green", "safe step"),
               ("gray", "no cache")])
    return c


DIAGRAMS = {"scaling": scaling}
