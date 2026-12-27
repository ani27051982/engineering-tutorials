"""Diagrams of system-design/caching-layers/cost-aware-eviction (Rust): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
caching-layers/cost-aware-eviction/tests/regression/golden/*.json, so the
images show what the lesson code produced (queue states, one-hit items,
database time saved, the inflation value, the comparison on six workloads,
the scans and the flash tier).

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, INK, PAL, QUIET, Canvas, box, golden, legend, line_height, wrap, zone

PATTERN = "caching-layers/cost-aware-eviction"

GRID = (226, 230, 236)
SHADE = (254, 243, 199)

# One colour per policy, the same in all three images.
KIND = {"lru": "gray", "w-tinylfu": "amber", "sieve": "blue", "s3-fifo": "teal", "gdsf": "purple"}
NAME = {"lru": "LRU", "w-tinylfu": "W-TinyLFU", "sieve": "SIEVE", "s3-fifo": "S3-FIFO", "gdsf": "GDSF"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=13):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _lin(a0, a1, p0, p1):
    return lambda v: p0 + (p1 - p0) * (v - a0) / (a1 - a0)


def _axes(c: Canvas, x0, y0, x1, y1, xticks, yticks, xpos, ypos, xfmt, yfmt):
    for v in yticks:
        y = ypos(v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(13) / 2, yfmt(v), 13, color=QUIET, anchor="r")
    for v in xticks:
        c.text(xpos(v), y1 + 8, xfmt(v), 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)


def _policy(rows, name):
    return next(r for r in rows if r["policy"] == name)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1150, "Cost-aware eviction: one cache, five policies, a flash tier behind it",
               "caching-layers/cost-aware-eviction/ (Rust, standard library). The policy decides what stays in memory; "
               "the admission rule decides what is worth a flash write.")
    client = box(c, 40, 320, 200, 420, "Clients", ["GET, PUT"], "gray", title_size=19, line_size=15)
    service = box(c, 270, 290, 540, 450, "HTTP service", ["server.rs, http.rs", "request id, JSON log",
                                                         "X-Cache-Source"], "blue", title_size=19, line_size=15)
    metrics = box(c, 40, 570, 370, 700, "GET /metrics (metrics.rs)",
                  ["database time spent and saved,", "locks per hit, flash bytes written"], "gray", title_size=17,
                  line_size=15)

    zone(c, 670, 170, 1230, 790, "Memory tier (tier.rs)", "blue")
    lock = box(c, 700, 215, 1200, 305, "Read-write lock",
               ["shared side: every hit", "exclusive side: reorder, fill, evict"], "gray", title_size=17, line_size=15)
    zone(c, 700, 345, 1200, 770, "one of five policies (policy.rs)", "gray", size=16)
    rows = [("LRU (lru.rs)", "a hit moves the item to the head: exclusive"),
            ("W-TinyLFU (tinylfu.rs)", "a hit moves and counts: exclusive"),
            ("SIEVE (sieve.rs)", "a hit sets one bit: shared"),
            ("S3-FIFO (s3fifo.rs)", "a hit adds to a counter, at most 3: shared"),
            ("GDSF (gdsf.rs)", "priority = L + reads x cost / size: exclusive")]
    for i, (title, note) in enumerate(rows):
        y = 382 + i * 76
        box(c, 720, y, 1180, y + 66, title, [note], "teal" if note.endswith("shared") else "purple", title_size=16,
            line_size=14)

    zone(c, 1370, 170, 1770, 790, "Flash tier, simulated (flash.rs)", "green")
    rule = box(c, 1400, 230, 1740, 370, "Admission rule",
               ["all, random, reject-first,", "or only items read again", "while in memory"], "green", title_size=18,
               line_size=15)
    budget = box(c, 1400, 420, 1740, 540, "Write budget", ["bytes per day, token bucket", "holds one hour at most"],
                 "amber", title_size=18, line_size=15)
    log = box(c, 1400, 590, 1740, 740, "Flash log", ["first in, first out", "every write wears the device",
                                                    "can fail and return empty"], "green", title_size=18, line_size=15)

    db = box(c, 670, 880, 1230, 1010, "Database, simulated (db.rs)",
             ["rows of 200 B to 200 KB with a version", "1 ms to 2 s of database time to rebuild one"], "amber",
             title_size=19, line_size=15)
    sim = box(c, 1370, 880, 1770, 1010, "Simulation", ["trace.rs, sim.rs, recovery.rs", "the same seeded reads for",
                                                      "every policy, virtual clock"], "blue", title_size=18,
              line_size=15)

    c.arrow([(client.x1, client.cy), (service.x0, client.cy)])
    c.arrow([(service.x1, 330), (610, 330), (610, lock.cy), (lock.x0, lock.cy)], "1", at=(610, 296))
    c.arrow([(lock.cx, lock.y1), (lock.cx, 345)])
    c.arrow([(1230, 300), (rule.x0, 300)], "2", at=(1306, 300))
    c.arrow([(rule.cx, rule.y1), (rule.cx, budget.y0)])
    c.text(rule.cx + 14, 384, "worth a write", 15, color=QUIET)
    c.arrow([(budget.cx, budget.y1), (budget.cx, log.y0)])
    c.text(budget.cx + 14, 554, "within the budget", 15, color=QUIET)
    c.arrow([(log.x0, 665), (1230, 665)], "3", at=(1300, 665), dash=True)
    c.arrow([(510, service.y1), (510, 915), (db.x0, 915)], "4", at=(510, 640))
    c.arrow([(db.cx, db.y0), (db.cx, 790)], dash=True)
    c.text(db.cx + 14, 824, "5", 18, color=QUIET)
    c.arrow([(sim.cx, sim.y0), (sim.cx, 838), (1190, 838), (1190, 790)], "replays", at=(1470, 838))
    c.arrow([(430, service.y1), (430, 975), (db.x0, 975)], "PUT: write", at=(430, 735))
    c.arrow([(service.x1, 415), (670, 415)], "then drop", at=(606, 392), dash=True, label_size=15)
    c.arrow([(320, service.y1), (320, metrics.y0)], "exposes", at=(320, 506))
    y = 760
    for line in ["1  look in memory", "2  what leaves memory is offered to flash", "3  a flash hit goes back into memory",
                 "4  in neither tier: ask the database", "5  store the row, if it is still current"]:
        c.text(40, y, line, 15, color=QUIET)
        y += 23
    _para(c, 40, y + 10, "A write changes the database, then drops the item from memory and from flash.", 380, 15)
    legend(c, [("blue", "service, simulation"), ("green", "flash"), ("amber", "costs database time or flash wear"),
               ("gray", "clients, metrics, lock"), ("teal", "a hit takes the shared side"),
               ("purple", "a hit takes the exclusive side"), ("arrow", "call"), ("dash", "copy or removal")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
CELL = 42


def _queue(c: Canvas, x, y, items, kind, counters=True, hand=None):
    """Draw a queue, newest item left: letter, counter below it, the hand as a triangle."""
    stroke, fill = PAL[kind]
    for i, it in enumerate(items):
        x0 = x + i * (CELL + 6)
        marked = counters and len(it) > 1 and it[1] != "0"
        c.rect(x0, y, x0 + CELL, y + CELL, 6, SHADE if marked else fill, stroke, 1.8)
        c.text_c(x0 + CELL / 2, y + CELL / 2, it, 16, bold=True)
        if hand and it[0] == hand:
            cx = x0 + CELL / 2
            c.poly([(cx, y + CELL + 4), (cx - 8, y + CELL + 18), (cx + 8, y + CELL + 18)], PAL["red"][0])
    return x + len(items) * (CELL + 6)


def _steps_panel(c: Canvas) -> None:
    g = _g("step_by_step")
    zone(c, 20, 140, 890, 720, "1. The same read, three victims (step_by_step.json)", "blue")
    reads = g["reads"]
    _para(c, 40, 176, f"Reads {' '.join(reads)}, room for {g['capacity_items']} items, newest on the left. Before and "
                      "after the read of F, the first one that needs room. The digit is SIEVE's bit or S3-FIFO's "
                      "counter; shaded means read again.", 830)
    c.text(150, 250, "before F", 15, bold=True)
    c.text(520, 250, "after F", 15, bold=True)
    at = reads.index("F")
    y = 282
    for p in g["policies"][:2]:
        name = p["policy"]
        before, after = p["steps"][at - 1], p["steps"][at]
        c.text(40, y + 10, NAME[name], 15, bold=True, color=PAL[KIND[name]][0])
        _queue(c, 150, y, before["queues"]["queue"].split(), KIND[name], hand=before["hand"])
        end = _queue(c, 520, y, after["queues"]["queue"].split(), KIND[name], hand=after["hand"])
        c.text(end + 8, y + 10, f"{after['evicted']} out", 15, color=PAL["red"][0])
        y += 84
    p = g["policies"][2]
    before, after = p["steps"][at - 1], p["steps"][at]
    c.text(40, y + 10, "S3-FIFO", 15, bold=True, color=PAL["teal"][0])
    for x, s in [(150, before), (520, after)]:
        for j, q in enumerate(["small", "main", "ghost"]):
            yy = y + j * 52
            c.text(x - 8 if x > 200 else x, yy + 10, q, 14, color=QUIET, anchor="l" if x < 200 else "r")
            items = s["queues"][q].split()
            _queue(c, x + 60 if x < 200 else x, yy, items, "gray" if q == "ghost" else "teal")
            if not items:
                c.text(x + 60 if x < 200 else x, yy + 10, "empty", 14, color=QUIET)
    c.text(520 + 4 * (CELL + 6) + 56, y + 10, f"{after['evicted']} out", 15, color=PAL["red"][0])
    hits = ", ".join(f"{NAME[q['policy']]} {q['hits']}" for q in g["policies"])
    _para(c, 40, 614, "LRU drops C, the longest unread. SIEVE's hand (red) clears A and B, drops C and rests on D; A and "
                      "B keep their places. S3-FIFO moves A (read twice more) to main and drops B (read once more), but "
                      f"keeps B's key in ghost: the next read of B goes straight to main. Hits in {len(reads)} reads: "
                      f"{hits}.", 830)


def _one_hit_panel(c: Canvas) -> None:
    g = _g("one_hit_items")
    zone(c, 910, 140, 1780, 720, "2. Items read only once (one_hit_items.json)", "teal")
    _para(c, 930, 176, f"{g['one_off_reads_pct']:.0f}% of {g['reads']:,} reads ask for an item nobody asks for again; the "
                       f"cache holds {g['cache_items']:,} items. An endless cache would hit "
                       f"{g['best_possible_hit_pct']}%.", 830)
    y = 246
    for title, key, scale, fmt in [
        ("Share of the cache held by such items", "cache_held_by_one_offs_pct", 5.4, "{:.1f}%"),
        ("Hit ratio", "hit_pct", 9.0, "{:.2f}%"),
    ]:
        c.text(930, y, title, 15, bold=True)
        y += 26
        for r in g["policies"]:
            c.text(930, y + 2, NAME[r["policy"]], 14)
            _bar(c, 1040, y, r[key] * scale, 20, KIND[r["policy"]], fmt.format(r[key]))
            y += 27
        y += 12
    stay = {r["policy"]: r["mean_stay_reads"] for r in g["policies"]}
    _para(c, 930, y + 4, f"One such item stays for {stay['lru']:,} reads in LRU, {stay['sieve']:,} in SIEVE, "
                         f"{stay['s3-fifo']:,} in S3-FIFO and {stay['w-tinylfu']:,} in W-TinyLFU. GDSF barely filters "
                         "them when every item has the same size and cost.", 830)


def _value_panel(c: Canvas) -> None:
    g = _g("value_of_a_hit")
    zone(c, 20, 740, 890, 1250, "3. The same hit ratio is not the same value (value_of_a_hit.json)", "purple")
    _para(c, 40, 776, f"{g['reads']:,} reads of items from 200 B to 200 KB that take 1 ms to 2 s to rebuild. Without a cache "
                      f"the database would work {g['db_minutes_without_cache']:,} minutes.", 830)
    y = 840
    for x, h in [(150, "hit ratio"), (400, "byte hit ratio"), (640, "database time saved")]:
        c.text(x, y, h, 15, bold=True)
    y += 28
    for r in g["policies"]:
        c.text(40, y + 4, NAME[r["policy"]], 15)
        for x, key in [(150, "hit_pct"), (400, "byte_hit_pct"), (640, "db_time_saved_pct")]:
            _bar(c, x, y, 1.75 * r[key], 24, KIND[r["policy"]], f"{r[key]:.1f}%")
        y += 36
    t, d = _policy(g["policies"], "w-tinylfu"), _policy(g["policies"], "gdsf")
    y = _para(c, 40, y + 12, f"W-TinyLFU and GDSF hit equally often ({t['hit_pct']}% and {d['hit_pct']}%), but the database "
                             f"works {t['db_minutes_spent']} minutes behind one and {d['db_minutes_spent']} behind the "
                             "other. GDSF pays with bytes: it drops large items first.", 830)
    m = _g("size_and_inflation")["what_to_optimise"]
    c.text(40, y + 14, "What GDSF saves depends on what you call cost:", 15, bold=True)
    y += 44
    for r in m[3:]:
        c.text(40, y, r["policy"].replace("gdsf, ", ""), 14)
        c.text(290, y, f"hits {r['hit_pct']:.1f}%", 14, color=QUIET)
        c.text(430, y, f"bytes {r['byte_hit_pct']:.1f}%", 14, color=QUIET)
        c.text(590, y, f"database time {r['db_time_saved_pct']:.1f}%", 14, color=QUIET)
        y += 25


def _inflation_panel(c: Canvas) -> None:
    g = _g("size_and_inflation")
    s = g["stale_favourites"]
    zone(c, 910, 740, 1780, 1250, "4. Why GDSF needs the inflation value L (size_and_inflation.json)", "amber")
    _para(c, 930, 776, f"Every {s['reads_per_phase']:,} reads other items become popular. L rises to the priority of each "
                       "victim, so new items start above old counts.", 830)
    x0, y0, x1, y1 = 1000, 840, 1740, 1040
    xp, yp = _lin(0.6, 5.4, x0, x1), _lin(0, 70, y1, y0)
    _axes(c, x0, y0, x1, y1, [1, 2, 3, 4, 5], [0, 20, 40, 60], xp, yp, lambda v: f"phase {v}", lambda v: f"{v}%")
    for run, kind in zip(s["runs"], ["purple", "red"]):
        pts = [(xp(i + 1), yp(v)) for i, v in enumerate(run["hit_pct_per_phase"])]
        c.line(pts, PAL[kind][0], 3)
        for (px, py), v in zip(pts, run["hit_pct_per_phase"]):
            c.circle(px, py, 4.5, PAL[kind][0])
            if kind == "red" and px > xp(1):
                c.text(px + 8, py - 22, f"{v:.0f}%", 13, color=PAL[kind][0])
    w = s["runs"][0]["hit_pct_per_phase"][-1]
    c.text(xp(5), yp(w) - 26, f"with L: {w:.0f}%", 14, color=PAL["purple"][0], anchor="m")
    c.text(xp(3.1), yp(26), "without L", 14, color=PAL["red"][0], anchor="l")
    f = g["frozen_clock"]["runs"]
    y = _para(c, 930, 1078, "Without L the counts of the first phase are never beaten, and the cache fills with items "
                            "nobody reads.", 830)
    y = _para(c, 930, y + 8, "The clock must also rise when a newcomer is refused. Two items read three times fill a cache; "
                             f"C is then read ten times: {f[0]['hits_on_c']} hits if refusals raise L, "
                             f"{f[1]['hits_on_c']} if only evictions do.", 830)
    lo = g["one_large_or_ten_small"]["policies"]
    _para(c, 930, y + 8, f"Size: one 90 KB item and ten of 10 KB, read in turn, with room for 100 KB. LRU and SIEVE hit "
                         f"{lo[0]['hit_pct']:.0f}%; GDSF keeps the ten small ones and hits {lo[2]['hit_pct']:.0f}% of the "
                         f"reads and {lo[2]['byte_hit_pct']:.0f}% of the bytes.", 830)


def algorithms() -> Canvas:
    c = Canvas(1340, "Cost-aware eviction: victims, one-hit items, value and age",
               "Every number is read from caching-layers/cost-aware-eviction/tests/regression/golden/ (seeded traces).")
    _steps_panel(c)
    _one_hit_panel(c)
    _value_panel(c)
    _inflation_panel(c)
    legend(c, [(KIND[k], NAME[k]) for k in KIND] + [("red", "evicted, or without L")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _comparison_panel(c: Canvas) -> None:
    g = _g("loadtest")
    zone(c, 20, 140, 1200, 640, "1. No policy wins everywhere: hit ratio with 10% of the catalogue in memory (loadtest.json)",
         "blue")
    _para(c, 40, 176, f"{g['reads_per_trace']:,} reads per workload, the same for every policy. A star marks the best.", 1140)
    x0, y0, x1, y1 = 90, 230, 1180, 530
    yp = _lin(0, 75, y1, y0)
    _axes(c, x0, y0, x1, y1, [], [0, 20, 40, 60], lambda v: v, yp, str, lambda v: f"{v}%")
    cells = [r for r in g["cells"] if r["memory_pct_of_catalogue"] == 10]
    loads = list(dict.fromkeys(r["workload"] for r in cells))
    gw = (x1 - x0) / len(loads)
    for i, w in enumerate(loads):
        rows = [r for r in cells if r["workload"] == w]
        best = max(r["hit_pct"] for r in rows)
        for j, r in enumerate(rows):
            stroke, fill = PAL[KIND[r["policy"]]]
            bx = x0 + i * gw + 12 + j * 33
            c.rect(bx, yp(r["hit_pct"]), bx + 28, y1, 3, fill, stroke, 1.6)
            top = f"{r['hit_pct']:.0f}" + ("*" if r["hit_pct"] == best else "")
            c.text(bx + 14, yp(r["hit_pct"]) - 18, top, 12, color=stroke, anchor="m", bold=r["hit_pct"] == best)
        c.text(x0 + i * gw + 12 + 80, y1 + 8, w.replace("mixed sizes and costs", "mixed sizes, costs"), 14, color=INK,
               anchor="m")
    hit = {(r["workload"], r["policy"]): r["hit_pct"] for r in cells}
    shift = _g("failure")["popularity_shift"]
    old = _policy(shift["policies"], "sieve")["old_favourites_in_memory"][-1]
    _para(c, 40, 570, f"SIEVE loses to LRU when popularity shifts ({hit['shifting popularity', 'sieve']:.0f}% against "
                      f"{hit['shifting popularity', 'lru']:.0f}%): {old:,} of its {shift['cache_items']:,} places still hold "
                      f"the old favourites {4 * shift['every_reads']:,} reads later. When every new item is read exactly "
                      f"twice, LRU ({hit['read twice', 'lru']:.0f}%) beats every filter, S3-FIFO "
                      f"({hit['read twice', 's3-fifo']:.0f}%) included.", 1140)


def _lock_panel(c: Canvas) -> None:
    g = _g("loadtest")
    zone(c, 1220, 140, 1780, 640, "2. Work per 100 hits (loadtest.json)", "teal")
    y = _para(c, 1240, 176, "Zipf traffic, 10% in memory. An exclusive lock stops every other reader; a counter write "
                            "does not.", 520)
    rows = [r for r in g["cells"] if r["memory_pct_of_catalogue"] == 10 and r["workload"] == "zipf"]
    y += 12
    for title, key in [("exclusive locks", "exclusive_locks_per_100_hits"),
                       ("counter writes, shared lock", "counter_writes_per_100_hits")]:
        c.text(1240, y, title, 15, bold=True)
        y += 26
        for r in rows:
            c.text(1240, y + 1, NAME[r["policy"]], 14)
            _bar(c, 1350, y, 3.4 * r[key], 18, KIND[r["policy"]], f"{r[key]:.0f}")
            y += 25
        y += 10
    s3 = _policy(rows, "s3-fifo")
    _para(c, 1240, y, f"The FIFO policies pay on eviction instead: {s3['search_steps_per_100_evictions']:.0f} queue "
                      "steps per 100 evictions for S3-FIFO.", 520)


def _scan_panel(c: Canvas) -> None:
    g = _g("failure")["scans"]
    zone(c, 20, 660, 1200, 1210, "3. Failure test: a scan of 10,000 rows against a cache of 2,000 items (failure.json)", "red")
    _para(c, 40, 696, "Hit ratio of the users' reads, per 1,000 reads. The scan reads two rows for each user read and lasts "
                      "5,000 user reads (shaded).", 1140)
    shown = 25
    for k, (x0, x1) in enumerate([(90, 600), (670, 1180)]):
        run = g["runs"][k + 1]
        y0, y1 = 770, 1010
        xp, yp = _lin(-5, 20, x0, x1), _lin(20, 75, y1, y0)
        c.rect(xp(0), y0, xp(5), y1, 0, SHADE)
        _axes(c, x0, y0, x1, y1, [-5, 0, 5, 10, 15, 20], [20, 40, 60], xp, yp, lambda v: f"{v}k", lambda v: f"{v}%")
        c.text(x0, 740, ["each row read once", "each row read twice in a row"][k], 15, bold=True)
        for p in run["policies"]:
            hits = p["hit_pct_per_1000_reads"][:shown]
            c.line([(xp(i - 4.5), yp(v)) for i, v in enumerate(hits)], PAL[KIND[p["policy"]]][0], 3)
    y = 1046
    for x, h in [(40, "reads until back to normal"), (330, "LRU"), (500, "W-TinyLFU"), (670, "SIEVE"), (840, "S3-FIFO"),
                 (1010, "GDSF")]:
        c.text(x, y, h, 14, bold=True)
    for run, label in zip(g["runs"], ["scan alone, at a quiet time", "rows read once, with users", "rows read twice, with users"]):
        y += 25
        c.text(40, y, label, 14)
        for x, p in zip([330, 500, 670, 840, 1010], run["policies"]):
            n = p["reads_to_recover"]
            text = "not in 60,000" if n is None else f"{n:,}"
            c.text(x, y, f"{text} (-{p['worst_drop_pts']:.0f})", 14, color=PAL["red"][0] if n is None else QUIET)
    _para(c, 40, y + 30, "In brackets: the worst drop in points. One bit cannot tell a row read twice from a popular item, so that scan "
                         "hurts SIEVE more than LRU.", 1140)


def _flash_panel(c: Canvas) -> None:
    g = _g("flash_tier")
    zone(c, 1220, 660, 1780, 1210, "4. Flash writes (flash_tier.json)", "green")
    y = _para(c, 1240, 696, f"S3-FIFO with {g['memory_mb']:.1f} MB of memory and {g['flash_mb']:.1f} MB of simulated flash, "
                            f"{g['days']} days. Budget: 3 drive writes per day.", 520)
    y += 8
    for x, h, a in [(1240, "rule", "l"), (1510, "drive writes/day", "r"), (1620, "hits", "r"), (1760, "DB time saved", "r")]:
        c.text(x, y, h, 14, bold=True, anchor=a)
    for r in [r for r in g["runs"] if r["policy"] == "s3-fifo"]:
        y += 26
        c.text(1240, y, r["rule"] + (" + budget" if r["budget"] else ""), 14)
        dwpd = r["drive_writes_per_day"]
        c.text(1510, y, f"{dwpd:.1f}", 14, anchor="r", color=PAL["red"][0] if dwpd > 3.1 else INK)
        c.text(1620, y, f"{r['hit_pct']:.1f}%", 14, anchor="r")
        c.text(1760, y, f"{r['db_time_saved_pct']:.1f}%", 14, anchor="r")
    loss = {r["rule"]: _policy(r["policies"], "s3-fifo") for r in _g("failure")["flash_loss"]["runs"]}
    y = _para(c, 1240, y + 36, "Refusing the first offer writes less and hits more. A budget also favours small items: when "
                               "little credit is left, only they fit.", 520)
    a, b = loss["all"], loss["reread"]
    slow = "not within 60,000" if b["reads_to_recover"] is None else f"{b['reads_to_recover']:,}"
    _para(c, 1240, y + 10, f"Losing the device for 10,000 reads costs {a['worst_drop_pts']:.0f} points. Writing everything, it is "
                           f"back to normal after {a['reads_to_recover']:,} reads; with the rule that writes least, {slow}.",
          520)


def scaling() -> Canvas:
    c = Canvas(1300, "Cost-aware eviction at scale: comparison, locks, scans, flash wear",
               "Virtual clock, seeded traces over 20,000 items. Numbers from "
               "caching-layers/cost-aware-eviction/tests/regression/golden/.")
    _comparison_panel(c)
    _lock_panel(c)
    _scan_panel(c)
    _flash_panel(c)
    legend(c, [(KIND[k], NAME[k]) for k in KIND] + [("red", "over the limit, or not recovered")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
