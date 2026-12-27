"""Diagrams for system-design/search-autocomplete (Python): top-k trie, decay, typos, prefix-range shards.

Every number in the algorithms image is read from the folder's golden files
(``search-autocomplete/tests/regression/golden/*.json``); the small trie is
drawn from the same scores the golden scenario uses, so ``make golden``
followed by a re-render keeps the picture in step with the code.

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "search-autocomplete"


def architecture() -> Canvas:
    built = golden(PATTERN, "ranked_suggestions.json")
    routing = golden(PATTERN, "shard_routing.json")["layouts"]["balanced"]
    bounds = built["boundaries"]

    c = Canvas(990, "Search autocomplete: tries with top-k caches, split by prefix range",
               "search-autocomplete/ (Python). Keystrokes read an immutable snapshot of sharded tries; "
               "searches are logged and a periodic rebuild makes the next snapshot.")
    cl = box(c, 30, 200, 210, 320, "Client", ["search box,", "every keystroke"], "gray")
    api = box(c, 280, 190, 580, 330, "HTTP API", ["http_api.py", "GET /suggest?q=we"], "blue")
    sv = box(c, 650, 190, 960, 330, "AutocompleteService", ["service.py: read the", "current snapshot"], "blue")
    rt = box(c, 650, 420, 960, 560, "PrefixRangeRouter", ["sharding.py: prefix ->", "overlapping ranges;", "typo search (3+): all"], "amber")
    mg = box(c, 280, 420, 580, 560, "merge_ranked", ["suggest.py: best k by", "(-score, fuzzy, query)"], "gray")

    zone(c, 1040, 150, 1780, 640, f"Snapshot: {len(bounds)} shards by prefix range (rebuilt, then swapped)",
         "purple")
    uppers = [*bounds[1:], None]
    shard_boxes = []
    for i, (lo, hi) in enumerate(zip(bounds, uppers)):
        y0 = 195 + i * 110
        rng = f'["{lo}", "{hi}")' if hi is not None else f'["{lo}", end)'
        shard_boxes.append(box(c, 1240, y0, 1760, y0 + 96, f"shard-{i}  {rng}",
                               [f"{routing['queries_per_shard'][i]} queries: trie, top-k cache per node,",
                                "Suggester: exact + one-edit corrections"],
                               "purple", title_size=19, line_size=16))

    zone(c, 30, 700, 1780, 900, "Write path (offline, periodic)", "teal")
    steps = [("Search logged", ["POST /queries,", "normalised"]),
             ("Daily rollups", ["aggregation.py:", "count per (day, query)"]),
             ("Score with decay", ["x 1/2 per day,", "drop if < 5 searches"]),
             ("Pick boundaries", ["balanced by score", "(sharding.py)"]),
             ("Build tries", ["trie.py: top-k", "cache on every node"])]
    prev = None
    for i, (title, lines) in enumerate(steps):
        x0 = 60 + i * 345
        b = box(c, x0, 750, x0 + 300, 870, title, lines, "teal", title_size=20, line_size=17)
        if prev:
            c.arrow([(prev.x1, 810), (b.x0, 810)])
        prev = b

    c.arrow([(cl.x1, 260), (api.x0, 260)])
    c.arrow([(api.x1, 260), (sv.x0, 260)])
    c.arrow([(sv.cx, sv.y1), (sv.cx, rt.y0)], "prefix", at=(sv.cx, 375))
    for b in shard_boxes:
        c.arrow([(rt.x1, 470), (1100, 470), (1100, b.cy), (b.x0, b.cy)])
    c.arrow([(shard_boxes[-1].x0, 605), (430, 605), (430, mg.y1)], "ranked lists from each shard asked",
            at=(800, 605))
    c.arrow([(mg.cx, mg.y0), (mg.cx, 380), (120, 380), (120, cl.y1)], "top k suggestions", at=(260, 380))
    c.arrow([(prev.cx, prev.y0), (prev.cx, 640)], "swap snapshot", at=(prev.cx, 690), dash=True)
    legend(c, [("blue", "read path"), ("amber", "routing and ranking"), ("purple", "snapshot of shards"),
               ("teal", "write path (offline)"), ("gray", "client, merge"), ("arrow", "call"),
               ("dash", "atomic swap")])
    return c


SMALL_LAYOUT = {  # node -> x position (the tree drawn for golden "small" scores)
    "": 300, "c": 200, "d": 450, "ca": 200, "do": 450, "car": 130, "cat": 280, "dog": 400, "doo": 500,
    "card": 20, "care": 130, "cart": 240, "door": 500,
}


def algorithms() -> Canvas:
    topk = golden(PATTERN, "trie_topk.json")
    decay = golden(PATTERN, "decay_scores.json")
    typos = golden(PATTERN, "typo_tolerance.json")
    shards = golden(PATTERN, "shard_routing.json")

    c = Canvas(1620, "Search autocomplete: cached top k, time decay, one-edit typos, range shards",
               "Every number is read from search-autocomplete/tests/regression/golden/ (seeded 7-day query "
               "log, injected clock).")
    blue, green, purple, gray = PAL["blue"], PAL["green"], PAL["purple"], PAL["gray"]

    # 1. Trie with per-node top-k ------------------------------------------------------------
    small = topk["small"]
    zone(c, 20, 140, 880, 660, f"1. Top-{small['k']} cache on every node (trie_topk.json)", "blue")
    scores = small["scores"]
    path = {"", "c", "ca", "car"}
    ys = {d: 210 + d * 62 for d in range(5)}
    for node, x in SMALL_LAYOUT.items():
        if node:
            parent = node[:-1]
            c.line([(SMALL_LAYOUT[parent] + 40, ys[len(parent)] + 16), (x + 40, ys[len(node)] - 16)],
                   blue[0] if node in path else EDGE, 3 if node in path else 2)
    for node, x in SMALL_LAYOUT.items():
        cx, cy = x + 40, ys[len(node)]
        kind = green if node in scores else (blue if node in path else gray)
        c.circle(cx, cy, 16, kind[1], kind[0], 2.5)
        c.text_c(cx, cy, node[-1:] or "*", 16, bold=True)
        if node in scores:
            c.text(cx + 20, cy - 2, f"{node} {scores[node]}", 14, color=QUIET)
    for i, line in enumerate(wrap("Each node keeps the best k of its subtree, so a lookup walks len(prefix) "
                                  "nodes and reads one list. Green: stored queries; blue: the path to car.",
                                  15, 250)):
        c.text(620, 190 + i * 22, line, 15, color=QUIET)
    c.text(40, 520, "node", 16, bold=True)
    c.text(140, 520, "cached top 3", 16, bold=True)
    c.text(480, 520, f"after cat -> {small['set_cat_to']}", 16, bold=True, color=PAL["red"][0])
    for i, node in enumerate(["(root)", "c", "ca", "car"]):
        y = 548 + i * 26
        c.text(40, y, node, 15, color=QUIET)
        c.text(140, y, ", ".join(f"{q} {s}" for q, s in small["path_before"][node]), 15)
        after = small["path_after"][node]
        changed = after != small["path_before"][node]
        c.text(480, y, ", ".join(f"{q} {s}" for q, s in after), 15, bold=changed)

    # 2. Cost ----------------------------------------------------------------------------------
    voc = topk["vocabulary"]
    st = voc["stats"]
    zone(c, 900, 140, 1780, 660, "2. Nodes visited per lookup: cached list vs subtree scan", "blue")
    c.text(920, 176, f"{st['queries']} queries, {st['nodes']} trie nodes; caches hold {st['cached_entries']} "
                     f"entries (k = {st['k']})", 16, color=QUIET)
    top_scan = max(r["scan_nodes"] for r in voc["costs"])
    for i, r in enumerate(voc["costs"]):
        y = 214 + i * 50
        label = f'"{r["prefix"]}"'
        c.text(920, y + 8, label, 16, bold=True, mono=True)
        for j, (key, kind) in enumerate([("cached_nodes", "blue"), ("scan_nodes", "gray")]):
            v = r[key]
            L = max(3, 520 * v / top_scan)
            c.rect(1060, y + j * 22, 1060 + L, y + j * 22 + 18, 3, PAL[kind][1], PAL[kind][0], 1.5)
            c.text(1068 + L, y + j * 22, f"{v}", 14, color=QUIET)
    c.text(920, 214 + len(voc["costs"]) * 50, "Blue: cached lookup (prefix walk). Gray: scan of the whole subtree.",
           15, color=QUIET)

    # 3. Decay -----------------------------------------------------------------------------------
    zone(c, 20, 690, 880, 1150, "3. Time decay, half-life one day (decay_scores.json)", "teal")
    log = decay["log"]
    c.text(40, 726, f"{log['lines']:,} log lines -> {log['distinct_normalized']} distinct after normalising "
                    f"-> {log['kept_min_count_5']} kept (>= 5 searches)", 16, color=QUIET)
    per_day = decay["per_day_counts"]
    series = [("world cup final", "amber"), ("weather radar", "purple")]
    top = max(max(per_day[q]) for q, _ in series)
    base = 915
    c.line([(60, base), (560, base)], EDGE, 2)
    for d in range(7):
        gx = 70 + d * 70
        for j, (q, kind) in enumerate(series):
            v = per_day[q][d]
            h = 110 * v / top
            if v:
                c.rect(gx + j * 26, base - h, gx + j * 26 + 22, base, 3, PAL[kind][1], PAL[kind][0], 2)
                c.text_c(gx + j * 26 + 11, base - h - 12, f"{v}", 13, bold=True)
        c.text_c(gx + 24, base + 16, f"day {d + 1}", 14, color=QUIET)
    c.text(60, 750 + 6, "searches per day:", 15, bold=True)
    for j, (q, kind) in enumerate(series):
        chip(c, 220 + j * 180, 748, q, kind, size=14, h=28)
    weights = decay["one_search_weight_by_age_days"]
    c.text(600, 770, "1 search, by age:", 15, bold=True)
    for i, w in enumerate(weights):
        c.text(600, 798 + i * 24, f"{i} day{'' if i == 1 else 's'} old", 14, color=QUIET)
        c.text(820, 798 + i * 24, f"{w:,}", 14, anchor="r")
    pw = decay["prefix_w"]
    c.text(40, 955, 'Suggestions for "w" on day 7', 16, bold=True)
    for col, (label, rows) in enumerate([("plain count (x1000)", pw["plain"]), ("decayed score", pw["decayed"])]):
        x = 40 + col * 420
        c.text(x, 982, label, 15, bold=True, color=QUIET)
        for i, (q, v) in enumerate(rows):
            hl = q in ("world cup final", "weather radar")
            c.text(x, 1006 + i * 25, f"{i + 1}. {q}", 15, bold=hl)
            c.text(x + 380, 1006 + i * 25, f"{v:,}", 15, anchor="r", color=QUIET)

    # 4. Typos -----------------------------------------------------------------------------------
    zone(c, 900, 690, 1780, 1150, "4. One typo: trie walk vs every variant (typo_tolerance.json)", "amber")
    c.text(920, 726, f"Corrections are scored / {typos['fuzzy_penalty']}; prefixes shorter than "
                     f"{typos['min_length']} are not corrected.", 16, color=QUIET)
    heads = [(920, "typed"), (1050, "found within 1 edit"), (1290, "top suggestion"), (1500, "nodes walked / variants")]
    for x, h in heads:
        c.text(x, 760, h, 15, bold=True)
    cases = ["amzon", "wetaher", "veather", "yotube", "netflx", "pyhton", "weatherr", "qqqq"]
    for i, typed in enumerate(cases):
        r = typos["cases"][typed]
        y = 792 + i * 40
        c.text(920, y, typed, 15, mono=True)
        found = [p for p, e in r["within_one_edit"].items() if e]
        shown = f"{found[0]} (+{len(found) - 1} more)" if len(found) > 1 else (found[0] if found else "(none)")
        c.text(1050, y, shown, 15, color=INK if found else QUIET)
        sug = r["suggestions"][0][0] if r["suggestions"] else "-"
        c.text(1290, y, sug, 15, bold=bool(r["suggestions"]))
        walked, naive = r["trie_nodes_visited"], r["naive_variants"]
        L1, L2 = 180 * walked / 460, 180 * naive / 460
        c.rect(1500, y, 1500 + L1, y + 12, 3, PAL["amber"][1], PAL["amber"][0], 1.5)
        c.rect(1500, y + 14, 1500 + L2, y + 26, 3, gray[1], gray[0], 1.5)
        c.text(1690, y + 4, f"{walked} / {naive}", 14, color=QUIET)
    c.text(920, 1118, "Amber: trie nodes the walk visited. Gray: strings one edit away (lookups the naive way).",
           14, color=QUIET)

    # 5. Shards ------------------------------------------------------------------------------------
    zone(c, 20, 1180, 1780, 1540, f"5. Four range shards, {shards['keystrokes']:,} keystrokes, exact lookups "
                                  "only (shard_routing.json)", "purple")
    layouts = [("equal_letters", "Equal letter ranges"), ("balanced", "Balanced by score")]
    for row, (key, title) in enumerate(layouts):
        lay = shards["layouts"][key]
        load = lay["keystroke_load"]
        y = 1230 + row * 160
        c.text(40, y, title, 18, bold=True)
        c.text(40, y + 28, f"max / mean load {load['max_over_mean_x100'] / 100:.2f}", 15, color=QUIET)
        c.text(40, y + 52, f"{load['fanned_out']:,} requests asked 2+ shards", 15, color=QUIET)
        c.text(40, y + 76, f"{sum(load['per_shard']):,} shard requests in all", 15, color=QUIET)
        typo = lay["keystroke_load_with_typo_search"]
        c.text(40, y + 100, f"({sum(typo['per_shard']):,} with typo search on)", 15, color=QUIET)
        bounds = lay["boundaries"]
        uppers = [*bounds[1:], None]
        top_load = max(max(shards["layouts"][k]["keystroke_load"]["per_shard"]) for k, _ in layouts)
        for i, (lo, hi) in enumerate(zip(bounds, uppers)):
            x0 = 400 + i * 345
            rng = f'["{lo}", "{hi}")' if hi is not None else f'["{lo}", end)'
            c.rect(x0, y - 4, x0 + 330, y + 120, 12, purple[1], purple[0], 2)
            c.text(x0 + 14, y + 4, rng, 15, bold=True, mono=True)
            c.text(x0 + 14, y + 30, f"{lay['queries_per_shard'][i]} queries", 15, color=QUIET)
            v = load["per_shard"][i]
            L = 300 * v / top_load
            c.rect(x0 + 14, y + 62, x0 + 14 + L, y + 86, 4, blue[1], blue[0], 2)
            c.text(x0 + 14, y + 92, f"{v:,} requests", 15)
    legend(c, [("green", "stored query"), ("blue", "cached path / requests"), ("gray", "full scan / variants"),
               ("amber", "world cup final / trie walk"), ("purple", "weather radar / shard"),
               ("teal", "decay")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}
