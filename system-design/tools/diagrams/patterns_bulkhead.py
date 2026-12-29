"""Diagrams of system-design/patterns/bulkhead (Rust): architecture, algorithms, scaling.

Every measured number drawn in the algorithms and scaling images is read from
patterns/bulkhead/tests/regression/golden/*.json, so the images show what
the lesson code produced (the semaphore trace, Erlang B sizing, the limiter
comparison, the shuffle-shard overlap math and the virtual-clock load test).
The architecture image shows the gateway's default limits, the load test's
latencies and an example occupancy.

Author: Animesh Kumar Dubey
"""

from render_diagrams import (EDGE, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, text_width,
                             wrap, zone)

PATTERN = "patterns/bulkhead"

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


def _chart(c: Canvas, x0, y0, x1, y1, xmax, ymax, xticks, yticks, xfmt, yfmt, shade=None, shade_label=None):
    """Axes, grid and labels; returns a function mapping data to pixels."""
    def px(x, y):
        return (x0 + (x1 - x0) * x / xmax, y1 - (y1 - y0) * y / ymax)

    if shade:
        a, b = px(shade[0], 0)[0], px(shade[1], 0)[0]
        c.rect(a, y0, b, y1, 0, SHADE)
        if shade_label:
            c.text((a + b) / 2, y1 - (y1 - y0) * 0.45, shade_label, 15, color=PAL["amber"][0], anchor="m")
    for v in yticks:
        _, y = px(0, v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(13) / 2, yfmt(v), 13, color=QUIET, anchor="r")
    for v in xticks:
        x, _ = px(v, 0)
        c.text(x, y1 + 10, xfmt(v), 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)
    return px


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1062, "Bulkhead: one gateway worker and the pools that keep its dependencies apart",
               "patterns/bulkhead/ (Rust, standard library). Limits are the gateway's defaults, latencies the load test's, "
               "calls in flight an example.")
    amber, teal = PAL["amber"][0], PAL["teal"][0]
    tn = box(c, 20, 185, 250, 300, "Tenants", ["100 tenants,", "tenant 0 is noisy"], "gray")
    rt = box(c, 20, 400, 250, 640, "Router (shard.rs)", ["shuffle shard:", "2 of 8 workers, or a", "cell from a directory.",
                                                       "Library and simulation;", "the gateway only", "shows it: GET /route"],
             "purple", title_size=19, line_size=17)
    zone(c, 320, 130, 1340, 932, "Gateway worker (server.rs), one of 8", "blue")
    hd = box(c, 345, 185, 775, 300, "HTTP handler", ["GET /call/{dep}?tenant=...", "request id, one JSON log line"], "blue",
             title_size=20, line_size=17)
    tc = box(c, 865, 185, 1315, 300, "Tenant cap (bulkhead.rs)", ["one tenant holds at most a share", "of a pool, else 429"],
             "purple", title_size=20, line_size=17)
    zone(c, 345, 360, 1315, 685, "Semaphore per dependency (semaphore.rs)", "teal")
    zone(c, 1410, 360, 1780, 762, "Dependencies", "gray")
    zone(c, 1410, 805, 1780, 932, "Library only, not in the gateway", "teal")
    rows = [("pool a", "limit 16, wait 4: 6 in flight, nobody waiting", "green", "dependency A", "healthy, 20 ms"),
            ("pool b", "limit 16, wait 4: 5 in flight, nobody waiting", "green", "dependency B", "healthy, 30 ms"),
            ("pool c", "limit 8, wait 4: full, 4 waiting, the next call gets 503 at once", "red", "dependency C",
             "slow: 2,000 ms")]
    for i, (name, line, kind, dep, note) in enumerate(rows):
        y0 = 405 + i * 88
        p = box(c, 370, y0, 1290, y0 + 72, name, [line], kind, title_size=19, line_size=17)
        d = box(c, 1440, y0, 1750, y0 + 72, dep, [note], kind, title_size=19, line_size=17)
        c.arrow([(p.x1, p.cy), (d.x0, d.cy)])
    c.text(1440, 678, "C is the slow one. Its pool", 17, color=QUIET)
    c.text(1440, 702, "fills, A and B keep their", 17, color=QUIET)
    c.text(1440, 726, "own permits and answer.", 17, color=QUIET)
    lm = box(c, 345, 785, 800, 907, "Limit (limit.rs), one per pool", ["fixed: Little's law, Erlang B; or adaptive:",
                                                                     "gradient, with a maximum for each pool",
                                                                     "(AIMD is in the library only)"],
             "amber", title_size=19, line_size=17)
    mt = box(c, 850, 785, 1315, 907, "GET /metrics, /pools", ["in flight, limit, waiting,", "utilization, rejections by reason"],
             "gray", title_size=19, line_size=17)
    tp = box(c, 1430, 846, 1760, 922, "Thread pool (threadpool.rs)", ["N threads and a bounded queue"],
             "teal", title_size=18, line_size=16)

    c.arrow([(tn.cx, tn.y1), (tn.cx, rt.y0)])
    c.text(tn.cx + 12, 339, "requests", 18, color=QUIET)
    c.arrow([(rt.x1, rt.cy), (285, rt.cy), (285, hd.cy), (hd.x0, hd.cy)])
    c.arrow([(hd.x1, hd.cy), (tc.x0, tc.cy)])
    c.arrow([(tc.cx, tc.y1), (tc.cx, 360)])
    c.arrow([(420, lm.y0), (420, 685)], color=amber)
    c.text(408, 724, "size", 17, color=amber, anchor="r")
    c.arrow([(490, 685), (490, lm.y0)], dash=True)
    c.text(502, 724, "RTT, timeouts", 17, color=QUIET)
    c.arrow([(mt.cx, 685), (mt.cx, mt.y0)], dash=True)
    c.text(mt.cx + 12, 724, "gauges", 17, color=QUIET)
    c.arrow([(tp.cx, 805), (tp.cx, 762)], dash=True, color=teal)
    c.text(tp.cx + 14, 773, "blocking clients", 17, color=teal)
    legend(c, [("blue", "request path"), ("purple", "tenant isolation"), ("teal", "pool type, thread pool"),
               ("green", "healthy, has room"), ("red", "slow or full"), ("amber", "pool size"),
               ("gray", "tenants, metrics"), ("arrow", "call"), ("arrow-amber", "sets the limit"),
               ("dash", "samples and gauges"), ("dash-teal", "alternative to a semaphore")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _semaphore_panel(c: Canvas) -> None:
    s = _g("semaphore")
    pd, sp = s["per_dependency"], s["shared_pool"]
    zone(c, 20, 140, 890, 720, f"1. A pool of {pd['limit']} with a queue of {pd['queue']} (semaphore.json)", "teal")
    cols = [40, 110, 180, 290, 390, 470]
    y = 180
    for x, h in zip(cols, ["pool", "call", "op", "in flight", "queued", "result"]):
        c.text(x, y, h, 15, bold=True)
    for r in pd["trace"]:
        y += 27
        res = r["result"].replace('"', "")
        kind = "green" if res.startswith("run") or "now running [c" in res else (
            "amber" if res.startswith("queued") else ("red" if "rejected" in res else "gray"))
        if res.startswith("c2 finished"):
            res = "c2 done; c6 gave up: dropped"
        elif res.startswith("released"):
            res = "c1 done; c5 runs"
        c.text(cols[0], y + 3, r["pool"], 15, color=PAL["red" if r["pool"] == "c" else "blue"][0], bold=True)
        c.text(cols[1], y + 3, r["call"], 15, mono=True)
        c.text(cols[2], y + 3, r["op"], 15)
        c.text(cols[3] + 30, y + 3, str(r["in_flight"]), 15, anchor="m")
        c.text(cols[4] + 25, y + 3, str(r["queued"]), 15, anchor="m")
        chip(c, cols[5], y, res, kind, size=14, h=25, pad=8)
    y += 44
    st = pd["stats"]
    y = _para(c, 40, y, f"Pool c: {st['c']['admitted']} admitted, {st['c']['rejected_full']} rejected at once, "
                        f"{st['c']['expired']} expired in the queue. Pool a: {st['a']['admitted']} admitted, none "
                        "rejected: c being full does not touch a.", 830, 15, step=21)
    y += 6
    runs = sum(1 for r in sp["trace"] if r["result"] == "run")
    queued = sum(1 for r in sp["trace"] if r["result"] == "queued")
    _para(c, 40, y, f"Without bulkheads, one shared pool of {sp['limit']} + queue {sp['queue']}: calls to C take "
                    f"{runs} permits and {queued} queue places, and the next call to A is {sp['a_call_result']}.",
          830, 15, step=21)


def _sizing_panel(c: Canvas) -> None:
    s = _g("sizing")
    zone(c, 910, 140, 1780, 720, "2. Sizing a pool: Little's law, then Erlang B (sizing.json)", "amber")
    _para(c, 930, 176, "10 erlangs offered (500 calls/s x 20 ms, so Little's law says 10 in flight on average). "
                       "Share of calls rejected for each pool size:", 830, 15, step=21)
    rows = s["erlang_b_check_10_erlangs"]
    y = 236
    for r in rows:
        c.text(930, y + 9, f"{r['slots']} slots", 15)
        w1, w2 = 14 * r["erlang_b_pct"], 14 * r["simulated_pct"]
        _bar(c, 1020, y, w1, 17, "amber", f"Erlang B {r['erlang_b_pct']:.3f}%", 13)
        _bar(c, 1020, y + 19, w2, 17, "blue", f"simulated {r['simulated_pct']:.3f}%", 13)
        c.text(1660, y + 9, f"L = {r['mean_in_flight']:.2f}", 14, color=QUIET)
        y += 48
    y += 6
    d = {x["dep"]: x for x in s["deps"]}
    fl = s["fixed_limits"]
    y = _para(c, 930, y, f"Per worker at {s['planned_peak_factor']:.0f}x the normal rate and at most "
                         f"{100 * s['planned_blocking']:.1f}% rejected: A {d['A']['erlangs_planned_peak']} erlangs -> "
                         f"{fl['A']} slots, B {d['B']['erlangs_planned_peak']} -> {fl['B']}, C "
                         f"{d['C']['erlangs_planned_peak']} -> {fl['C']}.", 830, 15, step=21)
    pl = s["pooling_0_1pct"]
    y += 6
    c.text(930, y, "The price of isolation (same 0.1% target):", 15, bold=True)
    y += 28
    _bar(c, 930, y, 6 * pl["one_pool_40_erlangs"], 22, "green", f"one shared pool, 40 erlangs: {pl['one_pool_40_erlangs']} slots", 14)
    _bar(c, 930, y + 30, 6 * pl["four_pools_10_erlangs_each"], 22, "red",
         f"four pools of 10 erlangs: {pl['four_pools_10_erlangs_each']} slots", 14)


LIMITER_KIND = {"fixed 12": "teal", "fixed 100": "gray", "aimd, timeouts only": "amber",
                "aimd, slow above 30 ms": "purple", "gradient": "green",
                "gradient, long average at full speed": "red"}


def _limiter_panel(c: Canvas) -> None:
    a = _g("adaptive")
    dep = a["dependency"]
    zone(c, 20, 740, 890, 1300, "3. Fixed versus adaptive limits (adaptive.json)", "green")
    _para(c, 40, 776, f"One dependency: {dep['servers']} servers, {dep['mean_ms']:.0f} ms calls (capacity "
                      f"{dep['capacity_per_s']:,}/s). Limit every 100 ms:", 830, 15, step=21)
    bounds = []
    t = 0
    for ph in a["phases"]:
        bounds.append((t, t + ph["ms"], ph["name"]))
        t += ph["ms"]
    px = _chart(c, 90, 840, 860, 1060, t / 1000, 200, [0, 2, 4, 6, 8, 10], [0, 50, 100, 150, 200],
                lambda v: f"{v:.0f} s", lambda v: f"{v:.0f}", shade=(bounds[1][0] / 1000, bounds[2][1] / 1000))
    for lo, hi, name in bounds:
        x = px((lo + hi) / 2000, 0)[0]
        c.text(x, 820, name, 13, color=QUIET, anchor="m")
    for l in a["limiters"]:
        pts = [px(i / 10, v) for i, v in enumerate(l["limit_every_100ms"])]
        c.line(pts, PAL[LIMITER_KIND[l["limiter"]]][0], 2.6)
    y = 1094
    c.text(40, y, "limiter", 14, bold=True)
    c.text(400, y, "overload: p50", 14, bold=True, anchor="r")
    c.text(530, y, "mean limit", 14, bold=True, anchor="r")
    c.text(640, y, "ok", 14, bold=True, anchor="r")
    c.text(860, y, "half servers: p50", 14, bold=True, anchor="r")
    for l in a["limiters"]:
        y += 25
        ov, hs = l["phases"][1], l["phases"][2]
        stroke, _ = PAL[LIMITER_KIND[l["limiter"]]]
        c.line([(40, y + 9), (62, y + 9)], stroke, 4)
        c.text(70, y, l["limiter"].replace("gradient, long average at full speed", "gradient, library long average"), 14)
        c.text(400, y, f"{ov['p50_us'] / 1000:.1f} ms", 14, anchor="r")
        c.text(530, y, f"{ov['mean_limit']:.0f}", 14, anchor="r")
        c.text(640, y, f"{ov['ok_pct']:.0f}%", 14, anchor="r")
        c.text(860, y, f"{hs['p50_us'] / 1000:.1f} ms", 14, anchor="r")


def _shuffle_panel(c: Canvas) -> None:
    s = _g("shuffle")
    zone(c, 910, 740, 1780, 1300, "4. Shuffle shards: overlap math and a poisoned tenant (shuffle.json)", "purple")
    _para(c, 930, 776, "Another tenant gets exactly the same shard with probability 1 / C(n, k); "
                       "it shares at least one worker with probability 1 - C(n-k, k) / C(n, k).", 830, 15, step=21)
    y = 830
    for x, h in [(930, "workers n"), (1040, "shard k"), (1140, "shards C(n, k)"), (1450, "same shard"),
                 (1610, "any overlap")]:
        c.text(x, y, h, 14, bold=True)
    for o in s["overlap_math"]:
        y += 25
        c.text(1000, y, str(o["workers"]), 14, anchor="r")
        c.text(1090, y, str(o["shard"]), 14, anchor="r")
        c.text(1290, y, f"{int(o['combinations']):,}", 14, anchor="r")
        c.text(1530, y, o["p_full_overlap"], 14, anchor="r", mono=True)
        c.text(1700, y, f"{o['p_any_overlap_pct']}%", 14, anchor="r")
    p = s["poison_tenant_on_8_workers"]
    y += 44
    c.text(930, y, f"A poisoned request from {p['culprit']} crashes the workers it reaches. Of the 99 other tenants:",
           15, bold=True)
    y += 30
    for lay in p["layouts"]:
        name = lay["layout"]
        c.text(930, y + 4, name, 14)
        _bar(c, 1140, y, 3.2 * lay["all_workers_lost"], 22, "red", f"{lay['all_workers_lost']} lose everything", 13)
        if lay["some_workers_lost"]:
            _bar(c, 1140, y + 25, 3.2 * lay["some_workers_lost"], 16, "amber",
                 f"{lay['some_workers_lost']} lose 1 of 2 workers", 13)
            y += 22
        y += 36
    e = p["expected_all_lost"]
    _para(c, 930, y + 2, f"Expected: 99 / 4 = {e['cells']} for cells, 99 / 28 = {e['shuffle']} for shards of 2 of 8. "
                         f"With 100 workers and shards of 5, none of 10,000 tenants shares tenant-0's shard.",
          830, 14, step=20)


def algorithms() -> Canvas:
    c = Canvas(1400, "Bulkhead: pools, sizing, adaptive limits, shuffle shards",
               "Every number is read from patterns/bulkhead/tests/regression/golden/ (scripted calls and a "
               "virtual clock, no randomness at run time).")
    _semaphore_panel(c)
    _sizing_panel(c)
    _limiter_panel(c)
    _shuffle_panel(c)
    legend(c, [("green", "admitted / gradient"), ("amber", "queued / Erlang B / AIMD"), ("blue", "simulated"),
               ("red", "rejected / lost"), ("purple", "AIMD on latency"), ("gray", "fixed 100 / dropped"),
               ("teal", "fixed 12")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
CONFIG_KIND = {"no bulkhead": "red", "fixed per dependency": "amber", "adaptive (gradient)": "blue",
               "adaptive + shuffle shards": "green"}


def _timeline_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    zone(c, 20, 140, 1100, 700, "1. Healthy-path success per second, 8 workers, 100 tenants (loadtest.json)", "blue")
    lo, hi = w["slow_window_ms"]
    _para(c, 40, 176, f"From {lo // 1000} s to {hi // 1000} s dependency {w['slow_dep']} slows to "
                      f"{w['slow_mean_ms']:.0f} ms and tenant {w['noisy_tenant']} adds {w['noisy_rate']:.0f} calls/s "
                      f"(the others send {w['tenant_rate']:.0f} each). Healthy path = the 99 other tenants' calls to A and B.",
          1040, 15, step=21)
    px = _chart(c, 100, 250, 1070, 640, w["duration_ms"] / 1000, 100, list(range(0, 21, 2)), [0, 25, 50, 75, 100],
                lambda v: f"{v:.0f} s", lambda v: f"{v:.0f}%", shade=(lo / 1000, hi / 1000),
                shade_label="C slow + noisy tenant")
    for cfg in lt["configs"]:
        pts = [px(i + 0.5, v) for i, v in enumerate(cfg["healthy_success_by_second"])]
        c.line(pts, PAL[CONFIG_KIND[cfg["name"]]][0], 3.2)
        for p in pts:
            c.circle(p[0], p[1], 3.5, PAL[CONFIG_KIND[cfg["name"]]][0])


def _mean(xs):
    return sum(xs) / len(xs)


def _during(cfg, w):
    """Mean success of the calls to C in the seconds in which C is slow."""
    lo, hi = (ms // 1000 for ms in w["slow_window_ms"])
    return _mean(cfg["slow_dep_success_by_second"][lo:hi])


def _after(cfg, w):
    """The same for the seconds after the slowdown."""
    return _mean(cfg["slow_dep_success_by_second"][w["slow_window_ms"][1] // 1000:])


def _table_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    zone(c, 1120, 140, 1780, 700, "2. The whole 20 s run", "blue")
    y = 180
    for cfg in lt["configs"]:
        stroke, _ = PAL[CONFIG_KIND[cfg["name"]]]
        c.line([(1140, y + 11), (1170, y + 11)], stroke, 5)
        c.text(1180, y, cfg["name"], 17, bold=True)
        y += 28
        c.text(1180, y, f"healthy {cfg['healthy_success_pct']:.2f}%   p50/p95/p99 {cfg['p50_us'] / 1000:.0f} / "
                        f"{cfg['p95_us'] / 1000:.0f} / {cfg['p99_us'] / 1000:.0f} ms", 15, color=QUIET)
        y += 23
        c.text(1180, y, f"rejected {cfg['rejected']:,}   timeouts {cfg['timeouts']:,}   "
                        f"tenants affected {cfg['tenants_affected']}", 15, color=QUIET)
        y += 23
        c.text(1180, y, f"calls to C that succeed: {cfg['slow_dep_success_pct']:.1f}% "
                        f"({_during(cfg, w):.0f}% while C is slow, {_after(cfg, w):.0f}% after)", 15, color=QUIET)
        y += 44
    _para(c, 1140, y - 8, "Rejecting is the point: a refused call costs microseconds and can be retried on another "
                          "worker; a queued one waits out the 1 s deadline.", 620, 15, step=21)


def _tenant_panel(c: Canvas) -> None:
    t = _g("tenants")
    zone(c, 20, 720, 890, 1160, "3. A per-tenant cap on top (tenants.json)", "purple")
    op = t["one_pool"]
    _para(c, 40, 756, f"Cap = max(1, floor(share x limit)): share {op['share']} of a pool of {op['limit']} is "
                      f"{op['cap']} permits per tenant; the noisy tenant's 5th call gets 429 while t1, t2, t3 still run.",
          830, 15, step=21)
    y = 830
    c.text(40, y, "Same load test:", 15, bold=True)
    c.text(180, y, "(affected: green 0, amber few, red all)", 14, color=QUIET)
    c.text(560, y, "healthy", 15, bold=True, anchor="r")
    c.text(700, y, "noisy tenant", 15, bold=True, anchor="r")
    c.text(860, y, "affected", 15, bold=True, anchor="r")
    for r in t["load_test_workload"]:
        y += 52
        kind = "green" if r["tenants_affected"] == 0 else ("amber" if r["tenants_affected"] < 50 else "red")
        name = r["name"].replace("adaptive + ", "+ ").replace("adaptive (gradient)", "adaptive")
        chip(c, 40, y - 6, name, kind, size=14, h=30, pad=10)
        c.text(560, y, f"{r['healthy_success_pct']:.2f}%", 15, anchor="r")
        c.text(700, y, f"{r['noisy_success_pct']:.2f}%", 15, anchor="r")
        c.text(860, y, str(r["tenants_affected"]), 15, anchor="r")
    _para(c, 40, y + 56, "The cap makes the noisy tenant pay for its own load: it gets less, everyone else gets "
                         "everything. Shards limit who shares a worker; the cap limits what one tenant takes from it.",
          830, 15, step=21)


def _fleet_panel(c: Canvas) -> None:
    sh = _g("shuffle")["directory"]
    co = _g("consistency")
    zone(c, 910, 720, 1780, 1160, "4. Cells, rebalancing and one shared limit", "teal")
    y = 760
    c.text(930, y, "Tenants per cell (shuffle.json, directory):", 15, bold=True)
    rows = [("before", sh["load_before"]), ("add a cell", sh["load_after_add"]),
            (f"rebalance ({sh['moves_to_rebalance']} moves)", sh["load_after_rebalance"])]
    for name, load in rows:
        y += 34
        c.text(930, y + 3, name, 14)
        x = 1130
        for n in load:
            _bar(c, x, y, 3 * n + 3, 22, "teal" if n else "gray")
            c.text(x + 3 * n + 10, y + 3, str(n), 13, color=QUIET)
            x += 3 * 25 + 45
    y += 40
    y = _para(c, 930, y, f"A directory moves only the tenants it chooses ({sh['moves_to_rebalance']} of 100); "
                         f"hash mod 4 -> 5 would move {sh['hash_mod_moves_4_to_5']}. Quarantine sends "
                         f"{sh['quarantine']['tenant']} to its own cell {sh['quarantine']['to_cell']}.", 830, 15, step=21)
    y += 12
    c.text(930, y, "One limit of 40 across gateway instances (consistency.json):", 15, bold=True)
    cas, rw, loc = co["compare_and_set"], co["read_then_write"], co["local_limits"]
    y += 32
    _bar(c, 930, y, 6 * cas["granted"], 22, "green", f"compare-and-set: {cas['granted']} granted of {cas['attempts']}, "
                                                    f"{cas['round_trips']} round trips", 13)
    y += 30
    _bar(c, 930, y, 6 * rw["calls_running"], 22, "red", f"read-then-write: {rw['calls_running']} running, store says "
                                                       f"{rw['store_says']}", 13)
    y += 30
    _bar(c, 930, y, 6 * loc["after_scale_out_to_8_with_stale_count"] / 2, 22, "amber",
         f"local {loc['per_instance_for_4']} each, scaled 4 -> 8 before config: "
         f"{loc['after_scale_out_to_8_with_stale_count']} (bar at half scale)", 13)


def scaling() -> Canvas:
    c = Canvas(1240, "Bulkhead at scale: one slow dependency, one noisy tenant, 8 workers",
               "Virtual clock, seed 42, the same 70,085 calls for every configuration. Numbers from "
               "patterns/bulkhead/tests/regression/golden/.")
    _timeline_panel(c)
    _table_panel(c)
    _tenant_panel(c)
    _fleet_panel(c)
    legend(c, [("red", "no bulkhead / lost"), ("amber", "fixed per dependency"), ("blue", "adaptive (gradient)"),
               ("green", "adaptive + shuffle shards"), ("teal", "cells"), ("purple", "tenant cap"),
               ("gray", "empty cell")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
