"""Diagrams of system-design/caching-layers/query-result-caching (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
caching-layers/query-result-caching/tests/regression/golden/*.json, so the
images show what the lesson code produced: the rows a tag misses and the
price range that catches them, the store race, in-place updates with their
fallback, the cost of group versions, the strategy comparison, the write
burst, matching cost, placement on nodes and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "caching-layers/query-result-caching"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _table(c: Canvas, x, y, heads, rows, step=30, size=15):
    """``heads`` is [(x offset, title)]; each row is (kind of its first chip, cells)."""
    for dx, title in heads:
        c.text(x + dx, y, title, size - 1, bold=True)
    for kind, cells in rows:
        y += step
        chip(c, x, y - 4, cells[0], kind, size=size - 1, h=27, pad=8)
        for (dx, _), cell in zip(heads[1:], cells[1:]):
            c.text(x + dx, y, cell, size)
    return y + step


def _results():
    return {r["config"]: r for r in _g("load_test")["results"]}


def _page(rows):
    """["1:2000", ...] as "1, 13, 2"."""
    return ", ".join(r.split(":")[0] for r in rows)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    lt = _g("load_test")
    res, w = _results(), lt["workload"]
    burst = _g("write_burst")["burst"]
    c = Canvas(1310, "Query-result cache: which cached lists does this write change?",
               "caching-layers/query-result-caching/ (Node.js 22, standard library). Every arrow is code in this folder.")
    zone(c, 20, 130, 290, 930, "Clients", "gray")
    zone(c, 320, 130, 1290, 930, "Service", "blue")
    zone(c, 1320, 130, 1780, 930, "Database (simulated latency)", "amber")

    readers = box(c, 40, 235, 270, 385, "Readers", ["GET /products", "GET /products/count"], "gray",
                  title_size=20, line_size=16)
    writers = box(c, 40, 455, 270, 610, "Writers", ["POST, PATCH, DELETE", "/products"], "gray",
                  title_size=20, line_size=16)
    ops = box(c, 40, 680, 270, 890, "Operators", ["GET /metrics", "GET /_cache/explain:", "what an entry needs",
                                                  "GET /_cache/verify:", "the oracle"], "gray", title_size=20,
              line_size=16)
    api = box(c, 350, 235, 570, 890, "HTTP API", ["one key per query:", "defaults filled in,", "parameters checked", "",
                                                  "X-Cache, X-Lsn,", "X-Stale-Ms;", "X-Min-Lsn to read", "your own write",
                                                  "", "metrics, JSON logs"],
              "blue", title_size=20, line_size=16)
    look = box(c, 650, 235, 930, 385, "Lookup", ["fresh: answer", f"stale up to {burst['maxStaleMs']} ms: answer,",
                                                 "rebuild behind", "else: load"], "blue", title_size=20, line_size=16)
    load = box(c, 1000, 235, 1260, 385, "Loader", ["one load per key,", f"at most {burst['maxLoads']} at once"], "blue",
               title_size=20, line_size=16)
    entries = box(c, 650, 455, 930, 610, "Cached results", ["the answer and its LSN,", "what it depends on,",
                                                              "stale since when;", "LRU and TTL"], "teal",
                  title_size=20, line_size=16)
    store = box(c, 1000, 455, 1260, 610, "Store check", ["did a change overtake", "this answer on its way?",
                                                         "then it is not fresh"], "purple", title_size=20, line_size=16)
    index = box(c, 650, 680, 930, 890, "Range index", ["one per category:", "which cached queries",
                                                       "contain this price?", "then compare with", "the page boundary"],
                "teal", title_size=20, line_size=16)
    engine = box(c, 1000, 680, 1260, 890, "Invalidation engine", ["old and new image", "of every changed row,",
                                                                  "in LSN order;", "a gap clears the cache"], "purple",
                 title_size=19, line_size=16)
    table = box(c, 1350, 235, 1750, 480, "products", ["indexes per category:", "(price, id) and (rating, id)",
                                                      "filter, order, limit, count", "each commit gets the next LSN",
                                                      f"{burst['dbSlots']} read connections"], "amber",
                title_size=22, line_size=17)
    feed = box(c, 1350, 680, 1750, 890, "Change feed", ["every commit with the row", "before and after,",
                                                        f"in order, {burst['feedDelayMs']} ms later"], "amber",
               title_size=22, line_size=17)

    for b in (readers, writers, ops):
        c.arrow([(b.x1, b.cy), (api.x0, b.cy)])
    c.arrow([(api.x1, look.cy), (look.x0, look.cy)])
    c.text_c((api.x1 + look.x0) / 2 - 4, look.cy - 18, "read", 17, color=QUIET)
    c.arrow([(api.cx, api.y0), (api.cx, 200), (table.cx, 200), (table.cx, table.y0)],
            "writes go straight to the table", at=(955, 200), label_size=17)
    c.arrow([(look.x1, look.cy), (load.x0, load.cy)])
    c.text_c((look.x1 + load.x0) / 2 - 4, load.cy - 18, "miss", 17, color=QUIET)
    c.arrow([(look.cx, look.y1), (entries.cx, entries.y0)], both=True)
    c.arrow([(load.x1, load.cy), (table.x0, load.cy)], both=True)
    c.arrow([(load.cx, load.y1), (store.cx, store.y0)])
    c.text(load.cx + 14, 409, "answer", 17, color=QUIET)
    c.arrow([(store.x0, store.cy), (entries.x1, entries.cy)])
    c.text_c((store.x0 + entries.x1) / 2 + 4, store.cy - 18, "keep", 17, color=QUIET)
    c.arrow([(table.cx, table.y1), (feed.cx, feed.y0)], "commits", label_size=17)
    c.arrow([(feed.x0, feed.cy), (engine.x1, engine.cy)])
    c.arrow([(engine.x0, engine.cy), (index.x1, index.cy)])
    c.text_c((engine.x0 + index.x1) / 2 + 4, engine.cy - 18, "row", 17, color=QUIET)
    c.arrow([(index.cx, index.y0), (entries.cx, entries.y1)])
    c.text(index.cx + 14, 634, "drop, mark stale or repair", 17, color=QUIET)
    c.arrow([(engine.cx, engine.y0), (store.cx, store.y1)])
    c.text(engine.cx + 14, 634, "recent changes", 17, color=QUIET)

    zone(c, 20, 1010, 1780, 1190,
         f"Measured with the same {res['no cache']['reads']:,} reads and {res['no cache']['writes']:,} writes in "
         f"{w['durationMs'] // 1000} s (load_test.json)", "green")
    c.arrow([(engine.cx, engine.y1), (engine.cx, 1010)], color=PAL["green"][0], dash=True)
    c.text(engine.cx + 14, 959, "one run per rule for what a write makes wrong (strategies.js)", 17, color=QUIET)
    rows = ("TTL only, 10 s", "row tags", "group versions", "range tags, index", "in place, headroom 5")
    for i, name in enumerate(rows):
        r, x = res[name], 45 + i * 345
        chip(c, x, 1050, name, "red" if r["wrongAnswers"] else "green", size=16, h=32, bold=True)
        c.text(x, 1092, f"hit ratio {r['hitPct']:g}%", 16)
        c.text(x, 1118, f"wrong answers {r['wrongAnswers']:,}", 16, bold=r["wrongAnswers"] > 0)
        c.text(x, 1144, f"database queries {r['dbQueries']:,}", 16)
    legend(c, [("blue", "read path"), ("teal", "what the cache keeps"), ("purple", "keeps it right"), ("amber", "database side"),
               ("gray", "clients"), ("green", "measured, no wrong answer"), ("red", "measured, wrong answers"),
               ("arrow", "data flow"), ("dash-green", "measured result")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _axis_panel(c: Canvas) -> None:
    tags = _g("missing_row")["tags"]["shoes, 3 cheapest"]
    first = _g("missing_row")["steps"][0]
    zone(c, 20, 130, 890, 560, "1. The row that was not there (missing_row.json)", "red")
    c.text(40, 172, "Cached: the 3 cheapest shoes. Then product 13 arrives at 25.00.", 16)
    x0, scale, y = 70, 780 / 6000, 300
    lo, hi = tags["priceRange"]
    stroke, fill = PAL["green"]
    c.rect(x0 + lo * scale, y - 44, x0 + hi * scale, y + 14, 8, fill, stroke, 2)
    c.text(x0 + 10, y - 40, f"range tag: any price from {lo} to {hi / 100:.2f}", 14, color=stroke)
    c.line([(x0, y), (x0 + 6000 * scale, y)], PAL["gray"][0], 2)
    for t in range(0, 6001, 1000):
        c.text(x0 + t * scale, y + 62, f"{t // 100}.00", 13, color=QUIET, anchor="m")
    others = _g("missing_row")["tags"]["shoes, 40.00 to 80.00"]["answer"]
    for r in tags["answer"] + others[1:2]:
        rid, price = r.split(":")
        kind = "blue" if r in tags["answer"] else "gray"
        c.circle(x0 + int(price) * scale, y, 9, PAL[kind][0])
        c.text(x0 + int(price) * scale, y + 18, f"row {rid}", 14, anchor="m", bold=kind == "blue")
    new = next(r for r in first["wrong"][0]["right"] if r not in tags["answer"])
    nx = x0 + int(new.split(":")[1]) * scale
    c.circle(nx, y, 9, PAL["red"][0])
    c.text(nx, y + 40, "row 13, new", 14, anchor="m", bold=True, color=PAL["red"][0])
    c.text(x0 + hi * scale + 10, y - 40, "page boundary: row 3", 14, color=QUIET)
    y = 392
    c.text(40, y, f"Row tags know rows {', '.join(map(str, tags['rowIds']))}. Nothing names row 13, so nothing is cleared:", 15)
    wrong = first["wrong"][0]
    chip(c, 40, y + 28, f"cached: {_page(wrong['cached'])}", "red", size=15, h=30)
    chip(c, 230, y + 28, f"right: {_page(wrong['right'])}", "green", size=15, h=30)
    count = first["wrong"][1]
    chip(c, 420, y + 28, f"count in stock, cached: {count['cached']}", "red", size=15, h=30)
    chip(c, 680, y + 28, f"right: {count['right']}", "green", size=15, h=30)
    _para(c, 40, y + 76, "The range tag remembers the question instead of the rows: category, price range and the last "
                         "row of the page. 25.00 is inside, so both results are cleared.", 830, 15)


def _images_panel(c: Canvas) -> None:
    r = _g("range_tags")
    zone(c, 910, 130, 1780, 560, "2. Match the old and the new image (range_tags.json)", "green")
    c.text(930, 172, "Range tags, one write at a time. Every cached answer was right after each one.", 15)
    y = 202
    for s in r["leaving"]["steps"]:
        c.text(930, y, s["write"], 15, bold=True)
        cleared = s["cleared"]
        x = 950
        c.text(x, y + 26, "clears", 14, color=QUIET)
        x += 60
        for name in cleared or ["nothing"]:
            short = name.replace("shoes, ", "").replace("count in stock", "count").replace("bags, best rated 2", "best bags")
            b = chip(c, x, y + 22, short, "green" if cleared else "gray", size=14, h=27, pad=9)
            x = b.x1 + 10
        y += 58
    y += 4
    c.text(930, y, f"Wrong cached answers over {r['halfBlind'][0]['writes']} random writes when the engine looks at:", 15, bold=True)
    y += 28
    top = max(h["wrongAnswers"] for h in r["halfBlind"])
    for h in r["halfBlind"]:
        c.text(930, y + 2, h["images"], 14)
        _bar(c, 1080, y, 450 * h["wrongAnswers"] / top, 21, "red" if h["wrongAnswers"] else "green", str(h["wrongAnswers"]), 14)
        y += 27


def _race_panel(c: Canvas) -> None:
    runs = _g("store_race")["runs"]
    zone(c, 20, 580, 890, 1010, "3. The old read that is stored too late (store_race.json)", "purple")
    x0, scale, y = 60, 142, 655
    arrive = runs[0]["timeline"][2]
    c.line([(x0, y), (x0 + 5.6 * scale, y)], PAL["gray"][0], 2)
    for t, kind, title, note in [
            (0, "blue", "0 ms: read starts", f"snapshot LSN {runs[0]['timeline'][0]['snapshot']}"),
            (2, "amber", "2 ms: row 1 moves to 95.00", "nothing cached yet, nothing to clear"),
            (arrive["atMs"], "blue", f"{arrive['atMs']} ms: the answer arrives", f"{_page(arrive['answer'])}, already wrong")]:
        c.circle(x0 + t * scale, y, 9, PAL[kind][0])
        c.text(x0 + t * scale - 8, y + 16, title, 14, bold=True)
        c.text(x0 + t * scale - 8, y + 37, note, 14, color=QUIET)
    y = 735
    rows = []
    for r in runs:
        nxt = r["timeline"][3]
        rows.append(("red" if r["nextReaderWrong"] else "green",
                     [r["name"].replace(" (key fixed before the read)", ""), f"{_page(nxt['answer'])} ({nxt['source']})",
                      "still wrong" if r["wrongAfter59s"] else "right"]))
    y = _table(c, 40, y, [(0, "configuration"), (430, "next reader gets"), (650, "after 59 s")], rows, step=38)
    _para(c, 40, y + 2, f"Right answer: {_page(runs[0]['right'])}. The store check compares the answer's LSN with the last change applied, and tests "
                        "every change in between. In place replays them. A group version works because the key was fixed "
                        "before the read.", 830, 15, step=20)


def _inplace_panel(c: Canvas) -> None:
    d = _g("in_place")
    zone(c, 910, 580, 1780, 1010, "4. Repair the answer, or ask again (in_place.json)", "teal")
    c.text(930, 620, "The 3 cheapest shoes, kept up to date without a query. (q) = had to ask the database.", 14, color=QUIET)
    h0, h2 = d["traces"]
    y = 650
    for dx, t in [(0, "write"), (500, f"headroom {h0['headroom']}"), (680, f"headroom {h2['headroom']}")]:
        c.text(930 + dx, y, t, 14, bold=True)
    for a, b in zip(h0["steps"], h2["steps"]):
        y += 31
        c.text(930, y, a["write"].split(":")[0] + ": " + a["write"].split(": ")[1], 14)
        for dx, s in ((500, a), (680, b)):
            miss = s["pageFrom"] == "miss"
            chip(c, 930 + dx, y - 5, _page(s["page"]) + (" (q)" if miss else ""), "amber" if miss else "green", size=14, h=27, pad=9)
    y += 42
    sweep = d["headroomSweep"]
    c.text(930, y, f"Extra rows kept per page, and requeries over {sweep[0]['writes']:,} writes to one category:", 15, bold=True)
    y += 28
    top = sweep[0]["requeries"]
    for h in [s for s in sweep if s["headroom"] in (0, 1, 2, 5, 10)]:
        c.text(930, y + 1, f"{h['headroom']} extra", 14)
        _bar(c, 1010, y, 560 * h["requeries"] / top, 19, "amber" if h["requeries"] > 60 else "green", str(h["requeries"]), 13)
        y += 24


def _groups_panel(c: Canvas) -> None:
    d = _g("group_versions")
    zone(c, 20, 1030, 1780, 1250, "5. A version counter per category: right, but it clears too much (group_versions.json)", "amber")
    t = d["trace"]
    y = 1072
    c.text(40, y, "Key of \"the 3 cheapest shoes\" ends in the version of shoes:", 15, bold=True)
    for s in t[1:4]:
        y += 34
        chip(c, 40, y, f"shoes @{s['key'].split('@')[1]}", "amber" if s["source"] == "miss" else "green", size=14, h=27, pad=9)
        c.text(150, y + 3, f"{s['source']}: {s['step']}", 15)
    _para(c, 40, y + 38, "The dearest shoe is not on the page, and still the page is asked for again.", 640, 14)
    x = 760
    c.text(x, 1072, "Hit ratio as writes become more frequent (no wrong answers in either):", 15, bold=True)
    y = 1102
    for s in d["byWriteShare"]:
        c.text(x, y + 6, f"{s['readsPerWrite']:,} reads per write", 14)
        _bar(c, x + 180, y, 2.4 * s["groups"]["hitPct"], 26, "amber", f"groups {s['groups']['hitPct']:g}%", 14)
        _bar(c, x + 580, y, 2.4 * s["ranges"]["hitPct"], 26, "green", f"ranges {s['ranges']['hitPct']:g}%", 14)
        y += 34


def algorithms() -> Canvas:
    c = Canvas(1335, "How a write finds the results it changes", "Each panel is a worked example from the lesson's golden files. "
                                                                 "Products are shown by their id.")
    _axis_panel(c)
    _images_panel(c)
    _race_panel(c)
    _inplace_panel(c)
    _groups_panel(c)
    legend(c, [("green", "right, or no query needed"), ("red", "wrong answer"), ("amber", "right, at the cost of a query"),
               ("gray", "not affected"), ("blue", "rows of the page, the read")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _simulation_panel(c: Canvas) -> None:
    lt = _g("load_test")
    w = lt["workload"]
    zone(c, 20, 130, 1190, 610, "1. The same traffic against every strategy (load_test.json)", "purple")
    c.text(40, 170, f"{lt['results'][0]['reads']:,} reads, {lt['results'][0]['writes']:,} writes, {lt['distinctQueries']} distinct queries, "
                    f"feed delay {w['feedDelayMs']} ms, virtual clock; wrong = out of date for more than {w['lagBoundMs']} ms", 14, color=QUIET)
    rows = []
    for r in lt["results"]:
        kind = "red" if r["wrongAnswers"] else ("green" if r["dbQueries"] < 3000 else "amber")
        rows.append((kind, [r["config"], f"{r['hitPct']:g}", f"{r['wrongAnswers']:,}", f"{r['worstOutOfDateMs']:,}",
                            f"{r['dbQueries']:,}", f"{r['needlessReloads']:,}", f"{r['testedPerWrite']:g}"]))
    y = _table(c, 40, 202, [(0, "configuration"), (270, "hit %"), (360, "wrong answers"), (510, "worst age, ms"), (650, "database queries"),
                            (815, "needless reloads"), (975, "tested per write")], rows, step=31)
    _para(c, 40, y + 2, "A needless reload returned the same answer as the load before it. In place needs about "
                        "as few queries as a 10 s TTL.", 1120, 15)


def _burst_panel(c: Canvas) -> None:
    d = _g("write_burst")
    b = d["burst"]
    zone(c, 1210, 130, 1780, 610, "2. A burst of writes (write_burst.json)", "red")
    y = _para(c, 1230, 170, f"{b['writesPerSec']} writes and {b['readsPerSec']:,} reads a second on one category for "
                            f"{(b['endMs'] - b['startMs']) // 1000} s; {b['dbSlots']} database connections.", 530, 14, step=19)
    y += 8
    top = d["results"][0]["dbQueriesDuringBurst"]
    for r, kind in zip(d["results"], ("red", "amber", "green")):
        c.text(1230, y, r["config"], 15, bold=True)
        _bar(c, 1230, y + 25, 330 * r["dbQueriesDuringBurst"] / top, 22, kind, f"{r['dbQueriesDuringBurst']:,} queries", 14)
        c.text(1230, y + 54, f"database queue {r['dbPeakQueue']}, connections {r['dbPeakInFlight']}, p99 {r['p99Ms']:g} ms, "
                             f"oldest answer {r['worstOutOfDateMs']:g} ms", 14, color=QUIET)
        y += 98
    _para(c, 1230, y + 4, f"One second after the burst all three had {d['results'][2]['wrongAfterBurst']} wrong answers. "
                          "The third trades a bounded delay for a calm database.", 530, 14, step=19)


def _matching_panel(c: Canvas) -> None:
    s = _g("scaling")
    zone(c, 20, 630, 890, 960, "3. Finding the affected results (scaling.json)", "teal")
    rows = []
    for m in s["matching"]:
        rows.append(("teal", [f"{m['cachedQueries']:,}", f"{m['index']['nodesPerWrite']:g} nodes + {m['index']['testedPerWrite']:g} entries",
                              f"{m['scan']['testedPerWrite']:,} entries", f"{m['index']['affectedPerWrite']:g}"]))
    y = _table(c, 40, 675, [(0, "cached queries"), (170, "index, per write"), (450, "scan, per write"), (650, "really affected")], rows, step=38)
    _para(c, 40, y + 4, "The index is a segment tree over prices, one per category. Its cost grows with the ranges that hold "
                        "the price, not with the size of the cache.", 830, 15)


def _placement_panel(c: Canvas) -> None:
    s = _g("scaling")
    zone(c, 910, 630, 1780, 960, f"4. Results on {s['nodes']} cache nodes (scaling.json)", "blue")
    y = 672
    for p, kind in zip(s["placement"], ("blue", "amber")):
        c.text(930, y, f"hash of the {p['by']}: {p['messagesPerWrite']:g} feed messages per write", 15, bold=True)
        y += 28
        top = 40
        for i, pct in enumerate(p["readsPerNodePct"]):
            x = 930 + i * 104
            h = 48 * pct / top
            stroke, fill = PAL[kind]
            c.rect(x, y + 50 - h, x + 60, y + 50, 4, fill, stroke, 2)
            c.text(x + 30, y + 54, f"{pct:g}%", 13, color=QUIET, anchor="m")
        y += 88
    _para(c, 930, y, "Reads per node. Placing by category lets a write reach only the owners of its old and new category "
                     "and of the front page. A popular category then makes a hot node.", 830, 15, step=20)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    a = cap["assumptions"]
    zone(c, 20, 980, 1780, 1190, "5. Capacity (capacity.json)", "green")
    c.text(40, 1020, f"{a['categories']} categories with {a['cachedQueriesPerCategory']:,} cached results each at 1x; "
                     f"{a['measured']['hitPct']:g}% hit ratio and matching cost as measured; the shop grows by adding categories.", 14, color=QUIET)
    rows = []
    for p in cap["at"]:
        db = p["dbReplicas"]
        rows.append(("green", [f"{p['multiplier']}x", f"{p['readsPerSec']:,}", f"{p['writesPerSec']:,.0f}", str(p["cacheNodes"]),
                               f"{p['memoryGB']:g} GB", f"{db['noCache']:,} / {db['groupVersions']:,} / {db['rangeTags']:,}",
                               f"{p['matchingCores']:g}", f"{p['feedMessagesPerSec']['byQuery']:,.0f}", f"{p['feedMessagesPerSec']['byCategory']:,.0f}"]))
    _table(c, 40, 1052, [(0, "scale"), (110, "reads/s"), (260, "writes/s"), (390, "cache nodes"), (520, "memory"), (640, "replicas: none / groups / ranges"),
                         (940, "matching cores"), (1110, "messages/s, by query"), (1330, "messages/s, by category")], rows, step=32)


def scaling() -> Canvas:
    c = Canvas(1275, "Running a query cache at scale", "The strategies under load, a write burst, the cost of matching, several cache nodes, "
                                                       "and the plan.")
    _simulation_panel(c)
    _burst_panel(c)
    _matching_panel(c)
    _placement_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "right and cheap"), ("amber", "right, at a cost"), ("red", "wrong answers or overload"), ("teal", "matching"),
               ("blue", "node share"), ("purple", "simulation")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
