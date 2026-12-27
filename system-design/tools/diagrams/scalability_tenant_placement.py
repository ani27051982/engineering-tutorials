"""Diagrams of system-design/scalability/tenant-placement (Node.js): architecture, algorithms, scaling.

Every number drawn here is read from scalability/tenant-placement/tests/regression/golden/*.json, so
the images show what the lesson code produced: the requests, the packed servers, the two profiles, the
noisy neighbour, the steps of a move, the cost of the models and the night of the tenfold growth.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, text_width, wrap

PATTERN = "scalability/tenant-placement"
GRID = (214, 219, 227)
CHANGED = (255, 224, 150)  # a cell that has changed since the row above
BAD = (252, 205, 205)
GOOD = (190, 235, 208)
BAR = 42  # height of a title bar


def _g(name):
    return golden(PATTERN, name + ".json")


def _num(v):
    return f"{v:,.2f}".rstrip("0").rstrip(".") if isinstance(v, float) else f"{v:,}"


def _panel(c: Canvas, x0, y0, x1, y1, title, kind):
    """A panel with a coloured title bar. Returns the y at which its content may begin."""
    stroke, fill = PAL[kind]
    c.rect(x0, y0, x1, y1, 16, fill, stroke, 2.5)
    c.rect(x0, y0, x1, y0 + BAR, 16, stroke)
    c.rect(x0, y0 + BAR - 16, x1, y0 + BAR, 0, stroke)
    c.text(x0 + 20, y0 + 8, title, 20, bold=True, color=WHITE)
    return y0 + BAR + 14


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def _cylinder(c: Canvas, x0, y0, x1, y1, title, lines):
    """A database: a box with a lid."""
    stroke, _ = PAL["purple"]
    ry = 11
    lid = [((x0 + x1) / 2 + (x1 - x0) / 2 * math.cos(a / 24 * math.pi), y0 + ry + ry * math.sin(a / 24 * math.pi)) for a in range(49)]
    foot = [((x0 + x1) / 2 + (x1 - x0) / 2 * math.cos(a / 24 * math.pi), y1 - ry + ry * math.sin(a / 24 * math.pi)) for a in range(25)]
    c.poly([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], WHITE)
    c.line([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], stroke, 2.5)
    c.poly(lid, PAL["purple"][1])
    c.line(lid, stroke, 2.5)
    y = y0 + 2 * ry + 6
    c.text((x0 + x1) / 2, y, title, 17, bold=True, anchor="m")
    for i, line in enumerate(lines):
        c.text((x0 + x1) / 2, y + 24 + i * 20, line, 15, color=QUIET, anchor="m")


def _table(c: Canvas, x, y, widths, head, rows, size=16, h=34, gap=6):
    """Cells as small boxes. A cell is a text, or (text, fill). Returns the y below the table."""
    cx = x
    for w, t in zip(widths, head):
        c.text_c(cx + w / 2, y + 10, t, size - 1, bold=True)
        cx += w + gap
    y += 26
    for row in rows:
        cx = x
        for w, cell in zip(widths, row):
            text, fill = cell if isinstance(cell, tuple) else (cell, None)
            if fill is None:
                c.rect(cx, y, cx + w, y + h, 7, WHITE, GRID, 1.3)
            else:
                c.rect(cx, y, cx + w, y + h, 7, fill, INK, 2)
            c.text_c(cx + w / 2, y + h / 2, text, size, bold=fill is not None)
            if text_width(text, size, fill is not None) > w - 8:
                c.problems.append(f"cell too narrow for {text!r}")
            cx += w + gap
        y += h + gap
    return y


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1658, "Tenant placement: who lives on which server, and who decides",
               "scalability/tenant-placement/ (Node.js 22, no dependencies). An invoicing service for companies of very different sizes.")
    _panel(c, 20, 124, 1780, 690, "Serving: the way of every request", "blue")
    cu = box(c, 40, 330, 200, 440, "Customers", ["companies,", "large and small"], "gray", title_size=20, line_size=16)
    gw = box(c, 260, 270, 540, 500, "API gateway", ["1. signed login: who is it?", "2. limit per customer,", "by plan and place", "3. body, deadline, request id"], "blue",
             line_size=16)
    rt = box(c, 600, 270, 870, 500, "Tenant router", ["map in memory:", "acme -> s5, bolt -> s1", "branch -> part, if split", "signs each call"], "blue", line_size=16)
    # The servers with their databases.
    stroke, _ = PAL["teal"]
    c.rect(1080, 182, 1765, 676, 16, PAL["teal"][1], stroke, 2)
    c.text(1100, 190, "Application servers, each with a database of its own", 17, bold=True, color=stroke)
    servers = [("Server s1, shared, zone a", ["fair queue, a cap for each", "hosts bolt, corner, dune ..."], "Database s1", ["rows of bolt, corner,", "dune; filter in the store"]),
               ("Server s2, shared, zone b", ["fair queue, a cap for each", "room for the copies of s1"], "Database s2", ["rows of many small", "customers"]),
               ("Server s5, own, zone b", ["acme may use all of it"], "Database s5", ["rows of acme only"])]
    for i, (name, lines, db, rows) in enumerate(servers):
        y = 222 + i * 152
        b = box(c, 1100, y, 1450, y + 126, name, lines, "teal", title_size=18, line_size=16)
        _cylinder(c, 1540, y, 1745, y + 126, db, rows)
        c.arrow([(1450, b.cy), (1540, b.cy)], both=True)
        k = box(c, 930, y + 34, 1030, y + 92, "Breaker", [], "red" if i == 1 else "blue", title_size=16)
        c.arrow([(rt.x1, 385), (900, 385), (900, k.cy), (930, k.cy)])
        c.arrow([(1030, k.cy), (1100, k.cy)])
    c.arrow([(cu.x1, 385), (gw.x0, 385)])
    c.arrow([(gw.x1, 385), (rt.x0, 385)])
    c.text(40, 560, "The customer comes from the signed login only,", 16, color=QUIET)
    c.text(40, 582, "never from a header, a path or a body. A server that", 16, color=QUIET)
    c.text(40, 604, "does not host the customer does nothing and says so.", 16, color=QUIET)

    _panel(c, 90, 800, 1780, 1206, "Placing: no request waits, if the map is right", "purple")
    me = box(c, 1410, 872, 1715, 982, "Usage meter", ["CPU, memory, disk, connections;", "also what a limit has refused"], "amber", title_size=19, line_size=16)
    sz = box(c, 1100, 872, 1345, 982, "Sizer", ["high percentile, not", "average, plus headroom"], "amber", title_size=19, line_size=16)
    pl = box(c, 760, 872, 1035, 982, "Planner", ["who has to move, and where:", "act at 85%, fill to 70%"], "green", title_size=19, line_size=16)
    _cylinder(c, 360, 862, 690, 992, "Placement map store", ["versioned, compare-and-set;", "journal of the moves"])
    mv = box(c, 760, 1068, 1035, 1178, "Mover", ["one customer at a time: copy,", "catch up, fence, switch"], "green", title_size=19, line_size=16)
    ad = box(c, 360, 1068, 690, 1178, "Admin API", ["own login and roles, audit log;", "plan, moves by hand, planner off"], "blue", title_size=19, line_size=16)
    op = box(c, 110, 1073, 295, 1173, "Operators", ["viewer, operator"], "gray", title_size=20, line_size=16)
    c.arrow([(1562, 676), (1562, me.y0)])
    c.text_c(1562, 768, "what each customer used", 16, color=QUIET, bg=WHITE)
    c.arrow([(510, gw.y1), (510, 730), (1440, 730), (1440, me.y0)])
    c.text_c(1040, 730, "what the limit has refused", 16, color=QUIET, bg=WHITE)
    c.arrow([(me.x0, me.cy), (sz.x1, me.cy)])
    c.arrow([(sz.x0, me.cy), (pl.x1, me.cy)])
    c.arrow([(pl.x0, me.cy), (690, me.cy)])
    c.arrow([(600, 990), (600, 1030), (890, 1030), (890, mv.y0)], both=True)
    c.text_c(740, 1030, "journal, switch", 16, color=QUIET, bg=PAL["purple"][1])
    c.arrow([(mv.x1, mv.cy), (1748, mv.cy), (1748, 676)])
    c.text_c(1390, mv.cy, "copy, follow, fence, open: signed commands", 16, color=QUIET, bg=PAL["purple"][1])
    c.arrow([(op.x1, ad.cy), (ad.x0, ad.cy)])
    c.arrow([(450, ad.y0), (450, 989)])
    c.arrow([(680, 871), (680, rt.y1)], dash=True)
    c.text_c(680, 768, "new map, once a second", 16, color=QUIET, bg=WHITE)

    for x in (1440, 1562, 1748):  # the bar is as dark as the arrows
        c.rect(x - 1.5, 800, x + 1.5, 842, 0, WHITE)
    for y0, y1 in ((811, 825), (834, 842)):
        c.rect(678.5, y0, 681.5, y1, 0, WHITE)

    for x in (1440, 1562, 1748):  # the bar is as dark as the arrows
        c.rect(x - 1.5, 800, x + 1.5, 842, 0, WHITE)
    for y0, y1 in ((811, 825), (834, 842)):
        c.rect(678.5, y0, 681.5, y1, 0, WHITE)

    y = _panel(c, 20, 1236, 1780, 1566, "Six requests, and what became of them (one_request.json)", "amber")
    c.arrow([(55, 1236), (55, 690)], color=PAL["amber"][0], dash=True)
    d = {r["what"]: r for r in _g("one_request")["rows"]}
    rows = []
    for what, short in (("a new invoice, from a shared server", "a new invoice"), ("a new invoice, from a server of their own", "a new invoice"),
                        ("a header that claims to be corner", "GET /totals, with a header that claims to be corner"),
                        ("a report whose query has forgotten the customer", "a report whose query has forgotten the customer"),
                        ("after a move; the router has the old map", "GET /totals after a move; the router has the old map"),
                        ("corner's signed call, sent to another server", "a recorded call, sent to another server")):
        r = d[what]
        ok = r["status"] < 300
        meaning = {"a header that claims to be corner": "the total of bolt, not of corner", "a report whose query has forgotten the customer": "rows of bolt only: the store adds the filter",
                   "after a move; the router has the old map": "s1 refuses and knows the way"}.get(what, "served" if ok else "refused: it was signed for s1")
        rows.append([r["who"], short, (str(r["status"]), GOOD if ok else BAD), r["sentTo"] or "nobody", meaning])
    _table(c, 40, y, [110, 520, 80, 490, 490], ["customer", "sends", "status", "the router asked", "what happened"], rows)
    legend(c, [("gray", "people"), ("blue", "doors, routing"), ("teal", "product"), ("purple", "stores"), ("green", "decides, moves"), ("amber", "measures"),
               ("red", "open breaker"), ("arrow", "call"), ("dash", "background"), ("dash-amber", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
KINDS = ("blue", "teal", "amber", "purple", "green", "red")


def _packing_panel(c: Canvas) -> None:
    d = _g("packing")
    y = _panel(c, 20, 124, 1780, 610, "1. Packing: 1,000 customers on servers that are planned to 70% (packing.json)", "teal")
    base, top = 540, 220
    scale = (base - top) / 100
    for p in (0, 70, 100):
        c.line([(80, base - p * scale), (1080, base - p * scale)], PAL["red"][0] if p == 70 else GRID, 2, dash=p == 70)
        c.text(72, base - p * scale - 10, f"{p}%", 15, color=QUIET, anchor="r")
    w = 1000 / len(d["picture"])
    for i, (tenants, load) in enumerate(zip(d["picture"], d["servers"]["match the free room"])):
        x = 84 + i * w
        yy = base
        rest = load["cpu"] - sum(tenants)
        for k, share in enumerate(tenants):
            stroke, fill = PAL[KINDS[k % len(KINDS)]]
            c.rect(x, yy - share * scale, x + w - 16, yy, 2, fill, stroke, 1.4)
            yy -= share * scale
        if rest > 0.5:
            stroke, fill = PAL["gray"]
            c.rect(x, yy - rest * scale, x + w - 16, yy, 2, fill, stroke, 1.4)
        c.line([(x + w - 10, base), (x + w - 10, base - load["connections"] * scale)], PAL["purple"][0], 5)
        c.text_c(x + w / 2 - 8, base + 14, f"s{i + 1}", 14, color=QUIET)
    _para(c, 84, y - 8, "CPU by customer, the largest at the bottom. Here a color only tells one customer from the next; grey: many small ones. "
                        "Thick purple line: connections in use.", 990, 16, step=20)
    c.text(84, base + 32, f"No plan can need fewer than {d['lowerBound']} servers, because of the CPU alone.", 16, color=QUIET)
    x = 1120
    rows = []
    for r, s in zip(d["rules"], d["small"]["rules"]):
        n = r["sorted by size"]
        rows.append([r["rule"], (str(n), GOOD if n == d["lowerBound"] else BAD), f"{s['foundTheOptimum']} of {d['small']['cases']}"])
    yy = _table(c, x, y, [270, 160, 190], ["rule, sorted by size", "servers", "small cases: optimum"], rows, size=15)
    b = d["onlyCpu"]["worst"]
    c.text(x, yy + 12, "A plan that looks at CPU only: its worst server", 16, bold=True)
    for i, r in enumerate(("cpu", "memory", "disk", "connections")):
        yb = yy + 44 + i * 32
        c.text(x, yb, r, 15)
        stroke, fill = PAL["red" if b[r] > 100 else "teal"]
        c.rect(x + 110, yb, x + 110 + b[r] * 2.3, yb + 22, 4, fill, stroke, 2)
        c.text(x + 118 + b[r] * 2.3, yb + 1, f"{b[r]}%", 15, color=QUIET)
    f = d["fullOnConnections"]
    _para(c, x, yy + 178, f"{f['customers']} customers can fill {f['connections']}% of the connections with {f['cpu']}% of the CPU.", 640, 16)


def _curve(c: Canvas, x0, y0, w, h, values, top, kind, sw=3.5):
    pts = [(x0 + i * w / (len(values) - 1), y0 - v / top * h) for i, v in enumerate(values)]
    c.line(pts, PAL[kind][0], sw)
    return pts


def _profile_panel(c: Canvas) -> None:
    d = _g("sizing")
    y = _panel(c, 20, 640, 890, 1130, "2. Busy hours that do not meet (sizing.json)", "blue")
    p = d["pair"]
    total = [a + b for a, b in zip(p["europe"], p["asia"])]
    x0, base, w, h, top = 80, 880, 480, 150, 3.9
    for v in (0, 1, 2, 3):
        c.line([(x0, base - v / top * h), (x0 + w, base - v / top * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / top * h - 10, str(v), 14, color=QUIET, anchor="r")
    peaks = p["sumOfPeaks"]
    c.line([(x0, base - peaks / top * h), (x0 + w, base - peaks / top * h)], PAL["red"][0], 2, dash=True)
    c.text(x0 + w + 10, base - peaks / top * h - 10, f"{_num(peaks)}: sum of the peaks", 15, color=PAL["red"][0])
    c.text(x0 + w + 10, base - p["peakOfSum"] / top * h - 10, f"{_num(p['peakOfSum'])}: peak of the sum", 15, color=INK)
    _curve(c, x0, base, w, h, p["europe"], top, "blue")
    _curve(c, x0, base, w, h, p["asia"], top, "amber")
    c.line([(x0 + i * w / 23, base - v / top * h) for i, v in enumerate(total)], INK, 3)
    for t in (0, 6, 12, 18, 23):
        c.text_c(x0 + t * w / 23, base + 17, f"{t}:00", 14, color=QUIET)
    c.text(x0 + w + 10, base - 74, "blue: a customer in Europe", 15, color=PAL["blue"][0])
    c.text(x0 + w + 10, base - 50, "amber: one in Asia", 15, color=PAL["amber"][0])
    c.text(x0 + w + 10, base - 26, "black: both; cores, UTC", 15, color=INK)
    rows = []
    best = min(r["servers"] for r in d["threeZones"] if r["hoursOver"] == 0)
    for a, b in zip(d["sameZone"], d["threeZones"]):
        cells = [a["way"]]
        for r in (a, b):
            cells += [(str(r["servers"]), GOOD) if r["servers"] == best and r is b else str(r["servers"]), (str(r["hoursOver"]), BAD) if r["hoursOver"] else "0"]
        rows.append(cells)
    _table(c, 40, 912, [230, 140, 130, 160, 130], ["planned with", "servers, 1 zone", "hours > 100%", "servers, 3 zones", "hours > 100%"], rows, size=15, h=30, gap=6)
    c.text(40, 1090, "Profiles save servers, but only if the busy hours differ.", 16, color=QUIET)


def _noisy_panel(c: Canvas) -> None:
    d = _g("noisy_neighbour")
    s = d["scene"]
    y = _panel(c, 910, 640, 1780, 1130, "3. One customer sends far too much (noisy_neighbour.json)", "red")
    y = _para(c, 930, y - 4, f"{s['quiet']} quiet customers and one that sends {s['burstRate']} requests/s to a server that can do {s['workers'] * 10}. Slowest 1% of the answers:", 830, 16)
    y += 8
    for x, t in ((930, "the server has"), (1170, "the quiet ones"), (1500, "the noisy one")):
        c.text(x, y, t, 16, bold=True)
    y += 34
    top = max(r["quiet"]["p99"] for r in d["runs"])
    for r in d["runs"]:
        c.text(930, y + 5, r["name"], 16)
        q, n = r["quiet"]["p99"], r["noisy"]["p99"]
        # A logarithmic scale: 300 ms and two minutes have to fit into one picture.
        long = 170 * math.log10(q / 100) / math.log10(top / 100)
        stroke, fill = PAL["red" if q > 1000 else "green"]
        c.rect(1170, y, 1170 + long, y + 28, 4, fill, stroke, 2)
        c.text(1180 + long, y + 4, f"{q / 1000:,.0f} s" if q > 10_000 else f"{q} ms", 16, color=INK)
        c.text(1500, y + 5, (f"{n / 1000:,.0f} s" if n > 10_000 else f"{n:,} ms") + (f", {r['noisy']['refusedPct']}% refused" if r["noisy"]["refused"] else ", none refused"), 16, color=INK)
        y += 46
    runs = {r["name"]: r for r in d["runs"]}
    _para(c, 930, y + 8, f"The bars are logarithmic. A cap alone leaves workers idle ({runs['cap per customer']['busyPct']}% busy); with the fair queue the cap can be generous "
                         f"({runs['fair queue and cap']['busyPct']}%). An own server helps the neighbours, and the noisy one still waits.", 830, 16)


def _move_panel(c: Canvas) -> None:
    d = _g("moving")
    m = d["move"]
    y = _panel(c, 20, 1160, 1780, 1865, f"4. acme moves from s1 to s3 while it writes (moving.json): {m['lost']} lost, {m['doubled']} doubled, {m['refused']} refused", "green")
    before = None
    rows = []
    for i, s in enumerate(m["steps"]):
        cells = {"map": s["map"], "old": f"{s['rowsOld']:,}", "new": f"{s['rowsNew']:,}", "accepts": s["accepts"]}
        row = [str(i + 1), f"{_num(s['ms'])} ms", s["what"]]
        for k in ("map", "old", "new", "accepts"):
            # Rows grow all the time; what is marked is what the step itself has done.
            jump = before is not None and cells[k] != before[k] and (k in ("map", "accepts") or cells[k] == "0" or before[k] == "0")
            row.append((cells[k], BAD if cells[k] == "nobody" else CHANGED) if jump else cells[k])
        rows.append(row)
        before = cells
    end = _table(c, 40, y, [50, 110, 420, 180, 200, 200, 220], ["", "time", "step", "the map says", "rows on s1", "rows on s3", "accepts writes"], rows)
    x = 1480
    c.text(x, y, "The pause", 18, bold=True)
    yy = _para(c, x, y + 28, f"{m['pauseMs']} ms, from the fence to the open server. Requests that come in between wait at the router. The slowest one took "
                             f"{m['slowestDuring']} ms, before the move {m['slowestBefore']} ms.", 280, 16)
    c.text(x, yy + 16, "Why a fence", 18, bold=True)
    _para(c, x, yy + 44, "Between the last copied row and the new map nobody may write. Otherwise that row is in no copy.", 280, 16)
    c.text(40, end + 14, "The mover dies after any of its steps. Another one reads the journal:", 17, bold=True)
    says = {"copying": "copies again and finishes", "switching": "calls the move off", "switched": "opens the new place, finishes", "finished": "has nothing to do"}
    rows = [[g["journal"], str(g["deaths"]), (says[g["journal"]], CHANGED if g["ends"] == "called_off" else GOOD), g["livesOn"], f"{g['slowest']:,} ms", str(g["lost"] + g["doubled"] + g["refused"])] for g in d["crashes"]["groups"]]
    _table(c, 40, end + 44, [200, 110, 420, 180, 260, 330], ["journal says", "deaths", "the next mover", "acme lives on", "slowest request", "lost, doubled or refused"], rows, h=30)


def algorithms() -> Canvas:
    c = Canvas(1984, "Tenant placement: packing, busy hours, noisy neighbours and a move",
               "Every number is read from scalability/tenant-placement/tests/regression/golden/ (virtual clock, fixed seeds).")
    _packing_panel(c)
    _profile_panel(c)
    _noisy_panel(c)
    _move_panel(c)
    _key(c, [("green", "good"), ("red", "over the limit, or slow"), ("amber", "customer in Asia / changed, called off"), ("blue", "customer in Europe"),
             ("teal", "within the limit"), ("gray", "many small customers"), ("purple", "connections"), ("dash-red", "planned limit, sum of the peaks")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _cost_panel(c: Canvas) -> None:
    d = _g("three_models")
    day = {r["name"]: r for r in _g("day")["runs"] if r["planner"]}
    y = _panel(c, 20, 124, 890, 640, "1. Money and the slowest 1%, for 1,000 customers", "blue")
    c.text(40, y - 2, "three_models.json; p99 of the simulated day in day.json", 15, color=QUIET)
    y += 26
    top = max(m["monthly"] for m in d["models"])
    for m in d["models"]:
        c.text(40, y, m["name"], 18, bold=True)
        c.text(230, y + 1, f"{m['servers']:,} servers, CPU used {m['usePct']}%", 16, color=QUIET)
        kind = "red" if m["monthly"] == top else "green"
        stroke, fill = PAL[kind]
        w = max(4, 560 * m["monthly"] / top)
        c.rect(40, y + 30, 40 + w, y + 58, 4, fill, stroke, 2)
        c.text(50 + w, y + 33, f"${m['monthly']:,} a month", 17, bold=True)
        r = day[m["name"]]
        c.text(40, y + 66, f"p99 small {r['small']['p99']} ms, medium {r['medium']['p99']} ms, large {r['large']['p99']:,} ms", 16, color=QUIET)
        y += 106
    c.text(40, y + 4, "Where to draw the line: an own server from this share of a shared one", 16, bold=True)
    pts = d["line"]
    w = 74
    c.text(40, y + 30, "line", 14, color=QUIET)
    c.text(40, y + 56, "$", 14, color=QUIET)
    c.text(40, y + 82, "risk", 14, color=QUIET)
    for i, p in enumerate(pts):
        x = 82 + i * w
        c.text_c(x + w / 2 - 4, y + 38, f"{_num(p['linePct'])}%", 15, bold=True)
        c.text_c(x + w / 2 - 4, y + 64, f"{p['monthly'] / 1000:,.1f}k", 15)
        risk = p["oneDoublingAway"]
        c.text_c(x + w / 2 - 4, y + 90, str(risk), 15, bold=risk > 0, color=PAL["red" if risk else "green"][0])


def _repack_panel(c: Canvas) -> None:
    d = _g("repacking")
    s = _g("spare_room")
    y = _panel(c, 910, 124, 1780, 640, "2. Few good moves, and room for a dead server", "green")
    c.text(930, y - 2, "After customers have left: GB to copy, for the same number of servers (repacking.json)", 16, bold=True)
    y += 30
    top = max(r["fromScratch"]["gb"] for r in d["runs"])
    for r in d["runs"]:
        c.text(930, y + 12, f"{r['leftPct']}% left: {r['servers']} to {r['fromScratch']['servers']}", 16)
        for k, (gb, kind, what) in enumerate(((r["fromScratch"]["gb"], "red", "new plan for all"), (r["steps"][-1]["gbInAll"], "green", "one server after the other"))):
            stroke, fill = PAL[kind]
            c.rect(1130, y + k * 24, 1130 + 330 * gb / top, y + k * 24 + 20, 3, fill, stroke, 2)
            c.text(1140 + 330 * gb / top, y + k * 24, f"{gb:,} GB, {what}", 15, color=QUIET)
        y += 62
    c.text(930, y + 8, f"Room for the customers of any one server that dies (spare_room.json)", 16, bold=True)
    rows = [[w["way"], str(w["servers"]), f"{w['bookedPct']}%", (str(w["homeless"]), BAD if w["homeless"] else GOOD)] for w in s["ways"]]
    y = _table(c, 930, y + 38, [290, 130, 130, 250], ["room for copies", "servers", "booked", "without a place"], rows, size=15, h=30)
    a = s["after"]
    _para(c, 930, y + 8, f"With nothing kept free, {a[1]['servers']} servers at 70% become {a[1]['servers'] - 1} at {a[1]['loadPct']}%, and {a[1]['failedPct']}% of the requests fail. "
                         f"With {a[-1]['servers']} servers it is {a[-1]['loadPct']}%, and nobody notices.", 820, 16)


def _night_panel(c: Canvas) -> None:
    d = _g("night")
    n = d["scene"]
    runs = {r["name"]: r for r in d["runs"]}
    y = _panel(c, 20, 670, 1780, 1240, "3. The largest customer grows tenfold, minute by minute (night.json, a model)", "red")
    shown = [("all shared, no protection", "red"), ("all shared, limit and fair queue", "amber"), ("the same, and may get an own server", "green"), ("mixed", "blue")]
    x = 40
    for name, kind in shown:
        c.line([(x, y + 12), (x + 40, y + 12)], PAL[kind][0], 5)
        x = c.text(x + 50, y, name, 17)[2] + 40
    x0, w = 110, 1220
    charts = ((y + 210, 150, "answers a second for the one that grew", lambda m: m["big"]["servedPerSecond"], 160, ("0", "80", "160")),
              (y + 440, 150, "p99 of its small neighbours, ms", lambda m: m["small"]["p99"], 2000, ("0", "1,000", "2,000")))
    for base, h, title, read, top, marks in charts:
        for i, t in enumerate(marks):
            yy = base - i * h / 2
            c.line([(x0, yy), (x0 + w, yy)], GRID, 1.5)
            c.text(x0 - 10, yy - 10, t, 14, color=QUIET, anchor="r")
        for name, kind in shown:
            mins = runs[name]["minutes"]
            c.line([(x0 + (m["minute"] + 0.5) * w / n["minutes"], base - min(read(m), top) / top * h) for m in mins], PAL[kind][0], 3.5)
        c.text(x0, base - h - 28, title, 16, bold=True)
    low = charts[1][0]
    events = runs["the same, and may get an own server"]["events"]
    for e in events:
        if e["minute"] == events[1]["minute"]:
            continue  # three seconds after the first one, too close to draw
        x = x0 + e["minute"] * w / n["minutes"]
        for base, h, *_ in charts:
            c.line([(x, base), (x, base - h)], EDGE, 2, dash=True)
    for t in range(0, n["minutes"] + 1, 5):
        c.text_c(x0 + t * w / n["minutes"], low + 14, str(t), 14, color=QUIET)
    c.text(x0 + w, low + 28, "minutes", 14, color=QUIET, anchor="r")
    x = 1370
    c.text(x, y, "The green line", 18, bold=True)
    yy = y + 34
    for e in events:
        chip(c, x, yy, f"{_num(float(e['minute']))}", "gray", size=15, h=28, pad=10)
        yy = _para(c, x + 76, yy + 2, e["event"].replace("planner: ", "the planner moves "), 310, 15, step=20) + 14
    r = runs["the same, and may get an own server"]
    limited = next(p for p in r["phases"] if p["phase"] == "limited")
    _para(c, x, yy + 4, f"{r['neighbours']} neighbours, none refused at any moment. Until the switch {limited['big']['failedPct']}% of the requests of the large one are refused; without "
                        f"an own server that never ends.", 380, 16)


def _capacity_panel(c: Canvas) -> None:
    d = _g("capacity")
    y = _panel(c, 20, 1270, 1780, 1590, "4. Capacity plan (capacity.json)", "purple")
    rows = []
    for name, f in (("customers", lambda p: _num(p["customers"])), ("servers: shared, own", lambda p: f"{_num(p['sharedServers'])}, {_num(p['ownServers'])}"), ("money, mixed", lambda p: f"${_num(p['monthly'])}"),
                    ("the map of a router", lambda p: f"{_num(p['mapMb'])} MB"), ("moved a day", lambda p: f"{_num(p['movedGbPerDay'])} GB"), ("tables, with a schema each", lambda p: _num(p["tablesInAllWithSchemas"]))):
        rows.append([name] + [f(p) for p in d["plans"]])
    _table(c, 40, y, [300, 180, 190, 210], ["", "1x", "10x", "100x"], rows, h=30)
    x = 1000
    chip(c, x, y + 6, "10x", "purple", size=17, h=32, bold=True)
    yy = _para(c, x + 84, y + 8, f"Nothing new: more servers, more gateways. One move at a time is still enough: {_num(d['plans'][1]['copyHoursPerDay'])} hours of copying a day. With a schema each, one new column means changing 200,000 tables.", 670, 16)
    chip(c, x, yy + 14, "100x", "purple", size=17, h=32, bold=True)
    _para(c, x + 84, yy + 16, f"One mover would copy for {_num(d['plans'][2]['copyHoursPerDay'])} hours a day: several moves at once, in different zones. The map is {_num(d['plans'][2]['mapMb'])} MB in every router. Cut the whole system into cells of the size 1x or 10x, each with its own "
                              f"map, planner and mover.", 670, 16)


def scaling() -> Canvas:
    c = Canvas(1675, "Tenant placement: what it costs, and one night with ten times the load",
               "Every number is read from scalability/tenant-placement/tests/regression/golden/ (virtual clock, fixed seeds).")
    _cost_panel(c)
    _repack_panel(c)
    _night_panel(c)
    _capacity_panel(c)
    _key(c, [("green", "good"), ("red", "expensive, or failing"), ("amber", "protected, but stuck"), ("blue", "mixed from the start"),
             ("dash", "an event"), ("gray", "minute of the event"), ("purple", "larger plan")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
