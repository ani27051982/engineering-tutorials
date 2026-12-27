"""Third diagram of system-design/news-feed (Python): running the feed at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the news-feed lesson, next to the
architecture and algorithms images drawn by ``news-feed.py``. Every number is
read from news-feed/tests/regression/golden/load_simulation.json and
consistency_window.json, so ``make golden`` followed by a re-render keeps the
picture in step with the code.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, PAL, QUIET, Canvas, chip, golden, legend, line_height, zone

PATTERN = "news-feed"

GRID = (226, 232, 240)
STRATEGY_KIND = {"push": "blue", "pull": "purple", "hybrid": "teal"}


def _sim():
    return golden("news-feed", "load_simulation.json")


def _short(name: str) -> str:
    return name.split(" ")[0]


def _strategies_panel(c: Canvas) -> None:
    sim = _sim()
    rows, wl = sim["strategies"], sim["workload"]
    zone(c, 20, 140, 890, 660, "1. Push vs pull vs hybrid (load_simulation.json)", "blue")
    c.text(40, 176, f"{wl['users']:,} users, {wl['edges']:,} follows (power law, max {wl['max_followers']:,} "
                    f"followers), {wl['posts_per_s']:.0f} posts/s, {wl['reads_per_s']:.0f} reads/s", 16, color=QUIET)
    metrics = [
        ("cache writes/s", lambda r: r["cache_writes_per_s"], lambda v: f"{v:,}"),
        ("feed read p99", lambda r: r["read_latency_ms"]["p99"], lambda v: f"{v:.1f} ms"),
        ("freshness lag p99", lambda r: r["freshness_lag_ms"]["p99"], lambda v: f"{v:.1f} ms"),
        ("timeline memory", lambda r: r["timeline_memory_mb"], lambda v: f"{v:.2f} MB"),
        ("post store reads/s", lambda r: r["store_reads_per_s"], lambda v: f"{v:,}"),
    ]
    bx0, bx1 = 270, 740
    y = 206
    for label, get, fmt in metrics:
        c.text(40, y + 26, label, 16, bold=True)
        peak = max(get(r) for r in rows) or 1
        for i, r in enumerate(rows):
            kind = STRATEGY_KIND[_short(r["config"]["name"])]
            stroke, fill = PAL[kind]
            v = get(r)
            end = bx0 + (bx1 - bx0) * v / peak
            yy = y + i * 25
            if v:
                c.rect(bx0, yy, max(end, bx0 + 3), yy + 21, 3, fill, stroke, 1.6)
            else:
                c.line([(bx0, yy), (bx0, yy + 21)], stroke, 2)
            c.text(max(end, bx0) + 8, yy + 1, fmt(v), 14, color=QUIET)
        y += 80
    c.text(40, 640 - line_height(15), f"Bars per metric, in order push, pull, hybrid (threshold "
                                      f"{rows[2]['threshold']:,} followers). Shorter is better on every row.",
           15, color=QUIET)


def _threshold_panel(c: Canvas) -> None:
    sim = _sim()
    hybrid = sim["strategies"][2]
    costs = hybrid["threshold_costs"]
    seconds = hybrid["config"]["duration_s"]
    zone(c, 910, 140, 1780, 660, "2. Celebrity threshold chosen from measured cost", "amber")
    c.text(930, 176, "Cores = (feed writes x 20 us + celebrity timeline reads x 250 us) / time, "
                     "counted on the same events", 16, color=QUIET)
    x0, x1, y0, y1 = 1010, 1740, 545, 250
    top = math.ceil(max(r["cores"] for r in costs) * 2) / 2
    X = lambda i: x0 + (x1 - x0) * i / (len(costs) - 1)  # noqa: E731
    Y = lambda v: y0 - (y0 - y1) * v / top  # noqa: E731
    v = 0.0
    while v <= top + 1e-9:
        c.line([(x0, Y(v)), (x1, Y(v))], GRID if v else EDGE, 1.5 if v else 2)
        c.text(x0 - 12, Y(v) - line_height(15) / 2, f"{v:.1f}", 15, color=QUIET, anchor="r")
        v += 0.5
    for i, r in enumerate(costs):
        label = "all push" if r["threshold"] >= 100_000 else f"{r['threshold']:,}"
        c.line([(X(i), y0), (X(i), y0 + 6)], EDGE, 2)
        c.text_c(X(i), y0 + 20, label, 15, color=QUIET)
    c.text_c((x0 + x1) / 2, y0 + 46, "celebrity threshold (followers); authors at or above it are pulled", 15,
             color=QUIET)
    series = [("write", lambda r: r["write_cost_ms"] / 1000 / seconds, "blue", 3.0),
              ("read", lambda r: r["read_cost_ms"] / 1000 / seconds, "purple", 3.0),
              ("total", lambda r: r["cores"], "amber", 4.5)]
    for _, get, kind, sw in series:
        color = PAL[kind][0]
        pts = [(X(i), Y(get(r))) for i, r in enumerate(costs)]
        c.line(pts, color, sw)
        for p in pts:
            c.circle(p[0], p[1], 4.5, color)
    best_i = min(range(len(costs)), key=lambda i: (costs[i]["cores"], -costs[i]["threshold"]))
    best = costs[best_i]
    c.circle(X(best_i), Y(best["cores"]), 10, None, PAL["green"][0], 3.5)
    c.text_c(X(best_i), Y(best["cores"]) - 60, f"minimum: {best['threshold']:,} ({best['cores']:.2f} cores)", 15,
             bold=True, color=PAL["green"][0], bg=(255, 255, 255))
    x = x0 + 300
    for name, _, kind, _ in series:
        x = chip(c, x, y1 - 4, f"{name} cost", kind, size=15, h=28, pad=10).x1 + 10
    c.text(930, 640 - line_height(15), "Too low: reads merge many pulled timelines. Too high: one big "
                                       "author's post means thousands of writes.", 15, color=QUIET)


def _operations_panel(c: Canvas) -> None:
    sim = _sim()
    base = sim["strategies"][2]
    ops = sim["operations"]
    zone(c, 20, 680, 890, 1200, "3. Cache and queue operations (hybrid)", "teal")
    rows = [("hybrid baseline", base)] + [(r["config"]["name"], r) for r in ops]
    names = {
        "timelines for active users only": "active users only (TTL 2 s)",
        "active users only + warm-up on app open": "+ warm-up on app open",
        "1 of 8 cache shards lost at 5 s": "1 of 8 shards lost at 5 s",
        "slow writes, 1 worker, unbounded queue": "slow writes, unbounded queue",
        "slow writes, 1 worker, 20 tasks per partition": "slow writes, 20 per partition",
        "hot celebrity timelines cached 250 ms": "hot celebrities cached 250 ms",
    }
    cols = (370, 480, 600, 700, 800)
    y = 716
    c.text(40, y, "Configuration", 15, bold=True)
    for x, h in zip(cols, ("read p99", "lag p99", "misses", "memory", "store r/s")):
        c.text(x, y, h, 15, bold=True, anchor="m")
    for i, (name, r) in enumerate(rows):
        yy = y + 30 + i * 28
        c.text(40, yy, names.get(name, name), 15)
        lag = r["freshness_lag_ms"]["p99"]
        vals = (f"{r['read_latency_ms']['p99']:.1f} ms", f"{lag:,.0f} ms", f"{r['cache_misses']:,}",
                f"{r['timeline_memory_mb']:.2f} MB", f"{r['store_reads_per_s']:,}")
        for j, (x, v) in enumerate(zip(cols, vals)):
            bad = j == 1 and lag > 1000
            c.text(x, yy, v, 15, anchor="m", mono=True, color=PAL["red"][0] if bad else (31, 41, 55),
                   bold=bad)
    # Freshness lag on a log scale: back-pressure keeps it bounded.
    lagged = [("baseline (4 workers)", base, "teal"), ("unbounded queue", ops[3], "red"),
              ("20 tasks per partition", ops[4], "amber")]
    bx0, bx1 = 290, 760
    lo, hi = 1.0, 10_000.0
    L = lambda v: bx0 + (bx1 - bx0) * math.log10(max(v, lo) / lo) / math.log10(hi / lo)  # noqa: E731
    top = 1000
    c.text(40, top - 32, "Freshness lag p99, log scale (1 ms to 10 s), when fan-out writes slow down:", 15,
           bold=True)
    for k, v in enumerate((1, 10, 100, 1000, 10_000)):
        c.line([(L(v), top - 4), (L(v), top + 3 * 40)], GRID, 1.5)
        c.text_c(L(v), top + 3 * 40 + 14, ("1 ms", "10 ms", "100 ms", "1 s", "10 s")[k], 14, color=QUIET)
    for i, (label, r, kind) in enumerate(lagged):
        yy = top + i * 40
        lag = r["freshness_lag_ms"]["p99"]
        stroke, fill = PAL[kind]
        c.text(40, yy + 5, label, 15)
        c.rect(bx0, yy, L(lag), yy + 28, 4, fill, stroke, 2)
        c.text(L(lag) + 8, yy + 5, f"{lag:,.0f} ms", 15, bold=True)
    spilled = ops[4]["spilled_authors"]
    c.text(40, 1180 - line_height(15), f"A full partition moves the author to the pull path ({spilled} authors here) "
                                       "instead of growing the queue.", 15, color=QUIET)


def _degradation_panel(c: Canvas) -> None:
    rows = _sim()["degradation"]
    deadline = rows[0]["config"]["deadline_ms"]
    zone(c, 910, 680, 1780, 1200, "4. Ranking when the feature store is slow or down", "purple")
    c.text(930, 716, f"Feed read p99 against a {deadline:.0f} ms client deadline; a timed-out read falls back "
                     "to recency ranking", 16, color=QUIET)
    bx0, bx1 = 930, 1560
    peak = 110.0
    B = lambda v: bx0 + (bx1 - bx0) * v / peak  # noqa: E731
    top = 790
    dx = B(deadline)
    c.line([(dx, top - 24), (dx, top + 4 * 96 - 40)], PAL["red"][0], 2.5, dash=True)
    c.text(dx - 6, top - 30, f"deadline {deadline:.0f} ms", 15, color=PAL["red"][0], anchor="r")
    for i, r in enumerate(rows):
        y = top + i * 96
        c.text(930, y, r["config"]["name"], 16, bold=True)
        p99 = r["read_latency_ms"]["p99"]
        over = p99 >= deadline
        stroke, fill = PAL["red" if over else ("amber" if r["degraded_rate"] else "green")]
        c.rect(bx0, y + 26, B(p99), y + 56, 4, fill, stroke, 2)
        c.text(B(p99) + 10 if not over else B(p99) - 10, y + 31, f"p99 {p99:.1f} ms", 15, bold=True,
               anchor="l" if not over else "r")
        c.text(1590, y + 22, f"errors {r['error_rate'] * 100:.1f}%", 15,
               color=PAL["red"][0] if r["error_rate"] else QUIET)
        c.text(1590, y + 44, f"degraded {r['degraded_rate'] * 100:.1f}%", 15,
               color=PAL["amber"][0] if r["degraded_rate"] else QUIET)
    c.text(930, 1180 - line_height(15), "The breaker stops paying the timeout while the store is down: same "
                                        "fallback, fast answers.", 15, color=QUIET)


def _consistency_panel(c: Canvas) -> None:
    cw = golden("news-feed", "consistency_window.json")
    users = cw["users"]
    zone(c, 20, 1220, 1780, 1620, "5. The consistency window, step by step (consistency_window.json)", "green")
    c.text(40, 1256, "Each cell is one user's feed before the fan-out queue drains, then after. "
                     "Amber cells changed only after the drain.", 16, color=QUIET)
    name_x, q_x = 40, 400
    ux = [560 + i * 300 for i in range(len(users))]
    y = 1296
    c.text(name_x, y, "Step", 15, bold=True)
    c.text(q_x, y, "queued tasks", 15, bold=True, anchor="m")
    for x, u in zip(ux, users):
        c.text(x + 130, y, f"{u}'s feed", 15, bold=True, anchor="m")
    for i, s in enumerate(cw["steps"]):
        yy = 1330 + i * 62
        c.text(name_x, yy + 10, s["step"], 16, bold=True)
        c.text(q_x, yy + 10, str(s["before_drain"]["queue_depth"]), 16, anchor="m", mono=True)
        for x, u in zip(ux, users):
            before = s["before_drain"]["feeds"][u]
            after = s["after_drain"]["feeds"][u]
            changed = before != after
            show = lambda f: ", ".join(f) if f else "empty"  # noqa: E731
            text = f"{show(before)} then {show(after)}" if changed else show(after)
            kind = "amber" if changed else ("green" if after else "gray")
            stroke, fill = PAL[kind]
            c.rect(x, yy, x + 260, yy + 44, 8, fill, stroke, 2)
            c.text_c(x + 130, yy + 22, text, 15)
    c.text(40, 1600 - line_height(15), "Author: read-your-writes. Followers and a new follower: eventual (queue). "
                                       "Unfollow and delete: immediate, because reads re-check the graph and the "
                                       "post store.", 15, color=QUIET)


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def scaling() -> Canvas:
    c = Canvas(1754, "News feed at scale: fan-out cost, operations, degradation, consistency",
               "Numbers read from news-feed/tests/regression/golden/: a seeded power-law social graph replayed on "
               "a virtual clock, and a scripted consistency scenario.")
    _strategies_panel(c)
    _threshold_panel(c)
    _operations_panel(c)
    _degradation_panel(c)
    _consistency_panel(c)
    _key(c, [("blue", "push / write cost"), ("purple", "pull / read cost"), ("teal", "hybrid"),
             ("amber", "total cost / degraded / eventual"), ("green", "minimum / healthy"),
             ("red", "over deadline / unbounded"), ("gray", "empty feed"), ("dash-red", "deadline")])
    return c


DIAGRAMS = {"scaling": scaling}
