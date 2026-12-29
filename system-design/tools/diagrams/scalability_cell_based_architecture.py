"""Diagrams of system-design/scalability/cell-based-architecture (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
scalability/cell-based-architecture/tests/regression/golden/*.json, so the
images show what the lesson code produced: the time line of a move, the
shortcuts and their damage, the mover that dies, the load that breaks a cell,
the releases, and the day of the load simulation.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, text_width, wrap, zone

PATTERN = "scalability/cell-based-architecture"
GRID = (226, 232, 240)


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _num(v):
    return f"{v:,.2f}".rstrip("0").rstrip(".")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def _cell(c: Canvas, x0, name, who):
    x1 = x0 + 330
    zone(c, x0, 236, x1, 690, name, "teal", size=18)
    c.text(x0 + 18, 268, who, 15, color=QUIET)
    srv = box(c, x0 + 20, 310, x1 - 20, 390, "Servers", ["accept signed calls only"], "teal", title_size=20, line_size=16)
    db = box(c, x0 + 20, 450, x1 - 20, 580, "Database", ["owner + epoch, orders,", "idempotency keys, queue;", "one commit log"], "amber",
             title_size=20, line_size=16)
    wrk = box(c, x0 + 20, 620, x1 - 20, 676, "Worker", [], "teal", title_size=18)
    c.arrow([(srv.cx, srv.y1), (srv.cx, db.y0)], both=True)
    c.arrow([(wrk.cx, wrk.y0), (wrk.cx, db.y1)], both=True)
    return srv


def architecture() -> Canvas:
    c = Canvas(1255, "Cell-based architecture: a complete copy of the product for each group of customers",
               "scalability/cell-based-architecture/ (Go, standard library). A failure hits the customers of one cell; "
               "a call with an old map is refused, never served.")
    zone(c, 20, 140, 250, 710, "Clients", "gray")
    acme = box(c, 40, 230, 230, 320, "acme", ["key per order"], "gray", line_size=16)
    glob = box(c, 40, 380, 230, 470, "globex", ["key per order"], "gray", line_size=16)
    many = box(c, 40, 530, 230, 620, "many more", ["key per order"], "gray", line_size=16)

    zone(c, 300, 140, 640, 710, "Cell routers (any number)", "blue")
    r = box(c, 320, 200, 620, 460, "Router = API gateway",
            ["login token (HMAC, expiry)", "customer from the token", "rate limit per customer", "cell and epoch from the map",
             "circuit breaker per cell", "signs the call; no failover"], "blue", title_size=21, line_size=17)
    m = box(c, 320, 560, 620, 670, "Its own map", ["in memory and on disk;", "bad or old maps are refused"], "purple", title_size=20,
            line_size=16)

    zone(c, 700, 140, 1780, 710, "Cells: servers, worker and database each; no cell calls another one", "teal")
    xs = (720, 1075, 1430)
    cells = [_cell(c, xs[0], "Cell 1", "acme and others"), _cell(c, xs[1], "Cell 2", "globex and others"),
             _cell(c, xs[2], "Cell n", "up to the tested size, no more")]

    zone(c, 300, 790, 1780, 1170, "", "purple")
    c.text(318, 1132, "Control plane: changes things; customers who have a cell do not need it", 19, bold=True, color=PAL["purple"][0])
    st = box(c, 320, 850, 620, 1010, "Map store", ["customer -> cell, epoch", "journal of the moves;", "both change in one commit"],
             "purple", line_size=17)
    pl = box(c, 720, 850, 1010, 1010, "Placement", ["new customers: the cell", "with the most room;", "all full: a new cell"], "green",
             line_size=17)
    mv = box(c, 1090, 850, 1390, 1010, "Mover", ["copy, follow, switch, clean;", "every command numbered;", "may die at any point"], "red",
             line_size=17)
    rc = box(c, 1470, 850, 1760, 1010, "Release controller", ["1 cell, 1 more, 2, 4 ...;", "compares and takes back"], "green",
             title_size=20, line_size=17)
    op = box(c, 40, 870, 230, 990, "Operator", ["signs up, moves,", "releases"], "gray", line_size=16)

    # Requests.
    for b, y in ((acme, 275), (glob, 330), (many, 385)):
        if b is acme:
            c.arrow([(b.x1, y), (r.x0, y)])
        else:
            x = 264 if b is glob else 280
            c.arrow([(b.x1, b.cy), (x, b.cy), (x, y), (r.x0, y)])
    c.arrow([(r.cx, r.y1), (r.cx, m.y0)], both=True)
    c.text_c(r.cx, 510, "who lives where?", 15, color=QUIET, bg=WHITE)
    for i, s in enumerate(cells):
        x = s.x1 - 40
        c.arrow([(r.x1, 330), (670, 330), (670, 204), (x, 204), (x, s.y0)])
    c.text_c(1010, 204, "signed call: customer, epoch, name of the cell", 15, color=QUIET, bg=WHITE)
    # Control plane.
    c.arrow([(st.cx, st.y0), (st.cx, m.y1)], dash=True)
    c.text_c(st.cx, 750, "new map, signed, once a second", 15, color=QUIET, bg=WHITE)
    c.arrow([(op.x1, op.cy), (300, op.cy)])
    c.arrow([(pl.x0, 930), (st.x1, 930)], both=True)
    c.text_c(670, 905, "places", 15, color=QUIET, bg=WHITE)
    c.arrow([(790, pl.y0), (790, 690)])
    c.text_c(790, 750, "opens", 15, color=QUIET, bg=WHITE)
    c.arrow([(1150, mv.y0), (1150, 770), (970, 770), (970, 690)], both=True)
    c.arrow([(1250, mv.y0), (1250, 690)], both=True)
    c.text_c(1060, 750, "copies, fences", 15, color=QUIET, bg=WHITE)
    c.text_c(1250, 750, "stages, opens", 15, color=QUIET, bg=WHITE)
    c.arrow([(mv.cx, mv.y1), (mv.cx, 1070), (st.cx, 1070), (st.cx, st.y1)], both=True)
    c.text_c(870, 1070, "writes each step into the journal; the change of the map is the point of no return", 15, color=QUIET, bg=WHITE)
    c.arrow([(1600, rc.y0), (1600, 690)], both=True)
    c.text_c(1600, 750, "deploys, reads health", 15, color=QUIET, bg=WHITE)
    c.arrow([(rc.cx, rc.y1), (rc.cx, 1105), (400, 1105), (400, st.y1)], both=True)
    c.text_c(1420, 1105, "asks how big each cell is: the smallest goes first", 15, color=QUIET, bg=WHITE)
    legend(c, [("gray", "outside"), ("blue", "edge"), ("teal", "a cell"), ("amber", "its data"), ("purple", "who lives where"), ("red", "moves"),
               ("green", "placement, releases"), ("arrow", "call"), ("dash", "polled")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _move_panel(c: Canvas) -> None:
    d = _g("move")
    zone(c, 20, 140, 1780, 640, "1. A busy customer moves to another cell while ordering (move.json)", "red")
    t = d["timeline"]
    at = {x["what"]: x["at_ms"] for x in t}
    fence, opened = at["3. switch: the source is fenced"], at["3. switch: the target is open"]
    copied, end = at["2. follow: the snapshot is there"], t[-1]["at_ms"]
    x0, x1, y = 60, 1740, 262

    def x(ms):  # two scales: the switch is short and gets more room
        return x0 + (900 * ms / fence if ms <= fence else 900 + (x1 - x0 - 900) * (ms - fence) / (end - fence))

    for a, b, kind, label in ((0, copied, "blue", f"1. copy {d['orders_before']:,} orders and what comes in"), (copied, fence, "purple", "2. follow the log"),
                              (fence, opened, "red", f"3. switch: {_num(d['pause_ms'])} ms"), (opened, end, "green", "4. clean")):
        stroke, fill = PAL[kind]
        c.rect(x(a), y - 40, x(b), y, 4, fill, stroke, 2)
        w = text_width(label, 16)
        if w < x(b) - x(a) - 10:
            c.text_c((x(a) + x(b)) / 2, y - 20, label, 16, bold=False)
        else:
            c.text((x(a) + x(b)) / 2, y - 66, label, 15, anchor="m", color=stroke)
    for ms, label in ((0, "0 ms"), (copied, f"{_num(copied)} ms"), (fence, f"{_num(fence)}: fenced"),
                      (at["3. switch: the map has changed"], f"{_num(at['3. switch: the map has changed'])}: the map changes"),
                      (opened, f"{_num(opened)}: open")):
        c.line([(x(ms), y), (x(ms), y + 10)], QUIET, 2)
        right = label.endswith("changes") or ms == copied
        c.text(x(ms) + (4 if ms == copied else 0), y + 14, label, 15, color=QUIET, anchor="r" if right else "l")
    c.text(60, y + 40, "The scale of the switch is stretched. In the red part the routers hold the customer's requests; before and after it, orders go "
                       "through.", 15, color=QUIET)
    # The ways.
    heads = [(60, "way to move"), (330, "lost"), (490, "doubled"), (650, "never confirmed"), (860, "two owners"), (1010, "why")]
    yy = 348
    for hx, h in heads:
        c.text(hx, yy, h, 16, bold=True)
    why = {"four steps": "fence, copy the rest, compare, change the map, open",
           "copy, then switch": "what was ordered after the backup is gone",
           "no fence": "both cells take orders for a second",
           "keys left behind": "an order whose answer got lost is sent again",
           "queue left behind": "the jobs stay in the old cell"}
    yy += 36
    for w in d["ways"]:
        c.text(60, yy + 4, w["way"], 17)
        for hx, k in ((330, "lost"), (490, "doubled"), (650, "never_confirmed"), (860, "two_owners")):
            chip(c, hx, yy, f"{w[k]:,}", "red" if w[k] else "green", size=16, h=30, pad=12, bold=True)
        c.text(1010, yy + 4, why[w["way"]], 16, color=QUIET)
        yy += 42
    c.text(60, 602, f"Slowest order of the customer: {_num(d['slowest_order_before_ms'])} ms before, {_num(d['slowest_order_during_ms'])} ms during the move. "
                    f"Slowest order of a neighbour in the same cell: {_num(d['slowest_order_of_the_neighbour_ms'])} ms. Refused: {d['refused']}.", 16, color=QUIET)


def _crash_panel(c: Canvas) -> None:
    d = _g("mover_crash")
    zone(c, 20, 660, 890, 1190, "2. The mover dies: what the next one does (mover_crash.json)", "purple")
    states = {}
    for r in d["rows"]:
        s = states.setdefault(r["journal"], {"outcome": r["outcome"], "wait": 0, "n": 0, "bad": 0})
        s["wait"] = max(s["wait"], r["pause_ms"])
        s["n"] += 1
        s["bad"] += r["lost"] + r["doubled"] + r["refused"]
    y = 746
    for h, hx in (("journal says", 50), ("died", 235), ("next mover", 330), ("customer in", 505), ("longest wait of an order", 650)):
        c.text(hx, y - 34, h, 15, bold=True)
    prev = None
    top = max(s["wait"] for s in states.values())
    kinds = {"copying": "blue", "following": "purple", "switching": "red", "switched": "red", "cleaning": "green"}
    for name, s in states.items():
        if name == "switched":
            c.line([(40, y - 8), (870, y - 8)], PAL["red"][0], 3, dash=True)
            c.text(455, y + 2, "the map changes here: the only point of no return", 16, bold=True, color=PAL["red"][0], anchor="m")
            y += 40
        b = chip(c, 50, y, name, kinds[name], size=17, h=36, pad=14, bold=True)
        if prev:
            c.arrow([(70, prev.y1), (70, b.y0)], sw=2)
        c.text(235, y + 7, "once" if s["n"] == 1 else f"{s['n']} times", 16)
        chip(c, 330, y, s["outcome"], "amber" if s["outcome"] == "called off" else "green", size=16, h=32, pad=12)
        c.text(505, y + 7, "cell 1" if s["outcome"] == "called off" else "cell 2", 17)
        _bar(c, 650, y + 4, 110 * s["wait"] / top, 24, "amber", f"{_num(s['wait'])} ms", 15)
        prev = b
        y += 64
    bad = sum(s["bad"] for s in states.values())
    _para(c, 40, y + 4, f"{len(d['rows'])} deaths, one after each call from the first page of the copy on. Orders lost, doubled or refused: {bad}. The long waits are the lease of "
                        f"{_num(d['lease_ms'])} ms: nobody may take over earlier. While the customer is fenced, going back is quicker than going on.", 830, 16)


def _size_panel(c: Canvas) -> None:
    d = _g("cell_size")
    zone(c, 910, 660, 1780, 1190, "3. How big may a cell be? (cell_size.json)", "teal")
    x0, x1, base, top = 990, 1740, 1040, 740
    xmax, ymax = 1000, 800
    for v in (0, 200, 400, 600, 800):
        yy = base - (base - top) * v / ymax
        c.line([(x0, yy), (x1, yy)], GRID, 1)
        c.text(x0 - 8, yy - 10, str(v), 14, color=QUIET, anchor="r")

    def px(v):
        return x0 + (x1 - x0) * v / xmax

    for v in (200, 400, 600, 800, 1000):
        c.text(px(v), base + 8, f"{v:,}", 14, color=QUIET, anchor="m")
    c.text(x0, base + 30, "requests per second sent to one cell", 14, color=QUIET)
    c.text(x0, top - 30, "answered in time, per second", 14, color=QUIET)
    pts = [(px(p["requests_per_second"]), base - (base - top) * p["answered_per_second"] / ymax) for p in d["points"]]
    lim, best = d["maximum"], d["limits"][0]["largest_rate"]
    for v, kind, label, yy in ((lim, "green", f"maximum {_num(lim)}", base - 56), (best, "amber", f"p99 goal {_num(best)}", base - 30)):
        c.line([(px(v), top), (px(v), base)], PAL[kind][0], 2, dash=True)
        c.text(px(v) + (8 if v == best else -8), yy, label, 15, bold=True, color=PAL[kind][0], anchor="l" if v == best else "r")
    c.line([(px(0), base)] + pts, PAL["teal"][0], 4)
    for (xx, yy), p in zip(pts, d["points"]):
        c.circle(xx, yy, 6, PAL["red" if p["failed_pct"] else "teal"][0])
        if p["failed_pct"]:
            c.text(xx - 12, yy - 6, f"{_num(p['failed_pct'])}% fail", 15, color=PAL["red"][0], anchor="r")
    _para(c, 930, 1106, f"The largest load with a p99 of {_num(d['goal_p99_ms'])} ms or less is {_num(best)}/s. With one server down it is "
                        f"{_num(d['limits'][1]['largest_rate'])}/s, with a customer being copied out {_num(d['limits'][2]['largest_rate'])}/s, with both "
                        f"{_num(d['limits'][3]['largest_rate'])}/s. That last one is the size of the cell. Beyond the edge a cell does not slow down, it "
                        f"collapses.", 830, 16)


def _release_panel(c: Canvas) -> None:
    d = _g("release")
    zone(c, 20, 1210, 1780, 1565, "4. Three bad releases: share of the customers hit (release.json)", "green")
    names = list(dict.fromkeys(r["release"] for r in d["rows"]))
    for i, n in enumerate(names):
        x, y = 40 + i * 580, 1258
        c.text(x, y, n, 17, bold=True)
        y += 34
        for r in d["rows"]:
            if r["release"] != n:
                continue
            label = f"{r['cells']} cell{'s' if r['cells'] > 1 else ''}, {r['how']}"
            if r["cells"] == 1:
                label = "one deployment"
            c.text(x, y, label, 15)
            _bar(c, x + 190, y - 2, 240 * r["customers_hit_pct"] / 100, 24, "green" if r["how"] == "cell by cell" else "red",
                 f"{_num(r['customers_hit_pct'])}%", 15)
            y += 38
    b = {x["bake_minutes"]: x for x in d["bake_times_10_cells"]}
    _para(c, 40, 1494, f"All at once, ten cells are no better than one. A bug that waits for a fixed time hits every cell that has the release by then: "
                       f"with 10 cells and {_num(10)} minutes per wave {_num(b[10]['clock_failure_customers_hit_pct'])}% of the customers, with 30 minutes "
                       f"{_num(b[30]['clock_failure_customers_hit_pct'])}%. A good release then takes {_num(b[30]['good_release_hours'])} hours instead of "
                       f"{_num(b[10]['good_release_hours'])}.", 1700, 16)


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def algorithms() -> Canvas:
    c = Canvas(1650, "Cell-based architecture: moves, sizes and releases",
               "Every number is read from scalability/cell-based-architecture/tests/regression/golden/ (virtual clock, fixed seeds).")
    _move_panel(c)
    _crash_panel(c)
    _size_panel(c)
    _release_panel(c)
    _key(c, [("green", "right / cell by cell"), ("red", "wrong / fenced / all at once"), ("amber", "waiting, called off"), ("blue", "copy"),
             ("purple", "follow"), ("teal", "cell"), ("arrow", "next state"), ("dash", "a limit, named beside it")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _day_panel(c: Canvas) -> None:
    d = _g("day")
    cfg = d["config"]
    zone(c, 20, 140, 1780, 510, "1. One day with a bad release, a crashing request and a dead database (day.json)", "blue")
    _para(c, 40, 176, f"{cfg['customers']:,} customers, {_num(cfg['mean_requests_per_second'])} requests/s on average, the same incidents for 1, 4 and 10 "
                      f"cells. {cfg['moves']} customers are moved in the evening.", 1720, 16)
    heads = [(40, "cells"), (130, "customers with a failure"), (510, "failed requests"), (830, "servers"), (1090, "hit by the release"),
             (1270, "by the crash"), (1420, "by the database"), (1600, "p99")]
    for x, h in heads:
        c.text(x, 222, h, 16, bold=True)
    y = 266
    fail, srv = max(r["failed"] for r in d["rows"]), max(r["servers"] for r in d["rows"])
    for r, kind in zip(d["rows"], ("red", "amber", "green")):
        c.text(40, y, str(r["cells"]), 20, bold=True)
        _bar(c, 130, y - 2, 250 * r["customers_with_a_failure_pct"] / 100, 28, kind, f"{_num(r['customers_with_a_failure_pct'])}%", 17)
        _bar(c, 510, y - 2, 200 * r["failed"] / fail, 28, kind, f"{r['failed']:,}", 16)
        _bar(c, 830, y - 2, 180 * r["servers"] / srv, 28, "blue", str(r["servers"]), 16)
        for x, k in ((1090, "hit_by_the_release"), (1270, "hit_by_the_crashing_request"), (1420, "hit_by_the_database_failure")):
            c.text(x, y + 2, f"{r[k]:,}", 17)
        c.text(1600, y + 2, f"{_num(r['p99_ms'])} ms", 17)
        y += 62
    a, b = d["rows"][0], d["rows"][-1]
    _para(c, 40, 466, f"Ten cells turn {_num(a['customers_with_a_failure_pct'])}% into {_num(b['customers_with_a_failure_pct'])}% and need {b['servers']} "
                      f"servers instead of {a['servers']}: every cell has a spare one, and this system is small. They do not make anything faster. Requests "
                      f"that had to wait for one of the {cfg['moves']} moves: {b['requests_that_waited_for_a_move']}.", 1720, 16)


def _blast_panel(c: Canvas) -> None:
    rows = [r for r in _g("blast_radius")["rows"] if "crashes" in r["incident"]]
    zone(c, 20, 530, 890, 910, "2. One request that crashes its server (blast_radius.json)", "red")
    c.text(40, 568, "The client sends it again twice a second. The same 40 servers each time:", 16, color=QUIET)
    y = 608
    for r in rows:
        n = r["cells"]
        c.text(40, y + 14, f"{n} x {r['servers_per_cell']}", 18, bold=True)
        width = 440 / n
        for i in range(n):
            stroke, fill = PAL["red" if i == n - 1 else "green"]
            c.rect(130 + i * width + 2, y, 130 + (i + 1) * width - 2, y + 48, 5, fill, stroke, 2)
        c.text(590, y + 2, f"{_num(r['customers_hit_pct'])}% of the customers hit", 17, bold=True)
        other = f"p99 in the other cells: {_num(r['p99_ms_elsewhere'])} ms" if r["p99_ms_elsewhere"] else "no other cell"
        c.text(590, y + 26, other, 15, color=QUIET)
        y += 78
    limit = [r for r in _g("blast_radius")["rows"] if r["incident"].startswith("the same")]
    _para(c, 40, y + 12, f"A customer who floods is a different matter: a limit per customer in the router brings the share hit to "
                         f"{_num(max(r['customers_hit_pct'] for r in limit))}% with any number of cells. Do that first. It does nothing against a request "
                         f"that crashes servers.", 830, 16)


def _cost_panel(c: Canvas) -> None:
    d = _g("cell_size")
    zone(c, 910, 530, 1780, 910, f"3. {_num(d['plan_for_requests_per_second'])} requests/s in smaller and smaller cells (cell_size.json)", "amber")
    for x, h in ((930, "cell size"), (1050, "cells"), (1130, "machines"), (1510, "hit by one cell")):
        c.text(x, 570, h, 16, bold=True)
    top = max(p["machines_total"] for p in d["plans"])
    hit = max(p["customers_hit_by_one_cell_pct"] for p in d["plans"])
    y = 610
    for p in d["plans"]:
        c.text(930, y + 6, f"{_num(p['requests_per_second_per_cell'])}/s", 17)
        c.text(1050, y + 6, str(p["cells"]), 17)
        scale = 280 / top
        s, f = p["servers"] * scale, p["machines"] * scale
        _bar(c, 1130, y, s, 30, "blue")
        _bar(c, 1130 + s, y, f, 30, "amber", str(p["machines_total"]), 16)
        _bar(c, 1510, y, 150 * p["customers_hit_by_one_cell_pct"] / hit, 30, "red", f"{_num(p['customers_hit_by_one_cell_pct'])}%", 16)
        y += 58
    p = d["plans"][1]
    _para(c, 930, y + 14, f"Blue: servers. Amber: the machines that every cell needs, however small it is (two for the database, one for the rest). Half "
                          f"the size halves the damage and costs {_num(p['more_machines_than_the_largest_pct'])}% more machines.", 830, 16)


def _capacity_panel(c: Canvas) -> None:
    d = _g("capacity")
    zone(c, 20, 930, 1780, 1320, "4. Capacity plan (capacity.json)", "purple")
    rows = [("Customers", "customers", ""), ("Peak requests/s", "peak_requests_per_second", ""), ("Cells", "cells", ""),
            ("Servers in the cells", "servers_in_cells", ""), ("Other machines", "other_machines_in_cells", ""), ("Routers", "routers", ""),
            ("Map in each router", "map_mb", " MB"), ("Hit by one cell", "customers_hit_by_one_cell_pct", "%"), ("A release takes", "hours_for_a_release", " h")]
    for i, p in enumerate(d["plans"]):
        c.text(540 + i * 190, 968, p["level"], 18, bold=True, anchor="r")
    y = 1000
    for name, key, unit in rows:
        c.text(40, y, name, 17)
        for i, p in enumerate(d["plans"]):
            c.text(540 + i * 190, y, f"{_num(p[key])}{unit}", 17, anchor="r")
        y += 34
    x = 980
    chip(c, x, 980, "10x", "purple", size=17, h=32, bold=True)
    y = _para(c, x + 84, 982, "Nothing by hand any more: new cells, moves and releases are programs. The map still goes to every router as a whole.", 676, 16)
    y += 24
    chip(c, x, y, "100x", "purple", size=17, h=32, bold=True)
    y = _para(c, x + 84, y + 2, "The map is the problem: send differences, or split it. Cap the waves of a release, because the last one brings it to more than "
                                "a third of all cells at once. A dead cell is an ordinary day.", 676, 16)
    _para(c, x, y + 24, f"A cell stays at {_num(d['cell_requests_per_second'])} requests/s. The system grows by getting more of something that is known, not by "
                        f"getting bigger than ever before.", 760, 16)


def scaling() -> Canvas:
    c = Canvas(1405, "Cell-based architecture: what cells protect and what they cost",
               "Every number is read from scalability/cell-based-architecture/tests/regression/golden/ (virtual clock, fixed seeds).")
    _day_panel(c)
    _blast_panel(c)
    _cost_panel(c)
    _capacity_panel(c)
    legend(c, [("red", "hit"), ("green", "not hit / best"), ("blue", "servers"), ("amber", "fixed cost of a cell / in between"), ("purple", "plan")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
