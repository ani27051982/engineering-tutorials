"""Extra diagram of system-design/sharding: running it at scale.

``docs/scaling.png`` shows the online split phases and the slot map before
and after (golden ``reshard_end_to_end.json``), p99 latency of every load-test
configuration (golden ``load_test.json``) and the shard-key comparison under a
celebrity tenant (golden ``shard_key_skew.json``). Every number drawn here is
read from those files.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, golden, legend, text_width, wrap, zone

PATTERN = "sharding"

# The split shard, its new shard and the shards that the split leaves alone.
SHARD_KIND = {"s0": "gray", "s1": "gray", "s2": "purple", "s3": "gray", "s4": "blue"}


def _config_kind(row) -> str:
    if row["name"].find("split") != -1:
        return "purple"
    return {"uniform": "blue", "skewed": "red", "salted": "green"}[row["keys"]]


def scaling() -> Canvas:
    c = Canvas(1109, "Sharding at scale: online split, load test, shard-key skew",
               "Numbers from sharding/tests/regression/golden: reshard_end_to_end.json, load_test.json and "
               "shard_key_skew.json (virtual clock, same on every machine).")
    rs = golden("sharding", "reshard_end_to_end.json")
    job, ver = rs["job"], rs["verify"]

    # -- 1. phases of the online split -------------------------------------------
    zone(c, 20, 140, 880, 690, f"1. Online split: {job['source']} slots {job['slots'][0]}-{job['slots'][1] - 1} "
         f"move to {job['target']}", "purple")
    steps = [
        ("1 Copying", [f"dual writes at {job['source']}", f"backfill {job['rows_copied']} rows",
                       f"{job['batches']} batches, copy cursor"], "purple"),
        ("2 Verified", [f"{ver['slots']} slot checksums", f"{ver['source_keys']} = {ver['target_keys']} keys",
                        f"{ver['mismatched']} mismatches"], "purple"),
        ("3 Frozen", ["writes: ShardFrozen", "reads still served", "clients retry, jitter"], "amber"),
        ("Rollback", ["from any phase up to 4:", "republish old owner", "no write is lost"], "red"),
        ("4 Cut over", [f"map v{job['map_version_before']} -> v{job['map_version_after']}",
                        "compare-and-set publish", "reverse mirror on"], "blue"),
        ("5 Done", [f"{job['source']} drops {rs['source_rows_dropped']} rows", "reverse mirror off",
                    "phase: " + rs["phases"][-1]], "green"),
    ]
    boxes = []
    for i, (title, lines, kind) in enumerate(steps):
        col, row = i % 3, i // 3
        x0, y0 = 45 + col * 280, 190 + row * 170
        boxes.append(box(c, x0, y0, x0 + 250, y0 + 130, title, lines, kind, title_size=20, line_size=16))
    for a, b in ((0, 1), (1, 2), (4, 5)):
        c.arrow([(boxes[a].x1, boxes[a].cy), (boxes[b].x0, boxes[b].cy)])
    c.arrow([(boxes[2].cx, boxes[2].y1), (boxes[2].cx, 345), (boxes[4].cx, 345), (boxes[4].cx, boxes[4].y0)])
    c.arrow([(boxes[4].x0, boxes[4].cy), (boxes[3].x1, boxes[3].cy)], dash=True, color=PAL["red"][0])

    y_bar = 545
    num_slots = 4096
    x0, x1 = 128, 850
    for label, ranges, y in ((f"map v{job['map_version_before']}", rs["map_ranges_before"], y_bar),
                             (f"map v{job['map_version_after']}", rs["map_ranges"], y_bar + 52)):
        c.text(45, y + 6, label, 17, bold=True)
        for lo, hi, shard in ranges:
            a = x0 + (x1 - x0) * lo / num_slots
            b = x0 + (x1 - x0) * hi / num_slots
            stroke, fill = PAL[SHARD_KIND[shard]]
            c.rect(a, y, b, y + 36, 4, fill, stroke, 2)
            if b - a > text_width(shard, 16) + 8:
                c.text_c((a + b) / 2, y + 18, shard, 16, bold=True)
    st = rs["stale_router"]
    c.text(45, 650, f"A router still on map v1 read all {st['keys_readable']} live keys: {st['redirects']} WrongShard "
           f"redirect, then it cached v{st['map_version']}.", 16, color=QUIET)

    # -- 2. p99 latency per load-test configuration (log scale) --------------------
    rows = golden("sharding", "load_test.json")
    zone(c, 900, 140, 1780, 690, "2. Load test: p99 latency (log scale) and errors", "blue")
    bx0, bx1 = 1265, 1580
    lo_ms, hi_ms = 1.0, 300.0

    def xpos(ms: float) -> float:
        ms = min(max(ms, lo_ms), hi_ms)
        return bx0 + (bx1 - bx0) * math.log10(ms / lo_ms) / math.log10(hi_ms / lo_ms)

    top, step = 205, 52
    for ms in (1, 10, 100):
        x = xpos(ms)
        c.line([(x, top - 12), (x, top + step * len(rows) - 14)], (229, 231, 235), 1.5)
        c.text_c(x, top + step * len(rows) + 2, f"{ms} ms", 15, color=QUIET)
    for i, r in enumerate(rows):
        y = top + i * step
        c.text(1250, y + 4, r["name"], 15, anchor="r")
        stroke, fill = PAL[_config_kind(r)]
        c.rect(bx0, y, xpos(r["p99_ms"]), y + 28, 4, fill, stroke, 2)
        errs = f"{r['errors']} err" if r["errors"] else "0 err"
        c.text(xpos(r["p99_ms"]) + 8, y + 4, f"{r['p99_ms']:.1f} ms, {errs}", 15, bold=True)
    c.text(925, 640, "Busiest shard / mean, top to bottom: " + ", ".join(f"{r['max_over_mean']:.2f}" for r in rows)
           + ".", 15, color=QUIET)
    c.text(925, 663, "p99 of successful requests. A request that took over 250 ms is an error, not a bar.", 15, color=QUIET)

    # -- 3. shard-key choice under a celebrity tenant ------------------------------
    skew = golden("sharding", "shard_key_skew.json")
    zone(c, 20, 710, 1780, 995, "3. Shard key choice with one tenant sending 25% of traffic (8 shards)", "amber")
    peak = max(r["max_over_mean"] for r in skew)
    for i, r in enumerate(skew):
        y = 765 + i * 58
        c.text(330, y + 4, r["strategy"], 16, bold=True, anchor="r")
        kind = "green" if r["max_over_mean"] < 1.6 else ("amber" if r["max_over_mean"] < 3 else "red")
        stroke, fill = PAL[kind]
        c.rect(345, y, 345 + 380 * r["max_over_mean"] / peak, y + 30, 4, fill, stroke, 2.5)
        c.text(740, y + 4, f"{r['max_over_mean']:.2f}x", 16, bold=True)
        fan = r["shards_per_tenant_query"]
        c.text(810, y + 4, f"busiest {100 * r['hottest_share']:.0f}%, tenant query: {fan} shard"
               + ("s" if fan > 1 else "")
               + (f" (celebrity: {r['shards_per_celebrity_query']})" if r["shards_per_celebrity_query"] != fan else ""),
               15, color=QUIET)
    y = 770
    for line in wrap("Bars: busiest shard divided by the mean (1.0 is even). A tenant key keeps a tenant on one shard but its "
                     "celebrity is one slot, so no split can help; tenant + user spreads load but every tenant "
                     "query fans out to all shards. Salting only the celebrity spreads its load and keeps one-shard "
                     "queries for all others; its own queries fan out. A created_at range key "
                     "sends every new write to the last shard.", 16, 560):
        c.text(1200, y, line, 16, color=QUIET)
        y += 25
    legend(c, [("blue", "uniform keys / cutover, new shard"), ("red", "celebrity on one shard / rollback"),
               ("green", "even enough / done"), ("purple", "copy + verify / online split, split shard"),
               ("amber", "freeze / some skew"), ("gray", "shard not in the split"), ("arrow", "next phase"),
               ("dash-red", "rollback")])
    return c


DIAGRAMS = {"scaling": scaling}
