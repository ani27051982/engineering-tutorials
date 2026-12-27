"""Third diagram of system-design/search-autocomplete (Python): running autocomplete at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the search-autocomplete lesson,
next to the architecture and algorithms images drawn by
``search-autocomplete.py``. Every number is read from
search-autocomplete/tests/regression/golden/load_simulation.json and
index_lifecycle.json, so ``make golden`` followed by a re-render keeps the
picture in step with the code.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, INK, PAL, QUIET, Canvas, box, golden, legend, line_height, zone

PATTERN = "search-autocomplete"

GRID = (226, 232, 240)


def _sim():
    return golden(PATTERN, "load_simulation.json")


def _latency_panel(c: Canvas) -> None:
    sim = _sim()
    wl = sim["workload"]
    rows = sim["latency"]
    zone(c, 20, 140, 890, 660, "1. Latency a user sees, one slow replica (load_simulation.json)", "blue")
    c.text(40, 176, f"{wl['searches_per_s']:.0f} searches/s, {wl['requests_per_search']} requests per search, "
                    f"index of {wl['index_queries']} queries; one replica pauses 100 ms every 2 s", 15, color=QUIET)
    bx0, bx1 = 430, 790
    peak = max(r["latency_ms"]["p999"] for r in rows)
    top = math.ceil(peak / 50) * 50
    B = lambda v: bx0 + (bx1 - bx0) * v / top  # noqa: E731
    y0 = 214
    for v in range(0, top + 1, 50):
        c.line([(B(v), y0 - 6), (B(v), y0 + 5 * 76 - 10)], GRID if v else EDGE, 1.5)
        c.text_c(B(v), y0 + 5 * 76 + 4, f"{v} ms", 14, color=QUIET)
    for i, r in enumerate(rows):
        y = y0 + i * 76
        name = r["config"]["name"]
        c.text(40, y + 2, name, 16, bold=True)
        c.text(40, y + 26, f"edge hit {r['edge_hit_ratio'] * 100:.1f}%, origin p99 "
                           f"{r['origin_latency_ms']['p99']:.0f} ms, hedged {r['hedged_pct']:.1f}%", 14, color=QUIET)
        for j, (key, kind) in enumerate((("p99", "blue"), ("p999", "amber"))):
            v = r["latency_ms"][key]
            stroke, fill = PAL["red" if key == "p999" and v > 100 else kind]
            yy = y + j * 26
            c.rect(bx0, yy, B(v), yy + 22, 3, fill, stroke, 1.6)
            c.text(B(v) + 8, yy + 2, f"{'p99.9' if key == 'p999' else 'p99'} {v:.0f}", 14, color=QUIET)
    c.text(40, 640 - line_height(15), "Edge cache: about half the keystrokes never reach the origin. Hedging "
                                      "after the shard p95 hides the pause.", 15, color=QUIET)


def _client_panel(c: Canvas) -> None:
    rows = _sim()["client"]
    zone(c, 910, 140, 1780, 660, "2. Requests per search, by search-box policy", "teal")
    c.text(930, 176, "The same typing sessions replayed under each policy (each row adds one rule)", 15,
           color=QUIET)
    bx0, bx1 = 1240, 1700
    peak = rows[0]["per_search"]
    for i, r in enumerate(rows):
        y = 220 + i * 72
        c.text(930, y + 6, r["policy"], 17, bold=True)
        end = bx0 + (bx1 - bx0) * r["per_search"] / peak
        stroke, fill = PAL["gray" if i == 0 else "teal"]
        c.rect(bx0, y, end, y + 34, 4, fill, stroke, 2)
        c.text(end + 10, y + 6, f"{r['per_search']:.2f}", 16, bold=True)
        c.text(930, y + 32, f"{r['requests']:,} requests", 14, color=QUIET)
    saved = 100 - 100 * rows[3]["per_search"] / rows[0]["per_search"]
    c.text(930, 640 - line_height(15), f"Debounce, browser cache and dead prefixes cut {saved:.0f}% of requests "
                                       "before any server work.", 15, color=QUIET)


def _partition_panel(c: Canvas) -> None:
    part = _sim()["partitioning"]
    four = part["layouts"]["4"]
    sixteen = part["layouts"]["16"]["balanced by traffic"]
    share = part["first_letter_share_pct"]
    zone(c, 20, 680, 890, 1200, "3. Prefix ranges on 4 shards: origin req/s per range", "amber")
    c.text(40, 716, f"First letters are not equal: 'w' {share['w']}% of keystrokes, 'a' {share['a']}%, "
                    f"'x' {share['x']}%", 15, color=QUIET)
    order = ["equal letters", "balanced by score", "balanced by traffic"]
    peak = max(max(four[n]["qps"]) for n in order)
    base_y, h = 990, 190
    for k, name in enumerate(order):
        lay = four[name]
        x0 = 44 + k * 282
        c.text(x0, 750, name, 16, bold=True)
        c.text(x0, 774, f"skew {lay['skew_x100'] / 100:.2f}, scatter {lay['scatter_pct']:.0f}%", 14, color=QUIET)
        c.line([(x0 - 6, base_y), (x0 + 248, base_y)], EDGE, 2)
        bounds = lay["boundaries"]
        for i, q in enumerate(lay["qps"]):
            bx = x0 + i * 66
            top = base_y - h * q / peak
            kind = "red" if q == max(lay["qps"]) and lay["skew_x100"] > 150 else "amber"
            stroke, fill = PAL[kind]
            c.rect(bx, top, bx + 44, base_y, 3, fill, stroke, 1.6)
            c.text_c(bx + 22, top - 14, str(q), 14)
            c.text_c(bx + 22, base_y + 16, repr(bounds[i]) if bounds[i] else "start", 12, color=QUIET, mono=True)
    hot = max(range(len(sixteen["qps"])), key=lambda i: sixteen["qps"][i])
    c.text(40, 1040, "Score-balanced ranges cut inside words ('weather t'), so short prefixes ask two shards.", 15)
    c.text(40, 1068, "Traffic-balanced ranges cut between letters: no scatter, close to even load.", 15)
    c.text(40, 1110, f"16 shards: the hot range {sixteen['boundaries'][hot]!r} still takes {sixteen['qps'][hot]} "
                     f"req/s, so the replica plan gives it {sixteen['replicas'][hot]} of "
                     f"{sum(sixteen['replicas'])} replicas.", 15, bold=True)
    c.text(40, 1180 - line_height(15), "A hot key is not split further: it gets more replicas (and the edge cache "
                                       "absorbs 1-letter prefixes).", 15, color=QUIET)


def _freshness_panel(c: Canvas) -> None:
    rows = _sim()["freshness"]
    zone(c, 910, 680, 1780, 1200, "4. Freshness: seconds until a breaking query is suggested", "purple")
    c.text(930, 716, "A new query bursts at 1 search/s; when do 1, 2, 3 and 4+ letter prefixes first show it?",
           15, color=QUIET)
    cols = [("1", 1270), ("2", 1375), ("3", 1480), ("4+", 1585)]
    c.text(930, 756, "configuration", 15, bold=True)
    for key, x in cols:
        c.text(x + 45, 756, f"{key} char{'s' if key != '1' else ''}", 15, bold=True, anchor="m")
    c.text(1728, 756, "shown", 15, bold=True, anchor="m")
    for i, r in enumerate(rows):
        y = 790 + i * 92
        name = r["config"]["name"]
        c.text(930, y + 18, name, 15, bold=True)
        for key, x in cols:
            v = r["first_seen_s"][key]
            kind = "gray" if v is None else ("green" if v < 90 else ("amber" if v < 600 else "red"))
            stroke, fill = PAL[kind]
            c.rect(x, y, x + 90, y + 56, 8, fill, stroke, 2)
            c.text_c(x + 45, y + 28, "never" if v is None else f"{v:,.0f} s", 16, bold=True)
        c.text(1728, y + 18, f"{r['shown_pct']:.0f}%", 16, anchor="m")
    c.text(930, 1084, "Trending counts distinct users per minute and is merged at query time, so it needs no "
                      "rebuild.", 15)
    c.text(930, 1112, "The edge TTL (5 min / 2 min / 1 min by prefix length) delays short prefixes.", 15)
    c.text(930, 1180 - line_height(15), "'shown' = share of keystrokes of the burst query that were offered it "
                                        "as a suggestion.", 15, color=QUIET)


def _lifecycle_panel(c: Canvas) -> None:
    life = golden(PATTERN, "index_lifecycle.json")
    zone(c, 20, 1220, 1780, 1600, "5. The life of an index (index_lifecycle.json)", "green")
    steps = []
    for d in life["deploys"]:
        v, res = d["version"], d["result"]
        if res == "rejected":
            why = "lost half its input" if "shrank" in d["problems"][0] else "built from older logs"
            steps.append((f"v{v} refused", [why, "v2 keeps serving"], "red"))
        elif res == "rolled_back_to":
            steps.append((f"rollback to v{v}", ["one flip: v2 is", "still in the other slot"], "amber"))
        elif v == 1:
            steps.append(("v1 serving", [f"{life['v1']['queries']} queries", "7 days of log"], "green"))
        elif v == 2:
            steps.append(("v2 serving", [f"{life['v2']['queries']} queries,", "bot query got in"], "green"))
        elif v == life["forced"]["version"]:
            steps.append((f"v{v} forced", ["no checks: every", "score equal"], "amber"))
        else:
            steps.append((f"v{v} serving", [f"{life['v6']['queries']} queries,", "blocked query left out"], "green"))
    w, gap = 211, 40
    x = 40
    for i, (title, lines, kind) in enumerate(steps):
        b = box(c, x, 1262, x + w, 1392, title, lines, kind, title_size=18, line_size=15)
        if i + 1 < len(steps):
            c.arrow([(b.x1, b.cy), (b.x1 + gap, b.cy)])
        x += w + gap
    burst = life["burst"]
    rp = life["rolling_vs_pinned"]
    roll = rp["rolling_half_restarted"]
    lines = [
        (f"Burst: {len(burst['trending'])} trending query ('{burst['trending'][0]['query']}', "
         f"{burst['trending'][0]['users']} users) shown on v1 a minute later; "
         f"{burst['bot_accounts']} bot accounts with {burst['bot_searches']} searches did not trend.", INK),
        (f"Blocking the bot query at query time purged {life['block_at_query_time']['purged_edge_answers']} "
         "cached answer at once; the next build (v6) left it out of the index.", INK),
        (f"Rolling restart with moved shard ranges: {roll['mixed_answers']} of {rp['prefixes_checked']} prefixes "
         f"answered from neither version (e.g. '{roll['example']['prefix']}' gave nothing).", PAL["red"][0]),
        (f"Pinned blue-green deploy: {rp['pinned']['mixed_while_loading']} while loading, "
         f"{rp['pinned']['mixed_after_flip']} after the flip.", PAL["green"][0]),
    ]
    for i, (s, color) in enumerate(lines):
        c.text(40, 1416 + i * 34, s, 16, color=color, bold=color != INK)
    c.text(40, 1580 - line_height(15), "A deploy does not purge the edge (answers may be one TTL old); a rollback "
                                       "does, because those answers came from the bad build.", 15, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1700, "Search autocomplete at scale: latency, client, partitions, freshness, deploys",
               "Numbers read from search-autocomplete/tests/regression/golden/: seeded keystroke traffic replayed "
               "on a virtual clock, and a scripted index lifecycle.")
    _latency_panel(c)
    _client_panel(c)
    _partition_panel(c)
    _freshness_panel(c)
    _lifecycle_panel(c)
    legend(c, [("blue", "p99"), ("amber", "p99.9 / imbalance / slower"), ("teal", "client policy"),
               ("green", "serving / fresh"), ("red", "refused / over 100 ms / mixed versions"),
               ("gray", "baseline"), ("arrow", "next deploy")])
    return c


DIAGRAMS = {"scaling": scaling}
