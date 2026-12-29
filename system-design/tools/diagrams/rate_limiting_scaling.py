"""Third diagram of system-design/rate-limiting (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the rate-limiting lesson, next to
the architecture and algorithms images drawn in ``render_diagrams.py``. The
request path of one gateway node is drawn as boxes; every number is read from
rate-limiting/tests/regression/golden/*.json (the virtual-clock load test, the
accuracy grid, the store outage and the partitioning run).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, golden, legend, line_height, wrap, zone

PATTERN = "rate-limiting"

APPROACH_KIND = {
    "local-split": "gray",
    "central-counter": "amber",
    "local-sync-100ms": "teal",
    "central-gcra": "blue",
    "central-gcra-deny-cache": "blue",
    "hybrid-hot-keys-local": "green",
}


def _bar(c: Canvas, x, y, w, h, kind, label, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _paragraph(c: Canvas, x, y, text, width, size=16):
    for line in wrap(text, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += size + 8
    return y


def _path_panel(c: Canvas) -> None:
    part = golden(PATTERN, "partitioning.json")
    rb = part["rebalance"]
    zone(c, 20, 140, 890, 640, "1. One request through a gateway node", "blue")
    gw = box(c, 40, 190, 330, 300, "Global level", ["fair share or split", "local, no store call"], "gray",
             title_size=19, line_size=16)
    gd = box(c, 40, 372, 330, 494, "Guard", ["timeout + breaker", "fail open / closed /", "local"], "red",
             title_size=19, line_size=16)
    sc = box(c, 470, 190, 870, 300, "One Lua-style script", ["GCRA on tenant, user and", "endpoint: all or nothing"],
             "blue", title_size=19, line_size=16)
    sh = box(c, 470, 372, 870, 494, "Shard owning slot of {acme}", ["16,384 slots, CRC16(hash tag)"], "blue",
             title_size=19, line_size=16)
    c.arrow([(90, gw.y1), (90, gd.y0)])
    c.text_c(160, 336, "1. reserved", 17, color=QUIET)
    c.arrow([(240, gd.y0), (240, gw.y1)])
    c.text_c(343, 336, "3. refused: give back", 17, color=QUIET)
    c.arrow([(gd.x1, gd.cy), (sh.x0, sh.cy)], "2. call", label_size=17)
    c.arrow([(sc.cx, sc.y1), (sc.cx, sh.y0)], dash=True)
    c.text_c(sc.cx + 45, 336, "runs on", 17, color=QUIET)
    shards = {r["config"]: r for r in part["shards"]}
    plain, hot = shards["8-shards"], shards["8-shards-hot-keys-local"]
    _paragraph(c, 40, 520,
               f"Adding a fifth shard to four moved {rb['moved_slots']:,} slots ({rb['moved_slots_pct']:.0f}%) and "
               f"{rb['tenants_moved']} of {rb['tenants']:,} tenants with their state: "
               f"{rb['decisions_changed_after_move']} decisions changed. With 8 shards the hot tenant's shard took "
               f"{plain['max_over_mean']:.1f}x the mean load; limiting hot keys locally cut that to "
               f"{hot['max_over_mean']:.1f}x.", 830)


def _approach_panel(c: Canvas) -> None:
    rows = golden(PATTERN, "load_test.json")
    zone(c, 910, 140, 1780, 640, "2. Six approaches, 8 nodes, 20 bursty tenants, 30 s (load_test.json)", "teal")
    c.text(930, 176, "Store calls per second (left) and p99 added latency (right); accuracy against an exact limiter.",
           16, color=QUIET)
    max_ops = max(r["store_ops_per_s"] for r in rows)
    max_p99 = max(r["p99_us"] for r in rows)
    for i, r in enumerate(rows):
        y = 214 + i * 68
        kind = APPROACH_KIND.get(r["name"], "gray")
        c.text(930, y, f"{r['name']}: accuracy {r['accuracy_pct']:.1f}%, worst 1 s {r['worst_1s_pct']:.0f}%", 16,
               bold=True)
        _bar(c, 930, y + 26, 300 * r["store_ops_per_s"] / max_ops, 26, kind, f"{r['store_ops_per_s']:,.0f}/s")
        _bar(c, 1390, y + 26, 220 * r["p99_us"] / max_p99, 26, kind, f"{r['p99_us']:,} us")


def _grid_panel(c: Canvas) -> None:
    grid = golden(PATTERN, "distributed_accuracy.json")
    zone(c, 20, 660, 890, 1220, "3. Local buckets with sync (distributed_accuracy.json)", "amber")
    y = _paragraph(c, 40, 696, "Worst 1 s of one tenant as % of what one exact limiter allows (rate + burst). "
                               "Optimistic nodes each spend what is left; split nodes take 1/N.", 830)
    nodes = sorted({g["nodes"] for g in grid})
    syncs = sorted({g["sync_ms"] for g in grid if g["sync_ms"]})
    top = max(g["worst_1s_pct"] for g in grid)
    y0 = y + 14
    for i, n in enumerate(nodes):
        yy = y0 + i * 138
        c.text(40, yy, f"{n} node{'s' if n > 1 else ''}", 18, bold=True)
        for j, s in enumerate(syncs):
            opt = next(g for g in grid if g["mode"] == "optimistic" and g["nodes"] == n and g["sync_ms"] == s)
            spl = next(g for g in grid if g["mode"] == "split" and g["nodes"] == n and g["sync_ms"] == s)
            by = yy + 30 + j * 34
            c.text(40, by + 3, f"sync {s} ms", 15, color=QUIET)
            _bar(c, 170, by, 420 * opt["worst_1s_pct"] / top, 24, "red" if opt["worst_1s_pct"] > 150 else "amber",
                 f"{opt['worst_1s_pct']:.0f}%  (split: {spl['worst_1s_pct']:.0f}%, accuracy {spl['accuracy_pct']:.0f}%)")


def _outage_panel(c: Canvas) -> None:
    rows = golden(PATTERN, "fail_modes.json")
    zone(c, 910, 660, 1780, 1220, "4. Store down from 10 s to 15 s of 30 s (fail_modes.json)", "red")
    _paragraph(c, 930, 696, "Central GCRA on 8 nodes. Over-admission is against the exact limiter; latency is what "
                            "the limiter adds to every request.", 830)
    max_p99 = max(r["p99_us"] for r in rows)
    labels = {
        "timeout-1s-no-breaker-open": ("1 s timeout, no breaker, fail open", "red"),
        "timeout-5ms-breaker-open": ("5 ms timeout + breaker, fail open", "amber"),
        "timeout-5ms-breaker-closed": ("5 ms timeout + breaker, fail closed", "gray"),
        "timeout-5ms-breaker-local": ("5 ms timeout + breaker, fail local", "green"),
    }
    for i, r in enumerate(rows):
        y = 770 + i * 104
        title, kind = labels.get(r["name"], (r["name"], "gray"))
        c.text(930, y, title, 17, bold=True)
        _bar(c, 930, y + 30, 360 * max(r["over_admit_pct"], 0) / 20, 24, kind,
             f"over-admit {r['over_admit_pct']:+.1f}%")
        _bar(c, 1400, y + 30, 200 * r["p99_us"] / max_p99, 24, kind, f"p99 {r['p99_us']:,} us")
        c.text(930, y + 62, f"{r['over_admit_during_the_outage_pct']:+.1f}% while it was down; breaker opened "
                             f"{r['breaker_opens']} times, {r['short_circuits']:,} calls skipped", 15,
               color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1344, "Rate limiting at scale: a fleet sharing one limit",
               "Numbers read from rate-limiting/tests/regression/golden/: the virtual-clock load test, the "
               "sync accuracy grid, the store outage and partitioning.")
    _path_panel(c)
    _approach_panel(c)
    _grid_panel(c)
    _outage_panel(c)
    legend(c, [("amber", "central counter / optimistic sync / breaker, fail open"), ("blue", "central GCRA"),
               ("teal", "local sync"), ("green", "hybrid / fail local"), ("red", "outage guard / fails the limit"),
               ("gray", "local only / fail closed"), ("arrow", "step"), ("dash", "script runs on a shard")])
    return c


DIAGRAMS = {"scaling": scaling}
