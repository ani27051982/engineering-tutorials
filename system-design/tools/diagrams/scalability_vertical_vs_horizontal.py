"""Diagrams of system-design/scalability/vertical-vs-horizontal (Python): architecture, algorithms, scaling.

Every number drawn in the images is read from
scalability/vertical-vs-horizontal/tests/regression/golden/*.json, so the
images show what the lesson code produced: the measured core curves and
their USL fits, the cache hit rate per node, the 4 to 5 node rebalance, the
stale-read table, the virtual-clock ramps, the crash runs, the cost plans and
the availability table. The curves between the measured points are the
fitted USL formula, computed here from the fitted sigma and kappa.

Author: Animesh Kumar Dubey
"""

from render_diagrams import (EDGE, INK, PAL, QUIET, Canvas, box, chip, cross, golden, legend, line_height,
                             text_width, wrap, zone)

PATTERN = "scalability/vertical-vs-horizontal"

GRID = (226, 230, 236)


def _g(name):
    return golden(PATTERN, name + ".json")


def _n(v) -> str:
    return f"{v:,.0f}"


def _usd(v) -> str:
    return f"${v:,.0f}"


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22, bold=False):
    for line in wrap(s, size, width, bold):
        c.text(x, y, line, size, color=color, bold=bold)
        y += step
    return y


def _usl(n, fit):
    return fit["lam"] * n / (1 + fit["sigma"] * (n - 1) + fit["kappa"] * n * (n - 1))


def _chart(c: Canvas, x0, y0, x1, y1, xmax, ymax, xticks, yticks, xfmt, yfmt, xmin=0.0):
    """Axes, grid and tick labels; returns a function mapping data to pixels."""
    def px(x, y):
        return (x0 + (x1 - x0) * (x - xmin) / (xmax - xmin), y1 - (y1 - y0) * y / ymax)

    for v in yticks:
        _, y = px(xmin, v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(13) / 2, yfmt(v), 13, color=QUIET, anchor="r")
    for v in xticks:
        x, _ = px(v, 0)
        c.text(x, y1 + 8, xfmt(v), 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)
    return px


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=15, color=QUIET):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=color)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    knees = {r["name"][:2]: r for r in _g("load_simulation")["ramps"]}
    c = Canvas(1256, "Vertical vs horizontal scaling: one product catalogue, two ways to grow",
               "scalability/vertical-vs-horizontal/ (Python, standard library). Left: one bigger box. Right: more "
               "small boxes behind a load balancer. Knees from the load test.")
    cl = box(c, 740, 128, 1060, 222, "Clients", ["GET /products/{id}: 90%", "POST /orders: 10%"], "gray",
             title_size=20, line_size=16)

    # -- scale up ------------------------------------------------------------
    zone(c, 30, 260, 870, 930, "Scale up (vertical): make the one box bigger", "blue")
    zone(c, 60, 310, 840, 700, "One app box: 16 to 64 cores, one process, shared memory", "blue", size=17)
    hd = box(c, 90, 360, 810, 450, "HTTP handler", ["request id, JSON log line, GET /metrics"], "blue",
             title_size=19, line_size=16)
    cat = box(c, 90, 520, 470, 680, "Catalog: striped locks",
              ["64 stripes; an order takes the ones it", "needs in sorted order. One global lock", "instead stops scaling at about 8 cores",
               "and then gets slower (the USL kappa)"], "blue", title_size=19, line_size=16)
    ca = box(c, 620, 520, 810, 680, "Node cache", ["LRU + TTL,", "one copy of every", "hot product"], "teal",
             title_size=19, line_size=16)
    db = box(c, 90, 790, 470, 900, "Database primary", ["every write, every cache miss;", "reads are always current"],
             "amber", title_size=19, line_size=16)
    sb = box(c, 530, 790, 810, 900, "Standby box", ["takes over in seconds,", "with a cold cache"], "gray",
             title_size=19, line_size=16)
    c.arrow([(cl.x0, cl.cy), (700, cl.cy), (700, hd.y0)])
    c.text(688, 200, "one address", 17, color=QUIET, anchor="r")
    c.arrow([(cat.cx, hd.y1), (cat.cx, cat.y0)])
    c.text(cat.cx + 14, 475, "reads and orders", 17, color=QUIET)
    c.arrow([(cat.x1, cat.cy), (ca.x0, ca.cy)])
    c.text_c(545, cat.cy - 38, "look up, fill,", 16, color=QUIET)
    c.text_c(545, cat.cy - 17, "invalidate", 16, color=QUIET)
    c.arrow([(cat.cx, cat.y1), (cat.cx, db.y0)])
    c.text(cat.cx + 14, 735, "cache misses, orders", 17, color=QUIET)
    c.arrow([(sb.cx, 700), (sb.cx, sb.y0)], dash=True)
    c.text(sb.cx + 14, 735, "failover", 17, color=QUIET)

    # -- scale out -----------------------------------------------------------
    zone(c, 930, 260, 1770, 930, "Scale out (horizontal): add more small boxes", "green")
    lb = box(c, 960, 310, 1748, 410, "Load balancer", ["routes by product id (consistent hash), so each",
                                                       "product is cached on one node; pulls a dead node"],
             "purple", title_size=19, line_size=16)
    nodes = [box(c, 960 + i * 202, 470, 1142 + i * 202, 570, label, ["4 cores,", "own cache"], "green", title_size=18,
                 line_size=16) for i, label in enumerate(["node 1", "node 2", "node 3", "node N"])]
    zone(c, 950, 645, 1758, 912, "", "amber")
    c.text(975, 880, "Database: shards by product id, each a primary + replicas", 17, bold=True,
           color=PAL["amber"][0])
    shards = [box(c, nb.cx - 70, 675, nb.cx + 70, 775, f"Shard {i // 2 + 1}", ["replica", "cache misses"] if i % 2 else ["primary", "orders"],
                  "amber", title_size=17, line_size=16) for i, nb in enumerate(nodes)]
    _para(c, 975, 788, "One call per node is drawn; every node uses every shard. Replicas lag 50 to 200 ms: a read "
                       "right after a write can be stale unless it carries the write's LSN. An order for products "
                       "on two shards costs a coordinated write.", 765, 16, step=22)
    c.arrow([(cl.x1, cl.cy), (1560, cl.cy), (1560, lb.y0)])
    c.text(1548, 200, "the same two endpoints", 17, color=QUIET, anchor="r")
    for i, (nb, sh) in enumerate(zip(nodes, shards)):
        c.arrow([(nb.cx, lb.y1), (nb.cx, nb.y0)])
        c.arrow([(nb.cx, nb.y1), (nb.cx, sh.y0)])
        c.text(nb.cx + 12, 600, "miss" if i % 2 else "order", 17, color=QUIET)
    for p, r in (shards[:2], shards[2:]):
        c.arrow([(p.x1, p.cy), (r.x0, r.cy)], dash=True)

    # -- what the load test measured -----------------------------------------
    zone(c, 30, 980, 1770, 1140, "Six setups in the load test: the knee and the price (load_simulation.json)", "gray")
    c.arrow([(845, 980), (845, 930)], color=PAL["purple"][0], dash=True)
    c.arrow([(955, 980), (955, 930)], color=PAL["purple"][0], dash=True)
    for i, (key, kind) in enumerate((("V1", "red"), ("V2", "blue"), ("V3", "blue"), ("H1", "red"), ("H2", "green"), ("H3", "green"))):
        r = knees[key]
        s = r["setup"]
        x, y = (55, 1024 + i * 36) if i < 3 else (930, 1024 + (i - 3) * 36)
        if i < 3:
            what, note = f"{r['cores']} cores, {s['stripes']} lock{'s' if s['stripes'] > 1 else ''}", " with standby"
        else:
            what = f"{s['app_nodes']} x {s['app_cores']} cores, " + {"H1": "round robin, 1 primary", "H2": "hash, 2 replicas", "H3": "hash, 4 shards"}[key]
            note = ""
        chip(c, x, y, f"{key}: {what}", kind, size=16, h=30)
        c.text(x + (290 if i < 3 else 400), y + 5, f"knee {_n(r['knee_per_s'])}/s, {_usd(r['usd_per_month'])}/month{note}", 16)
    legend(c, [("gray", "clients, standby, results"), ("blue", "one box (scale up)"), ("green", "many boxes (scale out)"), ("purple", "routing"),
               ("teal", "node cache"), ("amber", "database"), ("red", "naive first setup"), ("arrow", "request"),
               ("dash", "replication, failover"), ("dash-purple", "measured result of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _cores_panel(c: Canvas, v: dict) -> None:
    zone(c, 30, 130, 880, 690, "1. More cores: measured throughput and the USL fit", "blue")
    px = _chart(c, 120, 190, 640, 590, 32, 30_000, [1, 4, 8, 16, 24, 32], [0, 10_000, 20_000, 30_000],
                lambda x: str(x), lambda y: f"{y // 1000:.0f}k/s")
    c.text(380, 622, "cores", 14, color=QUIET, anchor="m")
    curves = v["curves"]
    styles = [("striped_64", "blue"), ("striped_64_flash_sale", "amber"), ("global_lock", "red")]
    for key, kind in styles:
        cur = curves[key]
        pts = [px(n / 4, _usl(n / 4, cur["usl"])) for n in range(4, 129)]
        c.line(pts, PAL[kind][0], 3)
        for r in cur["rows"]:
            x, y = px(r["cores"], r["throughput_per_s"])
            c.circle(x, y, 6, PAL[kind][1], PAL[kind][0], 2.5)
    g = curves["global_lock"]
    c.line([px(n / 4, _usl(n / 4, g["amdahl"])) for n in range(4, 129)], PAL["red"][0], 2, dash=True)
    s, f = curves["striped_64"], curves["striped_64_flash_sale"]
    last = {k: curves[k]["rows"][-1]["throughput_per_s"] for k, _ in styles}
    best_g = max(g["rows"], key=lambda r: r["throughput_per_s"])
    x = 660
    c.text(x, 180, "64 striped locks", 16, bold=True, color=PAL["blue"][0])
    y = _para(c, x, 204, f"{_n(last['striped_64'])}/s at 32 cores; sigma {s['usl']['sigma']:.4f}, kappa "
                         f"{s['usl']['kappa']:g}: no peak up to 32", 200, 15, step=20)
    c.text(x, y + 10, "flash sale", 16, bold=True, color=PAL["amber"][0])
    y = _para(c, x, y + 34, f"30% of all requests on one product: peak {_n(f['rows'][-2]['throughput_per_s'])}/s at 16, "
                            f"{_n(last['striped_64_flash_sale'])}/s at 32", 200, 15, step=20)
    c.text(x, y + 10, "1 global lock", 16, bold=True, color=PAL["red"][0])
    _para(c, x, y + 34, f"peak {_n(best_g['throughput_per_s'])}/s at {best_g['cores']} cores, "
                        f"{_n(last['global_lock'])}/s at 32. USL peak at {g['usl']['peak_n']:.1f} cores "
                        f"(kappa {g['usl']['kappa']:.4f}, R2 {g['usl']['r2']:.2f}). Amdahl (dashed) "
                        f"fits R2 {g['amdahl']['r2']:.2f} and never turns down.", 200, 15, step=20)
    c.text(60, 650, "Dots: measured on the simulated box. Lines: X(N) = lambda N / (1 + sigma (N - 1) + kappa N (N - 1)).",
           15, color=QUIET)


def _cache_panel(c: Canvas, h: dict) -> None:
    zone(c, 920, 130, 1770, 690, "2. More boxes: cache hit rate per node (10,000 items each)", "green")
    px = _chart(c, 1010, 190, 1500, 590, 16, 0.6, [1, 2, 4, 8, 16], [0, 0.2, 0.4, 0.6], lambda x: str(x),
                lambda y: f"{y:.0%}")
    c.text(1255, 622, "app nodes", 14, color=QUIET, anchor="m")
    walks = h["cache_walks"]
    for routing, kind in (("round_robin", "red"), ("consistent_hash", "green")):
        rows = [r for r in walks if r["routing"] == routing or r["nodes"] == 1]
        pts = [px(r["nodes"], r["hit_rate"]) for r in rows]
        c.line(pts, PAL[kind][0], 3)
        for p in pts:
            c.circle(p[0], p[1], 6, PAL[kind][1], PAL[kind][0], 2.5)
    rr = {r["nodes"]: r for r in walks if r["routing"] == "round_robin"}
    ch = {r["nodes"]: r for r in walks if r["routing"] == "consistent_hash"}
    one = h["one_box_same_total_memory"]
    x = 1520
    c.text(x, 180, "hash routing", 16, bold=True, color=PAL["green"][0])
    y = _para(c, x, 204, f"{ch[16]['hit_rate']:.1%} at 16 nodes; 1 invalidation per write; "
                         f"{_n(ch[16]['distinct_products_cached'])} products cached", 230, 15, step=20)
    c.text(x, y + 10, "round robin", 16, bold=True, color=PAL["red"][0])
    y = _para(c, x, y + 34, f"{rr[1]['hit_rate']:.1%} at 1 node, {rr[16]['hit_rate']:.1%} at 16: every node "
                            f"caches the same hot set; {rr[16]['invalidations_per_write']:.0f} invalidations per "
                            f"write; database reads per 1k requests {rr[1]['db_reads_per_1k_requests']:.0f} to "
                            f"{rr[16]['db_reads_per_1k_requests']:.0f}", 230, 15, step=20)
    _para(c, x, y + 14, f"One box with 8x the memory: {one['hit_rate']:.1%}, the same as 8 hash-routed nodes.",
          230, 15, step=20)
    c.text(950, 650, "Measured by replaying the same Zipf stream through the real routers and LRU caches.", 15,
           color=QUIET)


def _rebalance_panel(c: Canvas, p: dict) -> None:
    zone(c, 30, 720, 880, 1170, "3. Adding a fifth node: share of keys that move", "purple")
    x0, x1 = 360, 660
    top, step = 800, 56
    for v in (0, 0.2, 0.4, 0.6, 0.8):
        x = x0 + (x1 - x0) * v / 0.8
        c.line([(x, top - 8), (x, top + 5 * step - 14)], GRID, 1.2)
        c.text(x, top + 5 * step - 6, f"{v:.0%}", 13, color=QUIET, anchor="m")
    ideal = x0 + (x1 - x0) * 0.2 / 0.8
    c.line([(ideal, top - 12), (ideal, top + 5 * step - 14)], PAL["purple"][0], 2, dash=True)
    c.text(ideal, top - 32, "ideal 20%", 14, color=PAL["purple"][0], anchor="m")
    for i, r in enumerate(p["rebalance_4_to_5"]):
        y = top + i * step
        kind = "red" if r["moved_share"] > 0.5 else ("amber" if r["max_over_mean_after"] > 1.5 else "green")
        c.text(x0 - 12, y + 4, r["scheme"], 15, anchor="r")
        w = (x1 - x0) * r["moved_share"] / 0.8
        _bar(c, x0, y, w, 26, kind)
        c.text(x0 + max(w, 3) + 10, y + (26 - line_height(14)) / 2,
               f"{r['moved_share']:.1%}, busiest {r['max_over_mean_after']:.2f}x", 14, color=QUIET, bg=(248, 250, 252))
    hot = p["hot_product"]
    _para(c, 60, 1100, f"Fixed slots move {p['slots_moved']} of 1,024 slots, {list(p['slots_moved_from'].values())[0]} "
                       f"from each old node. A flash sale (30% of orders on one product) makes its shard "
                       f"{hot['flash_sale_busiest_over_mean']:.2f}x the mean; splitting its stock into 5 buckets on "
                       f"5 shards brings it to {hot['stock_split_in_5_buckets_busiest_over_mean']:.2f}x.", 790, 15,
          step=20)


def _consistency_panel(c: Canvas, k: dict) -> None:
    zone(c, 920, 720, 1770, 1170, "4. Reads from replicas (50 and 200 ms behind): stale reads", "amber")
    rows = {}
    for r in k["read_after_write"]:
        rows.setdefault(r["policy"], {})[r["read_after_ms"]] = r
    cols = [10.0, 100.0, 300.0]
    x_name, xs = 960, [1290, 1400, 1510, 1660]
    y = 780
    c.text(x_name, y, "read policy, read after the write", 15, bold=True)
    for x, d in zip(xs, cols):
        c.text(x, y, f"{d:.0f} ms", 15, bold=True, anchor="m")
    c.text(xs[3], y, "on primary (10 ms)", 15, bold=True, anchor="m")
    names = {"primary": "primary (one box: always this)", "eventual": "eventual (any replica)",
             "read_your_writes": "read your writes (LSN token)", "monotonic": "monotonic (sticky replica)"}
    for policy, label in names.items():
        y += 36
        c.text(x_name, y, label, 15)
        for x, d in zip(xs, cols):
            share = rows[policy][d]["stale_share"]
            color = PAL["red"][0] if share > 0 else PAL["green"][0]
            c.text(x, y, f"{share:.0%}", 15, color=color, anchor="m", bold=share > 0)
        c.text(xs[3], y, f"{rows[policy][10.0]['reads_on_primary_share']:.0%}", 15, anchor="m", color=QUIET)
    mono = k["monotonic_reads"]
    fail = {r["replica_lag_ms"]: r["acknowledged_writes_lost"] for r in k["failover"]}
    lost = {(r["nodes"], r["stripes"], r["conditional_writes"]): r for r in k["lost_update"]}
    none, one, two, cond = (lost[c] for c in ((1, 0, False), (1, 64, False), (2, 64, False), (2, 64, True)))
    y = _para(c, 950, y + 50, f"Time going backwards (new price, then the old one, 20 ms apart) in 1,000 sessions: "
                              f"eventual {mono['eventual']}, monotonic {mono['monotonic']}, primary {mono['primary']}.",
              790, 15, step=20)
    y = _para(c, 950, y + 8, f"Promoting a replica that is 50 ms or 200 ms behind at 1,000 writes/s loses "
                             f"{fail[50.0]} or {fail[200.0]} acknowledged writes.", 790, 15, step=20)
    _para(c, 950, y + 8, f"Two orders for 2 of the last 3 units. One node: no lock {none['orders_accepted']} accepted "
                         f"({none['oversold_units']} unit oversold), 1 or 64 stripes {one['orders_accepted']}. Two nodes, "
                         f"each with its own stripes: {two['orders_accepted']} accepted ({two['oversold_units']} oversold); with a "
                         f"conditional write on the primary {cond['orders_accepted']}.", 790, 15, step=20)


def algorithms() -> Canvas:
    c = Canvas(1250, "How it works: where each way of scaling stops",
               "Numbers from scalability/vertical-vs-horizontal/tests/regression/golden/ (deterministic: fixed seeds, "
               "virtual clocks).")
    _cores_panel(c, _g("vertical_scaling"))
    _cache_panel(c, _g("horizontal_scaling"))
    _rebalance_panel(c, _g("partitioning"))
    _consistency_panel(c, _g("consistency"))
    legend(c, [("blue", "striped locks"), ("red", "global lock, round robin, mod N"), ("green", "hash routing"),
               ("amber", "hot product, imbalance"), ("purple", "ideal share")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _knee_panel(c: Canvas, sim: dict) -> None:
    zone(c, 30, 130, 880, 650, "1. Ramp until it breaks: the knee (p99 at most 25 ms, under 1% errors)", "blue",
         size=17)
    x0, x1 = 120, 560
    top = 200
    for v in (0, 20_000, 40_000, 60_000):
        x = x0 + (x1 - x0) * v / 60_000
        c.line([(x, top - 10), (x, top + 6 * 64 - 18)], GRID, 1.2)
        c.text(x, top + 6 * 64 - 10, f"{v // 1000}k/s", 13, color=QUIET, anchor="m")
    for i, r in enumerate(sim["ramps"]):
        y = top + i * 64
        key = r["name"][:2]
        kind = "red" if key in ("V1", "H1") else ("blue" if key[0] == "V" else "green")
        c.text(x0 - 12, y + 6, key, 16, bold=True, anchor="r")
        _bar(c, x0, y, (x1 - x0) * r["knee_per_s"] / 60_000, 30, kind, f"{_n(r['knee_per_s'])}/s", 15, INK)
        tail = (f"{r['cores']} cores, {_usd(r['usd_per_month'])}/mo, {_usd(r['usd_per_month_per_1k_rps'])} per 1k/s; "
                f"then {r['bottleneck_past_knee']} saturates")
        c.text(x0, y + 36, tail, 13, color=QUIET)
    _para(c, 600, 200, "V1, V2, V3: one box (16, 16 and 64 cores) with a standby. H1, H2, H3: 8 or 16 boxes of 4 "
                       "cores. Names in full in the README.", 260, 15, step=20)
    past = [r["past_knee"]["latency_ms"]["p99"] for r in sim["ramps"]]
    _para(c, 600, 330, f"One step past the knee p99 is {min(past):.0f} to {max(past):.0f} ms; with more load it climbs "
                       "to the 250 ms client deadline.", 260, 15, step=20)
    _para(c, 600, 440, "V3 is an upper bound: its 64 cores come from a curve measured up to 32 cores (README, "
                       "example 1).", 260, 15, step=20)


def _failure_panel(c: Canvas, sim: dict) -> None:
    f = sim["failures"]
    knee = {r["name"]: r["knee_per_s"] for r in sim["ramps"]}
    share = [f"{f[side]['rate_per_s'] / knee[f[side]['setup']]:.0%}" for side in ("vertical", "horizontal")]
    zone(c, 920, 130, 1770, 650, f"2. A crash 1 s into a 4 s run, at {share[0]} and {share[1]} of the knee", "red",
         size=17)
    xs = [1190, 1330, 1470, 1610]
    for i, x in enumerate(xs):
        c.text(x + 60, 190, f"second {i + 1}", 14, bold=True, anchor="m")
    for row, (side, title, note) in enumerate((("vertical", "one big box", "standby after 2 s, cold cache"),
                                              ("horizontal", "1 of 8 boxes", "health check pulls it after 1 s"))):
        y = 230 + row * 190
        d = f[side]
        c.text(950, y + 8, title, 17, bold=True)
        c.text(950, y + 34, f"{_n(d['rate_per_s'])}/s offered", 14, color=QUIET)
        _para(c, 950, y + 58, note, 220, 14, step=19)
        for x, s in zip(xs, d["seconds"]):
            kind = "red" if s["error_rate"] > 0.05 else "green"
            stroke, fill = PAL[kind]
            c.rect(x, y, x + 120, y + 130, 8, fill, stroke, 2)
            e = s["error_rate"]
            c.text(x + 60, y + 10, "no errors" if e == 0 else (f"{e:.2%} errors" if e < 0.01 else f"{e:.0%} errors"),
                   14, bold=True, anchor="m")
            if s["throughput_per_s"] >= 0.05 * d["rate_per_s"]:
                c.text(x + 60, y + 36, f"p99 {s['latency_ms']['p99']:.1f} ms", 14, anchor="m")
                c.text(x + 60, y + 60, f"hit {s['cache_hit_rate']:.0%}", 14, anchor="m")
            else:
                c.text(x + 60, y + 36, f"{_n(s['throughput_per_s'])} served", 14, anchor="m")
            if s["retried"]:
                c.text(x + 60, y + 86, f"{_n(s['retried'])}", 14, anchor="m")
                c.text(x + 60, y + 106, "retried", 13, color=QUIET, anchor="m")
    _para(c, 950, 610, "Hit = node cache hit rate. Retried = clients that retried once on the next node.", 800, 14,
          step=19)


def _cost_panel(c: Canvas, cost: dict) -> None:
    zone(c, 30, 680, 880, 1180, "3. Cost per month for the same load (illustrative prices)", "amber", size=17)
    plans = cost["plans"]
    px = _chart(c, 120, 750, 840, 1060, 4, 24_000, [], [0, 8_000, 16_000, 24_000], str,
                lambda y: f"${y // 1000:.0f}k")
    for i, p in enumerate(plans):
        cx = px(i + 0.5, 0)[0]
        c.text(cx, 1070, f"{_n(p['rps'])}/s", 14, bold=True, anchor="m")
        c.text(cx, 1092, f"picks {p['choice'].split(' ')[0]}", 13, color=QUIET, anchor="m")
        for j, (side, kind) in enumerate((("vertical", "blue"), ("horizontal", "green"))):
            plan = p[side]
            bx = cx - 62 + j * 66
            if not plan["possible"]:
                cross(c, bx + 28, 1040, 10, PAL["red"][0])
                c.text(bx + 28, 1006, "none", 13, color=PAL["red"][0], anchor="m")
                continue
            top = px(0, plan["usd_per_month"])[1]
            stroke, fill = PAL[kind]
            c.rect(bx, top, bx + 56, 1060, 4, fill, stroke, 1.8)
            usd = plan["usd_per_month"]
            c.text(bx + 28, top - 22, f"${usd / 1000:.1f}k" if usd >= 1000 else _usd(usd), 13, anchor="m")
    _para(c, 60, 1120, "Blue: one box + standby per tier. Green: N + 1 boxes of 4 vCPU, primary + standby, replicas, "
                       "load balancer. The 40k/s box is past the price cliff.", 800, 14, step=19)


def _cliff_panel(c: Canvas, cost: dict) -> None:
    zone(c, 920, 680, 1770, 1180, "4. The price cliff: dollars per vCPU-hour vs the smallest box", "purple",
         size=17)
    rows = cost["price_cliff"]
    top = 740
    for i, r in enumerate(rows):
        y = top + i * 34
        kind = "purple" if r["x_small_box_price"] > 1.0 else "gray"
        c.text(1110, y + 3, f"{r['box']} ({r['vcpus']} vCPU)", 14, anchor="r")
        _bar(c, 1125, y, 70 * r["x_small_box_price"], 24, kind, f"{r['x_small_box_price']:.2f}x", 14)
    _para(c, 1560, 740, "Flat up to 96 vCPU: a big box costs the same per core as many small ones.", 190, 14,
          step=19)
    _para(c, 1560, 860, "Past it only high-memory sizes are left, at 2 to 5 times the price per core.", 190, 14,
          step=19)


def _availability_panel(c: Canvas, cost: dict) -> None:
    zone(c, 30, 1210, 1770, 1530, "5. Availability: what one failure takes out (2 failures per box per year, "
                                  "illustrative)", "teal", size=17)
    xs = (60, 760, 900, 1090)
    y = 1260
    for x, h in zip(xs, ("setup", "nines", "down min/year", "one failure takes out")):
        c.text(x, y, h, 15, bold=True)
    for r in cost["availability"]:
        y += 38
        c.text(xs[0], y, r["setup"], 15)
        c.text(xs[1], y, f"{r['nines']:.2f}", 15, bold=True,
               color=PAL["green"][0] if r["nines"] >= 4 else PAL["red"][0])
        c.text(xs[2], y, f"{r['downtime_min_per_year']:,.1f}", 15)
        c.text(xs[3], y, r["failure_takes_out"], 15, color=QUIET)


def scaling() -> Canvas:
    sim = _g("load_simulation")
    cost = _g("cost_and_availability")
    c = Canvas(1630, "Running it at scale: knees, crashes, cost and availability",
               "Virtual-clock load test (400 ms per step, Poisson arrivals, 10% orders, Zipf products) and the cost "
               "model. Numbers from tests/regression/golden/.")
    _knee_panel(c, sim)
    _failure_panel(c, sim)
    _cost_panel(c, cost)
    _cliff_panel(c, cost)
    _availability_panel(c, cost)
    legend(c, [("blue", "one box (scale up)"), ("green", "many boxes (scale out), no errors"),
               ("red", "global lock, shared primary, errors"), ("gray", "flat rate"), ("purple", "price above it"),
               ("x-red", "no box is big enough")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
