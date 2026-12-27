"""Diagrams of system-design/scalability/metastable-failures (Python): architecture, algorithms, scaling, the
parts inside the services (lld) and how it would run on AWS (deployment).

Every measured number drawn here is read from scalability/metastable-failures/tests/regression/golden/*.json, so the images
show what the lesson code produced: the page in three states, the three loops, the map of the danger, the drill, the
fixes and the simulated day. The names in ``lld`` are those of the code. The AWS defaults in ``deployment`` come from the
pages that the README links to.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, INK, PAL, QUIET, WHITE, ZONE_FILL, Box, Canvas, box, chip, golden, legend, text_width, wrap

PATTERN = "scalability/metastable-failures"
GRID = (214, 219, 227)
CHANGED = (255, 224, 150)  # a cell that has changed since the row above
BAD = (252, 205, 205)
GOOD = (190, 235, 208)
SLOW = (255, 232, 186)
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


def _cylinder(c: Canvas, x0, y0, x1, y1, title, lines):
    """A store: a box with a lid."""
    stroke, _ = PAL["purple"]
    ry, cx, rx = 12, (x0 + x1) / 2, (x1 - x0) / 2
    lid = [(cx + rx * math.cos(a / 24 * math.pi), y0 + ry + ry * math.sin(a / 24 * math.pi)) for a in range(49)]
    foot = [(cx + rx * math.cos(a / 24 * math.pi), y1 - ry + ry * math.sin(a / 24 * math.pi)) for a in range(25)]
    c.poly([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], WHITE)
    c.line([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], stroke, 2.4)
    c.poly(lid, PAL["purple"][1])
    c.line(lid, stroke, 2.4)
    y = y0 + 2 * ry + 8
    c.text(cx, y, title, 18, bold=True, anchor="m")
    for i, line in enumerate(lines):
        c.text(cx, y + 27 + i * 21, line, 15, color=QUIET, anchor="m")


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: in a chart a dash marks a value, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def _over_bar(c: Canvas, x, y, dashed=False):
    """A line that crosses the title bar at ``y`` is white there: the bar is as dark as the line."""
    c.rect(x - 2, y, x + 2, y + BAR, 0, WHITE)
    if dashed:
        for k in range(2):
            c.rect(x - 2, y + 9 + k * 23, x + 2, y + 18 + k * 23, 0, PAL["amber"][0])


def _bridge(c: Canvas, x, y, fill, upright=True):
    """Two lines cross here and are not joined: a gap in the one that was drawn before. Draw the other one afterwards."""
    a, b = (4, 9) if upright else (9, 4)
    c.rect(x - a, y - b, x + a, y + b, 0, fill)


def _join(c: Canvas, x, y, color=EDGE):
    """Lines that meet here are joined."""
    c.circle(x, y, 6, color)


def _table(c: Canvas, x, y, widths, head, rows, size=16, h=34, gap=6, below=()):
    """Cells as small boxes. A cell is a text, or (text, fill). ``below`` is a second line under each head. Returns the y
    below the table."""
    cx = x
    for i, (w, t) in enumerate(zip(widths, head)):
        c.text_c(cx + w / 2, y + 10, t, size - 1, bold=True)
        if text_width(t, size - 1, True) > w + gap:
            c.problems.append(f"head too narrow for {t!r}")
        if below:
            c.text_c(cx + w / 2, y + 31, below[i], size - 1, color=QUIET)
            if text_width(below[i], size - 1) > w + gap:
                c.problems.append(f"head too narrow for {below[i]!r}")
        cx += w + gap
    y += 47 if below else 26
    for row in rows:
        cx = x
        for w, cell in zip(widths, row):
            text, fill = cell if isinstance(cell, tuple) else (cell, None)
            if not text:
                cx += w + gap  # the same as in the row above
                continue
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
def _serving(c: Canvas) -> None:
    red = PAL["red"][0]
    _panel(c, 20, 124, 1780, 800, "Serving: the way of every request, and the three loops that can keep it down (red)", "blue")
    top, low, mid = 300, 530, 415
    cu = box(c, 40, 345, 200, 485, "Customers", ["wait 3 s,", "then press", "reload"], "gray", title_size=20, line_size=16)
    gw = box(c, 255, top, 530, low, "API gateway", ["1. signed login: who is it?", "2. limit for each customer", "3. room? checkouts first", "4. the limit of the guard",
                                                     "5. a deadline of 3 s", "drops X-Attempt, X-Deadline"], "blue", line_size=16)
    sh = box(c, 590, top, 830, low, "Shop service", ["waiting line, 4 workers", "asks again when no", "answer comes in 1 s", "discount of the customer"], "teal", line_size=16)
    br = box(c, 875, 382, 985, 448, "Breaker", [], "green", title_size=18)
    pr = box(c, 1030, top, 1270, low, "Price service", ["waiting line, 4 workers", "100 prices a second", "a hit: 40 ms", "a miss asks the database"], "teal", line_size=16)
    ca = box(c, 1325, 372, 1495, 512, "Price cache", ["in the memory of", "the price service,", "30 s for a price"], "purple", title_size=19, line_size=16)
    _cylinder(c, 1555, 320, 1760, 510, "Price database", ["prices, stock, versions", "at most 5 queries", "at a time: 25 a second", "the rest waits"])
    for a, b in ((cu.x1, gw.x0), (gw.x1, sh.x0), (sh.x1, br.x0), (br.x1, pr.x0)):
        c.arrow([(a, mid), (b, mid)])
    c.arrow([(pr.x1, ca.cy), (ca.x0, ca.cy)])
    c.arrow([(pr.x1, 345), (1555, 345)])
    c.text_c(1410, 328, "only after a miss", 16, color=QUIET)
    c.text_c((gw.x1 + sh.x0) / 2, mid - 22, "signed", 14, color=QUIET)

    c.arrow([(1150, top), (1150, 222), (710, 222), (710, top)], color=red, sw=4)
    c.text_c(930, 222, "Loop 1, retries: no answer in 1 s, so ask again", 17, color=red, bg=PAL["blue"][1])
    c.arrow([(1690, 510), (1690, 600), (1410, 600), (1410, ca.y1)], color=red, sw=4)
    c.text(1762, 616, "Loop 2, cold cache: rows come after 0.8 s,", 17, color=red, anchor="r")
    c.text(1762, 639, "are thrown away, and the next one misses again", 17, color=red, anchor="r")
    c.arrow([(330, low), (330, 600), (120, 600), (120, 485)], color=red, sw=4)
    c.text(40, 616, "Loop 3, late work: the page is ready after", 17, color=red)
    c.text(40, 639, "the customer has left, and they come again", 17, color=red)


def _guarding(c: Canvas) -> None:
    green, inside = PAL["green"][0], PAL["blue"][1]
    y0 = 850
    _panel(c, 90, y0, 1780, 1270, "Watching: no request waits for this", "amber")
    op = box(c, 104, 975, 264, 1065, "Operators", ["viewer, operator"], "gray", title_size=20, line_size=16)
    ad = box(c, 310, 936, 574, 1104, "Admin API", ["own login and roles", "every order in the audit,", "refused ones in a list", "of their own", "recover, or levers by hand"], "blue", title_size=20, line_size=16)
    g1 = box(c, 630, 936, 950, 1076, "Guard 1, in charge", ["stuck for 5 s? then: cut, no", "retries, empty, warm, raise,", "watch, lift"], "green", title_size=18, line_size=16)
    ju = box(c, 1155, 936, 1425, 1076, "Judge", ["hidden capacity from live", "numbers; healthy, fragile,", "too much load, stuck, ..."], "amber", title_size=20, line_size=16)
    _cylinder(c, 640, 1128, 940, 1250, "Notebook of the guard", ["who is in charge: lease, term;", "the step, written before it is done"])
    g2 = box(c, 1155, 1144, 1405, 1234, "Guard 2, stands by", ["looks too; acts when the", "lease has run out"], "green", title_size=18, line_size=16)
    c.arrow([(g2.x0, g2.cy), (940, g2.cy)])
    c.text_c(1048, g2.cy - 18, "asks to lead", 16, color=QUIET)
    _para(c, 110, 1140, "If every guard dies, the shop goes on with the last orders it was given. The limit at the door then has to be lifted by hand: the admin API needs no guard for that.", 505, 16)
    c.arrow([(op.x1, op.cy), (ad.x0, op.cy)])
    c.arrow([(ad.x1, op.cy), (g1.x0, op.cy)])
    c.arrow([(g1.x1, 1040), (ju.x0, 1040)], both=True)
    c.text_c(1052, 1058, "how is the shop?", 16, color=QUIET)
    c.arrow([(785, g1.y1), (785, 1128)], both=True)
    # The orders, up to the services: one way for the guard and for a person.
    bus = 778
    c.arrow([(660, g1.y0), (660, bus), (430, bus), (430, 530)], color=green, sw=3.5)
    c.line([(660, bus), (1045, bus)], green, 3.5)
    c.line([(550, ad.y0), (550, bus)], green, 3.5)
    c.arrow([(710, bus), (710, 530)], color=green, sw=3.5)
    c.arrow([(1045, bus), (1045, 530)], color=green, sw=3.5)
    for x in (550, 660, 710):
        _join(c, x, bus, green)
    c.text_c(430, 732, "limit at the door", 16, color=green, bg=inside)
    c.text_c(710, 732, "retries off, empty", 16, color=green, bg=inside)
    c.text_c(1045, 732, "empty, warm", 16, color=green, bg=inside)
    # The counters, down to the guard, who asks for them.
    low = 690
    for x in (710, 1045):
        _bridge(c, x, low, inside)
    c.line([(490, 530), (490, low), (1115, low)], dash=True)
    c.line([(812, 530), (812, low)], dash=True)
    c.line([(1220, 530), (1220, low), (1115, low)], dash=True)
    c.arrow([(1115, low), (1115, 980), (g1.x1, 980)], dash=True)
    c.text(1240, low - 11, "counters, read by each guard once a second", 16, color=QUIET)
    for x in (550, 660):
        _over_bar(c, x, y0)
    _over_bar(c, 1115, y0, dashed=True)
    d = {p["when"]: p for p in _g("one_request")["pages"]}["stuck"]
    x = 1450
    c.text(x, 936, "Why it never ends by itself", 18, bold=True)
    _para(c, x, 966, f"A page in the stuck shop costs {d['work_ms']} ms of work for prices and queries, and all {d['work_after_the_end_ms']} ms are done after the customer has left. "
                     f"So the price workers are busy all the time, nobody gets a page, and everybody asks again.", 312, 16)


def _three_states(c: Canvas) -> None:
    y = _panel(c, 20, 1300, 1780, 1620, "The same page in three states of the shop, at 60 pages a second (one_request.json)", "amber")
    c.arrow([(55, 1300), (55, 800)], color=PAL["amber"][0], dash=True)
    rows = []
    for p in _g("one_request")["pages"]:
        for n, a in enumerate(p["attempts"], 1):
            first = n == 1
            row = a.get("row")
            rows.append([p["when"] if first else "", (str(p["status"]), GOOD if p["status"] == 200 else BAD) if first else "", f"{p['seconds']:.2f} s" if first else "", str(n),
                         f"{a['sent']:.2f} s", f"{a['price']['waited']:.2f} s" if p["when"] == "healthy" else (f"{a['price']['waited']:.2f} s", SLOW if p["when"] != "stuck" else BAD),
                         f"{row['done']:.2f} s" if row else "was in the cache by then", ("yes", GOOD) if a["in_time"] else (f"no, given up at {a['gave_up']:.2f} s", BAD)])
    _table(c, 40, y, [210, 90, 140, 110, 130, 270, 310, 425], ["the shop is", "status", "page took", "attempt", "sent at", "waited for a price worker", "row came at", "did the answer come in time?"],
           rows, h=28, gap=5, size=15)


def architecture() -> Canvas:
    c = Canvas(1739, "Metastable failures: the cause is gone, and the shop stays down",
               "scalability/metastable-failures/ (Python 3.12, no dependencies). The product page of an online shop, and what keeps it down.")
    _serving(c)
    _guarding(c)
    _three_states(c)
    legend(c, [("gray", "people"), ("blue", "doors"), ("teal", "services"), ("purple", "stores"), ("green", "guard, brakes"), ("amber", "measures"), ("arrow", "call"),
               ("arrow-red", "a loop"), ("arrow-green", "order: guard, or by hand"), ("dash", "counters"), ("dash-amber", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _timeline(c: Canvas, x, y, w, title, rows, stop, series, top, note) -> None:
    """One loop: the trigger as a red band, then lines for each series (name, key, kind)."""
    c.text(x, y, title, 18, bold=True)
    x0, base, width, h = x + 44, y + 312, w - 64, 210
    first, last = rows[0]["from"], rows[-1]["from"] + 5
    at = lambda s: x0 + (s - first) / (last - first) * width  # noqa: E731
    c.rect(at(0), base - h, at(stop), base, 0, BAD)
    c.text_c((at(0) + at(stop)) / 2, base - h - 12, "the cause", 15, color=PAL["red"][0])
    for i in range(3):
        yy = base - i * h / 2
        c.line([(x0, yy), (x0 + width, yy)], GRID, 1.5)
        c.text(x0 - 8, yy - 10, _num(round(top * i / 2)), 14, color=QUIET, anchor="r")
    for name, key, kind in series:
        c.line([(at(r["from"] + 2.5), base - min(r[key] or 0, top) / top * h) for r in rows], PAL[kind][0], 4)
    for s in range(0, last + 1, 10):
        c.text_c(at(s), base + 14, str(s), 14, color=QUIET)
    c.text(x0 + width, base + 24, "seconds", 14, color=QUIET, anchor="r")
    xx = x + 2
    for name, key, kind in series:
        c.line([(xx, y + 48), (xx + 26, y + 48)], PAL[kind][0], 5)
        xx = c.text(xx + 32, y + 37, name, 15, color=INK)[2] + 18
    if xx > x + w:
        c.problems.append(f"legend of {title!r} too long")
    _para(c, x, base + 48, note, w - 10, 16)


def _loops_panel(c: Canvas) -> None:
    y = _panel(c, 20, 124, 1780, 650, "1. The three loops, each alone: a short cause, and what happens after it", "red")
    r = _g("retries")
    three = r["runs"][2]
    hidden = r["danger"][2]
    _timeline(c, 40, y, 560, "Loop 1: retries (3 attempts, 60 pages/s)", three["timeline"][:9], r["shock_s"],
              [("attempts/s", "attempts", "red"), ("work done/s", "done", "blue"), ("useful/s", "answers", "green")], 200,
              f"The price servers stop for {_num(r['shock_s'])} s. Then every answer comes too late, and each page asks 3 times. Danger above {hidden['formula']} pages/s; measured {hidden['measured']}.")
    d = _g("cold_cache")
    cold = next(x for x in d["runs"] if x["load"] == 30.0 and x["shock"] == "database stops 10 s")
    _timeline(c, 620, y, 560, "Loop 2: a cold cache (30 pages/s)", cold["timeline"][:9], 10,
              [("hit ratio %", "hit_pct", "purple"), ("queries/s", "queries", "red"), ("useful/s", "answers", "green")], 100,
              f"The database stops for 10 s. Rows come late and are thrown away, prices expire, more queries come. Danger above {_num(d['ratios'][0]['hidden_formula'])} pages/s, "
              f"whatever the hit ratio was.")
    late = _g("late_work")
    rows = late["timelines"]["people press reload once"][:9]
    alone = late["timelines"]["alone"][:9]
    merged = [{**a, "alone": b["answers"]} for a, b in zip(rows, alone)]
    drains = late["drains"][0]
    _timeline(c, 1200, y, 560, "Loop 3: a line of late work (60 pages/s)", merged, late["stop_s"],
              [("attempts/s", "attempts", "red"), ("useful/s", "answers", "green"), ("useful/s, no reloads", "alone", "teal")], 200,
              f"Alone the line drains, in {drains['formula_s']} s by the formula. It is a long outage and not a stuck one. When people press reload once, it never drains.")


def _map_panel(c: Canvas) -> None:
    d = _g("danger_map")
    y = _panel(c, 20, 680, 1780, 1302, "2. The map: load against the size of the shock, and what the formula had said (danger_map.json)", "blue")
    cw, ch, colors = 46, 40, {"at once": GOOD, "slowly": SLOW, "stuck": (236, 120, 120)}
    for i, m in enumerate(d["maps"]):
        x0, y0 = 88 + i * 432, y + 62
        c.text(x0 - 44, y - 2, {"retries": "Loop 1: retries", "cold cache": "Loop 2: cold cache", "late work": "Loop 3: late work", "all three": "All three"}[m["loop"]], 18, bold=True)
        note = "" if any(sq["predicted"] == "stuck" for row in m["rows"] for sq in row["squares"]) else "; it never says stuck: no line"
        c.text(x0 - 44, y + 24, f"formula wrong in {m['wrong']} of {m['squares']}{note}", 15, color=QUIET)
        for r, row in enumerate(m["rows"]):
            c.text(x0 - 11, y0 + r * ch + 10, _num(round(row["load"])), 14, color=QUIET, anchor="r")
            for k, sq in enumerate(row["squares"]):
                x, yy = x0 + k * cw, y0 + r * ch
                c.rect(x, yy, x + cw - 3, yy + ch - 3, 4, colors[sq["verdict"]])
                text = "" if sq["verdict"] == "stuck" else ("0" if sq["seconds"] == 0 else str(sq["seconds"]))
                if sq["verdict"] != sq["predicted"]:
                    text = "X"
                if text:
                    c.text_c(x + (cw - 3) / 2, yy + (ch - 3) / 2, text, 14, bold=text == "X")
        # The predicted border of "stuck": a line around those squares.
        stuck = [[sq["predicted"] == "stuck" for sq in row["squares"]] for row in m["rows"]]
        for r in range(len(stuck)):
            for k in range(len(stuck[0])):
                if not stuck[r][k]:
                    continue
                x, yy = x0 + k * cw - 1.5, y0 + r * ch - 1.5
                if k == 0 or not stuck[r][k - 1]:
                    c.line([(x, yy), (x, yy + ch)], INK, 4)
                if r + 1 == len(stuck) or not stuck[r + 1][k]:
                    c.line([(x, yy + ch), (x + cw, yy + ch)], INK, 4)
        for k, s in enumerate(d["shocks"]):
            c.text_c(x0 + k * cw + cw / 2, y0 + 9 * ch + 14, _num(round(s["size"])), 14, color=QUIET)
    yy = y + 62 + 9 * 40 + 40
    c.text(44, yy, "Left: pages a second. Below: seconds of capacity that the shock takes away. In a square: seconds until the shop is well again.", 16, color=QUIET)
    x = 44
    for kind, what in (("at once", "well within 5 s"), ("slowly", "comes back, slowly"), ("stuck", "stuck")):
        c.rect(x, yy + 32, x + 32, yy + 54, 4, colors[kind])
        x = c.text(x + 42, yy + 33, what, 16)[2] + 34
    c.line([(46, yy + 88), (46, yy + 68), (78, yy + 68)], INK, 4)
    x = c.text(86, yy + 67, "from this line on, to the right and up, the formula says stuck", 16)[2] + 34
    c.text(x, yy + 67, "X", 16, bold=True)
    c.text(x + 20, yy + 67, "the formula had said another color than the one that was measured", 16)


def _drill_panel(c: Canvas) -> None:
    d = _g("recovery_drill")
    right = d["ways"][0]
    y = _panel(c, 20, 1326, 1780, 2096, f"3. The drill, step by step at {_num(round(d['load']))} pages/s: down for {right['down_s']} s instead of for ever (recovery_drill.json)", "green")
    names = {"stuck": "still stuck, the cause is gone", "cut": "cut the load", "no_retries": "stop the retries", "empty": "empty the lines", "warm": "warm the cache",
             "raise": "let more people in", "watch": "watch", "lift": "lift the limit"}
    rows, before = [], None
    for i, s in enumerate(right["steps"]):
        cells = [_num(s["limit"]) if s["limit"] else "no limit", _num(s["price_line"]), _num(s["database_line"]), f"{s['hit_pct']}%", str(s["answers"])]
        row = [str(i), f"{_num(s['at_s'])} s", names[s["step"]]]
        for k, cell in enumerate(cells):
            jump = before is not None and cell != before[k] and (k == 0 or (k in (1, 2) and cell == "0" and before[k] not in ("0", "1")) or (k == 4 and s["answers"] >= before[5] + 5))
            row.append((cell, CHANGED if k == 0 else GOOD) if jump else cell)
        rows.append(row)
        before = [*cells, s["answers"]]
    _table(c, 40, y, [44, 80, 300, 130, 150, 160, 110, 150], ["", "time", "step", "let in/s", "prices waiting", "queries waiting", "hit ratio", "useful pages/s"], rows, h=33, gap=6)
    c.rect(40, 1978, 72, 2000, 4, CHANGED, INK, 1.5)
    x = c.text(82, 1979, "the limit has changed", 16)[2] + 34
    c.rect(x, 1978, x + 32, 2000, 4, GOOD, INK, 1.5)
    c.text(x + 42, 1979, "the line is gone, or clearly more people get their page", 16)
    x = 1220
    c.text(x, y, "The other ways out", 18, bold=True)
    yy = y + 6
    out = []
    for w in d["ways"][1:]:
        out.append([w["way"], (f"{w['down_s']} s", GOOD) if w["down_s"] is not None else ("still down", BAD), _num(w["lost"])])
    yy = _table(c, x, yy + 24, [370, 100, 70], ["what is done", "down for", "lost"], out, size=14, h=32, gap=5)
    yy = _para(c, x, yy + 12, f"The right order loses {_num(right['lost'])} visits. None of the first six ways ends the outage: each leaves a loop closed, or lets it close again.", 540, 16)
    c.text(x, yy + 14, "How fast may they come back?", 18, bold=True)
    warm = [r for r in d["how_fast"] if r["warm"]]
    cold = [r for r in d["how_fast"] if not r["warm"]]
    fell = lambda r: f", fell back {r['falls']} times" if r["falls"] else ""  # noqa: E731
    cell = lambda r: (f"{r['down_s']} s{fell(r)}", SLOW if r["falls"] else GOOD) if r["down_s"] is not None else (f"down{fell(r)}", BAD)  # noqa: E731
    _table(c, x, yy + 44, [200, 120, 215], ["more pages/s each second", "cache warmed", "not warmed"], [[_num(a["pages_per_second_each_second"]), cell(a), cell(b)] for a, b in zip(warm, cold)],
           size=14, h=30, gap=5)


def algorithms() -> Canvas:
    c = Canvas(2181, "Metastable failures: three loops, where the danger begins, and the way out",
               "Every number is read from scalability/metastable-failures/tests/regression/golden/ (virtual clock, fixed seeds).")
    _loops_panel(c)
    _map_panel(c)
    _drill_panel(c)
    legend(c, [("red", "load; stuck, still down"), ("green", "useful pages; it ended well"), ("blue", "work done"), ("purple", "cache"), ("teal", "useful, no reloads"), ("amber", "changed; slow, or fell back")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _fix_panel(c: Canvas) -> None:
    d = _g("which_fix")
    y = _panel(c, 20, 124, 1780, 1062, f"1. Which fix breaks which loop, at {_num(round(d['load']))} pages/s? And what does it cost on an ordinary day? (which_fix.json)", "teal")
    columns = {"retries": ("retries", "price servers stop 5 s"), "cold cache, all lost": ("cold cache", "cache lost, database stops 5 s"),
               "cold cache, database stopped": ("cold cache", "database stops 10 s"), "late work and reloads": ("late work, reloads", "price servers stop 5 s"),
               "all three": ("all three", "both stop 5 s, cache lost")}
    rows = []
    for r in d["rows"]:
        cells = [r["fix"]]
        for loop in columns:
            run = r["loops"][loop]
            if run["verdict"] == "stuck":
                share = run["served_at_the_end_pct"]
                if run["line_at_the_end_s"] < 1 and share + run["refused_at_the_end_pct"] >= 99:
                    cells.append((f"{share}%, the door refuses the rest", SLOW))
                else:
                    cells.append(("stuck", BAD) if share < 5 else (f"{share}% served", BAD if share < 90 else SLOW))
            else:
                cells.append((f"{run['seconds']} s", GOOD if run["seconds"] <= 15 else SLOW))
        day = r["day"]
        cost = [f"{day['failed_pct']}% fail"] if day["failed_pct"] else []
        cost += [f"p99 {day['p99_ms']:,} ms"] if day["p99_ms"] > 600 else []
        if day["price_servers"] > 1:
            cost = ["twice the bill" if day["databases"] > 1 else "price servers x2"]
        dear = day["failed_pct"] >= 0.1 or day["p99_ms"] > 600 or day["price_servers"] > 1
        cells.append((", ".join(cost), SLOW) if dear else ", ".join(cost) or "nothing")
        rows.append(cells)
    c.text(40, y - 2, "30 s: that long after the shock the shop is well again. 26% served: after three minutes it is not over, and in the last half minute that many got a page.", 16, color=QUIET)
    c.text(40, y + 20, "Stuck: below 5%. Green: well within 15 s. Amber: later, or no line is left and the door sends people away, or nine of ten are served and the lines stay full. Red: down.", 16, color=QUIET)
    _table(c, 40, y + 52, [308, 190, 276, 276, 196, 220, 224], ["fix, alone", *(a for a, _ in columns.values()), "ordinary day"], rows, size=15, h=30, gap=5,
           below=["", *(b for _, b in columns.values()), "what it costs"])


def _capacity_curve(c: Canvas) -> None:
    d = _g("cold_cache")
    y = _panel(c, 20, 1092, 890, 1582, "2. A better hit ratio lifts the advertised capacity, not the hidden one", "purple")
    x0, base, w, h, top = 90, y + 330, 760, 270, 150
    for v in (0, 50, 100, 150):
        yy = base - v / top * h
        c.line([(x0, yy), (x0 + w, yy)], GRID, 1.5)
        c.text(x0 - 8, yy - 10, str(v), 14, color=QUIET, anchor="r")
    n = len(d["ratios"])
    for i, r in enumerate(d["ratios"]):
        x = x0 + 24 + i * w / n
        for k, (value, kind) in enumerate(((r["advertised"], "blue"), (r["hidden"], "red"))):
            stroke, fill = PAL[kind]
            c.rect(x + k * 56, base - value / top * h, x + k * 56 + 50, base, 4, fill, stroke, 2.5)
            c.text_c(x + k * 56 + 25, base - value / top * h - 13, _num(value), 14)
        c.text_c(x + 53, base + 16, f"{r['hit_pct']}%", 16, bold=True)
    c.text(40, y - 2, "Pages/s, measured, for five hit ratios. Blue: served on a quiet day.", 16, color=QUIET)
    c.text(40, y + 20, "Red: below this it comes back after any shock.", 16, color=QUIET)
    _para(c, 40, base + 36, "The distance between the two is what one shock can take from you. A cache that got better has made the shop cheaper and more fragile.", 830, 16)


def _alarm_panel(c: Canvas) -> None:
    d = _g("early_warning")
    y = _panel(c, 910, 1092, 1780, 1582, "3. A day of growing traffic: which alarm sees it coming?", "amber")
    x0, base, w, h, top = 970, y + 214, 770, 170, 100
    hours = d["hours"]
    for hour in hours:
        if hour["after_a_shock"] == "stuck":
            x = x0 + hour["hour"] * w / 24
            c.rect(x, base - h, x + w / 24, base, 0, BAD)
    for v in (0, 50, 100):
        c.line([(x0, base - v / top * h), (x0 + w, base - v / top * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / top * h - 10, str(v), 14, color=QUIET, anchor="r")
    c.line([(x0 + (hour["hour"] + 0.5) * w / 24, base - hour["load"] / top * h) for hour in hours], PAL["blue"][0], 4)
    steps = [(x0 + (hour["hour"] + k) * w / 24, base - hour["hidden"] / top * h) for hour in hours for k in (0, 1)]
    c.line(steps, PAL["red"][0], 2.5, dash=True)
    for t in range(0, 25, 6):
        c.text_c(x0 + t * w / 24, base + 18, f"{t}:00", 14, color=QUIET)
    c.text(930, y - 2, "Blue: pages/s. Dashed: hidden capacity, as the guard sees it. Red: a stop of 3 s is enough.", 16, color=QUIET)
    rows = [[a["alarm"], "never" if a["first"] is None else f"{a['first']}:00", (str(a["right"]), GOOD if a["missed"] == 0 else BAD), (str(a["missed"]), BAD if a["missed"] else GOOD),
             (str(a["false"]), BAD) if a["false"] else "0"] for a in d["alarms"]]
    _table(c, 930, base + 34, [330, 130, 110, 110, 110], ["alarm", "first at", "right", "missed", "false"], rows, size=15, h=30, gap=5)


def _day_panel(c: Canvas) -> None:
    d = _g("day")
    y = _panel(c, 20, 1612, 1780, 2192, "4. One day with four small troubles, and nobody to help (day.json, a simulation)", "blue")
    kinds = ("red", "amber", "purple", "teal", "green")
    x = 40
    for r, kind in zip(d["runs"], kinds):
        c.line([(x, y + 12), (x + 40, y + 12)], PAL[kind][0], 5)
        x = c.text(x + 50, y, r["version"], 17)[2] + 36
    x0, base, w, h = 100, y + 260, 1080, 180
    for v in (0, 50, 100):
        c.line([(x0, base - v / 100 * h), (x0 + w, base - v / 100 * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / 100 * h - 10, f"{v}%", 14, color=QUIET, anchor="r")
    c.text(x0, base - h - 34, "useful pages, hour by hour", 16, bold=True)
    for r, kind in reversed(list(zip(d["runs"], kinds))):
        c.line([(x0 + (n["hour"] + 0.5) * w / 24, base - n["useful_pct"] / 100 * h) for n in r["hours"]], PAL[kind][0], 4)
    for t in range(0, 25, 4):
        c.text_c(x0 + t * w / 24, base + 18, f"{t}:00", 14, color=QUIET)
    x = 1230
    c.text(x, base - h - 34, "What goes wrong", 18, bold=True)
    yy = base - h - 2
    for hour, what in d["trouble"].items():
        c.text(x, yy, f"{hour}:00", 16, bold=True)
        c.text(x + 70, yy, what, 16)
        yy += 28
    each = [d["runs"][1]["hours"][int(hour)]["down_min"] for hour in d["trouble"]]
    _para(c, x, yy + 6, "As usually built, the first of them ends the day. The usual fixes save it, with half a minute to three minutes of trouble each time. "
                        "The guard alone serves a little more and is down for half as long. With every fix there is little left for it to do.", 520, 16)
    if not 0.4 <= min(each) < max(each) <= 3:
        c.problems.append(f"half a minute to three minutes? {each}")
    rows = []
    for r in d["runs"]:
        good = r["down_min"] < 10
        rows.append([r["version"], f"{_num(r['useful'])} of {_num(r['visits'])}", (f"{r['useful_pct']}%", GOOD if good else BAD), (f"{r['down_min']} min", GOOD if good else BAD),
                     f"{r['p50_ms']}, {r['p95_ms']}, {r['p99_ms']:,} ms", _num(r["attempts_per_page"]), _num(r["queries_per_answer"]), str(r["recoveries"])])
    _table(c, 40, base + 44, [310, 270, 110, 130, 220, 170, 200, 190], ["version", "useful pages", "share", "down", "p50, p95, p99", "attempts per page", "queries per useful page", "recoveries by guard"], rows, size=15, h=32)


def _plan_panel(c: Canvas) -> None:
    d = _g("capacity_plan")
    y = _panel(c, 20, 2222, 1780, 2502, "5. Capacity plan (capacity_plan.json)", "gray")
    p = d["plans"]
    rows = [["pages/s at the peak"] + [_num(x["peak"]) for x in p], ["advertised capacity"] + [_num(x["advertised"]) for x in p],
            ["hidden capacity, as usually built"] + [(_num(x["hidden"]), BAD) for x in p], ["hidden capacity, with every fix"] + [(_num(x["hidden_with_every_fix"]), GOOD) for x in p],
            ["warming 60% with one database"] + [f"{_num(x['warm_s_one_database'])} s" for x in p]]
    _table(c, 40, y, [340, 150, 150, 150], ["", "1x", "10x", "100x"], rows, h=30)
    small = d["by_itself"][0]
    x = 920
    c.text(x, y, "What changes with the size", 18, bold=True)
    yy = _para(c, x, y + 30, "The two capacities grow in step, so the danger is the same share of the load at every size. What grows is the time to warm a cache from one database: "
                             "it has to be split before the shop is a hundred times as large.", 830, 16)
    _para(c, x, yy + 10, f"A small shop is worse. At {small['size']}x the size and the same share of its capacity, it fell over by itself, without any cause, in {small['fell']} of {small['days']} runs of ten minutes: "
                         f"with one query at a time, chance alone makes a line long enough.", 830, 16)


def scaling() -> Canvas:
    c = Canvas(2626, "Metastable failures: what helps, what it costs, and one day",
               "Every number is read from scalability/metastable-failures/tests/regression/golden/ (virtual clock, fixed seeds).")
    _fix_panel(c)
    _capacity_curve(c)
    _alarm_panel(c)
    _day_panel(c)
    _plan_panel(c)
    _key(c, [("green", "good"), ("red", "stuck, down"), ("amber", "usual fixes; slow, or a price to pay"), ("blue", "load, or advertised"), ("purple", "the guard alone"), ("teal", "every fix, no guard"), ("gray", "the plan"), ("dash-red", "hidden capacity")])
    return c


# ---------------------------------------------------------------------------
# lld: the parts inside the services
# ---------------------------------------------------------------------------
def _class(c: Canvas, x0, y0, x1, name, file, calls, fields=(), kind="teal"):
    """A class or a module: name and file, what is called on it, and below, on purple, the data it keeps."""
    stroke, fill = PAL[kind]
    low = y0 + 56 + 22 * len(calls) + (22 * len(fields) + 12 if fields else 4)
    c.rect(x0, y0, x1, low, 12, fill, stroke, 2.5)
    if fields:
        c.rect(x0 + 3, low - 22 * len(fields) - 9, x1 - 3, low - 3, 9, PAL["purple"][1])
    c.text(x0 + 12, y0 + 6, name, 18, bold=True)
    c.text(x0 + 12, y0 + 29, file, 15, color=QUIET)
    y = y0 + 53
    if text_width(file, 15) > x1 - x0 - 20:
        c.problems.append(f"{name}: too wide: {file!r}")
    for i, line in enumerate([*calls, *fields]):
        if i == len(calls):
            y = low - 22 * len(fields) - 7
        c.text(x0 + 12, y, line, 15, color=INK if i < len(calls) else PAL["purple"][0])
        if text_width(line, 15) > x1 - x0 - 22:
            c.problems.append(f"{name}: too wide: {line!r} by {round(text_width(line, 15) - (x1 - x0 - 22))}")
        y += 22
    return Box(x0, y0, x1, low)


def _step(c: Canvas, x, y, name, color=EDGE):
    """The number of a call, beside its line."""
    c.circle(x, y, 12, color)
    c.text_c(x, y, name, 14, bold=True, color=WHITE)


def _lane(c: Canvas, x0, y0, x1, y1, title, kind):
    """The process that the boxes in it belong to."""
    stroke, _ = PAL[kind]
    c.rect(x0, y0, x1, y1, 16, ZONE_FILL, stroke, 2)
    c.text(x0 + 16, y0 + 9, title, 18, bold=True, color=stroke)


def lld() -> Canvas:
    c = Canvas(2245, "Metastable failures: inside the services, and the calls in their order",
               "scalability/metastable-failures/metastable/. Names and files as in the code. Numbers: one page. Letters: one round of the guard.")
    green = PAL["green"][0]
    top, low = 212, 1008
    _lane(c, 20, top, 560, low, "Gateway", "blue")
    _lane(c, 630, top, 1170, low, "Shop service", "teal")
    _lane(c, 1240, top, 1780, low, "Price service, with its cache and database", "teal")

    # The gateway.
    cu = box(c, 87, 124, 247, 172, "Customers", [], "gray", title_size=18)
    door = _class(c, 52, 258, 282, "CustomerDoor", "doors.py", ["handle(request)", "_page(), _response()"], (), "blue")
    keys = _class(c, 338, 258, 544, "Functions", "keys.py", ["read_login()", "sign_call(), check_call()"], (), "blue")
    gate = _class(c, 52, 414, 282, "Gateway", "gateway.py", ["open(), _refusal()", "set_limit()"], ["inside, limit, count", "_customers, _failed"], "blue")
    bucket = _class(c, 338, 414, 544, "TokenBucket", "gateway.py", ["take(), charge(), wait()"], ["rate, burst, _tokens, _at"], "green")
    visit = _class(c, 52, 626, 282, "_Visit", "gateway.py", ["_time_is_over()", "_end(page)"], ["_call, _timer, _reply", "Page (shop_service.py):", "id, status, customer, old,", "product, price_cents,", "stock, attempts"], "blue")
    slink = _class(c, 336, 626, 546, "ShopLink", "live.py", ["send(call, reply)"], ["PageCall", "(shop_service.py):", "id, customer, group,", "kind, product, left"], "blue")
    control = _class(c, 52, 872, 282, "GatewayControl", "doors.py", ["_stats(), _order(): limit"], ["gate: term, number"], "blue")
    c.arrow([(cu.cx, cu.y1), (cu.cx, door.y0)])
    _step(c, 187, 193, "1")
    c.arrow([(door.x1, 310), (keys.x0, 310)])
    _step(c, 306, 290, "2")
    c.arrow([(167, door.y1), (167, gate.y0)])
    _step(c, 187, 384, "3")
    c.arrow([(gate.x1, 480), (bucket.x0, 480)])
    _step(c, 306, 460, "4")
    c.arrow([(167, gate.y1), (167, visit.y0)])
    _step(c, 187, 594, "5")
    c.arrow([(visit.x1, 690), (slink.x0, 690)])
    _step(c, 306, 670, "6")
    c.arrow([(control.x0, 926), (36, 926), (36, 490), (gate.x0, 490)], color=green, sw=3.5)

    # The shop service.
    sdoor = _class(c, 662, 258, 892, "ShopDoor", "doors.py", ["_work(): /pages", "_order(): retries, empty"], ["gate: term, number"])
    shop = _class(c, 662, 446, 892, "ShopService", "shop_service.py", ["handle(call, reply)", "pause(attempt), restart()"], ["retries_on, count, _open"])
    st1 = _class(c, 948, 446, 1154, "Station", 'station.py: "shop"', ["submit(job), fill()"], ["Job: came, began, cost,", "deadline, done, dropped"])
    work = _class(c, 662, 648, 892, "_Work", "shop_service.py", ["begin(), _ask()", "_answer(), _timed_out()", "_again(), finish()"], ["attempt, deadline, call"])
    breaker = _class(c, 944, 640, 1158, "CircuitBreaker", "breaker.py", ["allow(), result()"], ["_last, _open_until, _probe"], "green")
    budget = _class(c, 948, 776, 1154, "RetryBudget", "breaker.py", ["first(), take()"], ["ratio, most, saved"], "green")
    plink = _class(c, 652, 862, 902, "PriceLink", "live.py", ["send(call, reply)"], ["PriceCall (price_service.py):", "id, product, left"])
    c.arrow([(slink.x1, 690), (578, 690), (578, 284), (sdoor.x0, 284)])
    _step(c, 645, 264, "7")
    c.arrow([(777, sdoor.y1), (777, shop.y0)])
    _step(c, 797, 416, "8")
    c.arrow([(shop.x1, 490), (st1.x0, 490)])
    _step(c, 916, 470, "9")
    c.arrow([(1051, st1.y1), (1051, 612), (777, 612), (777, work.y0)])
    _step(c, 916, 593, "10")
    c.arrow([(work.x1, 690), (breaker.x0, 690)])
    c.arrow([(work.x1, 760), (920, 760), (920, 826), (budget.x0, 826)])
    _step(c, 916, 670, "11")
    c.arrow([(777, work.y1), (777, plink.y0)])
    _step(c, 797, 829, "12")

    # The price service.
    pdoor = _class(c, 1272, 258, 1512, "PriceDoor", "doors.py", ["_work(): /prices", "_order(): empty, warm, price"], ["gate: term, number"])
    price = _class(c, 1272, 446, 1512, "PriceService", "price_service.py", ["handle(call, reply)", "_look(), _start(), _row()", "_give_up(), _try_old()", "warm(), set_price()"],
                   ["_shared: product to _Fetch"])
    st2 = _class(c, 1564, 446, 1764, "Station", 'station.py: "price"', ["submit(job), fill()"], ["waiting, running: Jobs"])
    cache = _class(c, 1564, 592, 1764, "PriceCache", "cache.py", ["fresh(), old(), fill()", "forget(), most_asked()"], ["Entry: row, fresh_until"])
    data = _class(c, 1272, 804, 1512, "Database", "database.py", ["query(product, done, lost)", "write()"], ["Row: product, price_cents,", "stock, version"])
    st3 = _class(c, 1564, 824, 1764, "Station", 'station.py: "database"', ["submit(job), fill()"], ["waiting, running: Jobs"])
    c.arrow([(plink.x1, 934), (1188, 934), (1188, 284), (pdoor.x0, 284)])
    _step(c, 1255, 264, "13")
    c.arrow([(1392, pdoor.y1), (1392, price.y0)])
    _step(c, 1412, 416, "14")
    c.arrow([(price.x1, 500), (st2.x0, 500)], both=True)
    _step(c, 1538, 478, "15")
    c.arrow([(price.x1, 616), (cache.x0, 616)])
    _step(c, 1538, 594, "16")
    c.arrow([(1392, price.y1), (1392, data.y0)])
    _step(c, 1412, 712, "17")
    c.arrow([(data.x1, 880), (st3.x0, 880)], both=True)
    _step(c, 1538, 858, "18")

    # The guard.
    y0, y1 = 1060, 1652
    _lane(c, 190, y0, 1780, y1, "", "green")
    c.text(640, y0 + 9, "Guard and operators' door: no page waits for this", 18, bold=True, color=green)
    op = box(c, 44, 1290, 160, 1344, "Operators", [], "gray", title_size=16)
    fleet = box(c, 210, 1102, 1750, 1188, "HttpFleet (live.py): signed POST calls to /control/..., each order with the term and a number of its own", ["read(), apply(term, levers), set_limit(term, limit), set_retries(term, on), empty(term), warm(term, popular, lanes), set_price(term, product, price_cents)", "Levers (levers.py): limit, retries"], "green",
                title_size=18, line_size=15)
    admin = _class(c, 210, 1254, 430, "AdminDoor", "admin.py", ["handle(request)", "_enter(), _take_over()"], ["audit, turned_away"], "blue")
    guard = _class(c, 520, 1238, 800, "Guard", "guard.py", ["round(), _round(), begin()", "_go_on(), _step(), _put()", "leave_it_to(term, name)"], ["state, seen_stuck, on", "plan: patience, cut_to, lease"], "green")
    judge = _class(c, 910, 1254, 1160, "Judge", "watching.py", ["look(reading), capacity()"], ["last: 30 times a Reading"], "amber")
    form = _class(c, 1270, 1254, 1540, "Functions", "formulas.py", ["capacity(), attempts_sent()"], ["Capacity: advertised, hidden"], "amber")
    thread = _class(c, 210, 1480, 430, "Service", "server.py", ["_look(): a thread"], (), "green")
    note = _class(c, 520, 1462, 800, "Notebook", "store.py", ["lead(), write()", "take_over(), release()"], ["term, _holder, _until", "Recovery: step, since, began,", "limit, base, falls, reason"], "purple")
    c.arrow([(op.x1, op.cy), (admin.x0, op.cy)])
    c.arrow([(320, admin.y0), (320, fleet.y1)], color=green, sw=3.5)
    c.arrow([(admin.x1, 1286), (guard.x0, 1286)])
    c.arrow([(thread.x1, 1530), (475, 1530), (475, 1340), (guard.x0, 1340)], color=green, sw=3.5)
    _step(c, 497, 1400, "a", green)
    _bridge(c, 475, 1504, ZONE_FILL)
    c.arrow([(admin.x1, 1340), (450, 1340), (450, 1504), (note.x0, 1504)])
    c.arrow([(660, guard.y0), (660, fleet.y1)], color=green, sw=3.5)
    _step(c, 640, 1218, "b", green)
    _step(c, 680, 1218, "g", green)
    c.arrow([(660, guard.y1), (660, note.y0)], color=green, sw=3.5)
    _step(c, 640, 1436, "c", green)
    _step(c, 680, 1436, "f", green)
    c.arrow([(guard.x1, 1310), (judge.x0, 1310)], color=green, sw=3.5)
    _step(c, 850, 1290, "d", green)
    c.arrow([(judge.x1, 1310), (form.x0, 1310)], color=green, sw=3.5)
    _step(c, 1210, 1290, "e", green)
    c.arrow([(230, fleet.y0), (230, control.y1)], color=green, sw=3.5)
    _step(c, 250, 1030, "h", green)
    c.arrow([(606, fleet.y0), (606, 336), (sdoor.x0, 336)], color=green, sw=3.5)
    _step(c, 626, 1030, "h", green)
    c.arrow([(1216, fleet.y0), (1216, 336), (pdoor.x0, 336)], color=green, sw=3.5)
    _step(c, 1236, 1030, "h", green)
    # The steps of the recovery.
    c.text(910, 1454, "Recovery.step, at most one step in each round", 16, bold=True)
    x, chips = 910, {}
    for name in ("cut", "no_retries", "empty", "warm", "raise", "watch", "lift", "idle"):
        k = chips[name] = chip(c, x, 1484, name, "green", size=16, h=32)
        if name != "cut":
            c.arrow([(k.x0 - 34, 1500), (k.x0, 1500)], color=green)
        x = k.x1 + 34
    c.arrow([(note.x1, 1500), (910, 1500)], dash=True)
    c.arrow([(chips["watch"].cx, 1516), (chips["watch"].cx, 1542), (chips["cut"].cx, 1542), (chips["cut"].cx, 1516)], color=green)
    c.line([(chips["raise"].cx, 1516), (chips["raise"].cx, 1542)], color=green)
    c.text(chips["watch"].cx + 14, 1532, "too much: back to cut", 16, color=green)

    # The calls in words.
    y = _panel(c, 20, 1688, 1780, 2127, "The calls in words", "gray")
    columns = [(40, 510, EDGE, [
        ("1", "GET /products/p-007 comes in: handle()"), ("2", "read_login(): only the signed login says who it is"), ("3", "open(): a number for the page, then _refusal()"),
        ("4", "take(): from the customer's bucket, then the guard's"), ("5", "let in; the timer ends the page after 3 s"), ("6", "send(): a PageCall, signed for the shop"),
        ("7", "POST /pages: check_call(), then _work()"), ("8", "handle(): one _Work and one Job"), ("9", "submit(): a worker or the line; full is \"busy\""),
        ("10", "after 4 ms the job is done: begin()"), ("11", "allow() asks the breaker; first() pays into the budget")]),
        (610, 560, EDGE, [
            ("12", "send(): a PriceCall, and a timer of 1 s"), ("13", "POST /prices: check_call(), then _work()"), ("14", "handle(): a Job of 40 ms"), ("15", "submit(); when it is done: _look()"),
            ("16", "fresh(): a hit is answered here"), ("17", "a miss: _start(), query(); after 0.8 s _give_up()"), ("18", "at most 5 at a time, 200 ms; then _row()"),
            ("", "Back: fill() the cache, _answer(), finish(), _end()."), ("", "No answer in 1 s: _timed_out(), _again(). If attempts,"), ("", "retries_on, time and take() allow it: _ask(). Loop 1."),
            ("", "Nobody waits: _row() drops the row, unless late_fill. Loop 2.")]),
        (1210, 550, green, [
            ("a", "once a second: round()"), ("b", "read(): the counters of the three services"), ("c", "lead(): the term, or None for the other guard"),
            ("d", "look(): the state. Stuck 5 times in a row?"), ("e", "capacity(): hidden and advertised, from live numbers"), ("f", "write(term, recovery): the step is written first"),
            ("g", "_put(): then it is done, with apply() and empty()"), ("h", "Gate.check(term, number): an old order gets 409"), ("", "warm() is asked again in each round of warm and raise."),
            ("", "By hand: take_over(), a new term, then HttpFleet. A lever"), ("", "first ends a recovery: leave_it_to(). The button: begin(),"), ("", "then release() for the guard.")])]
    for x, width, color, rows in columns:
        yy = y + 14
        for name, words in rows:
            if name:
                _step(c, x + 12, yy, name, color)
            c.text(x + 34, yy - 11, words, 16)
            if text_width(words, 16) > width - 34:
                c.problems.append(f"too long: {words!r}")
            yy += 31
    c.arrow([(30, 1688), (30, low)], dash=True)
    c.arrow([(900, 1688), (900, y1)], dash=True)
    legend(c, [("gray", "people, words"), ("blue", "doors"), ("teal", "services"), ("green", "guard, brakes"), ("amber", "measures"), ("purple", "data that is kept or handed over"), ("arrow", "a page, a call"),
               ("arrow-green", "the guard, and orders"), ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# deployment: how it would run on AWS
# ---------------------------------------------------------------------------
# Number, where, the default in the AWS documentation, the loop, and the value for this shop.
DEPLOY_ROWS = [
    ["1", "load balancer", "keeps a silent connection for 60 s", "3, late work", "the gateway answers after 3 s at the latest; leave the 60 s"],
    ["2", "Service Connect", "tries a failed connection 2 more times; waits 15 s for an answer", "1, retries", "wait 3 s for the shop, 1 s for a price; count its tries as well"],
    ["3", "health check of a container", "none; one that you add: 5 s, 3 tries, 30 s apart, then a new task", "a trigger", "/health does no work and asks nobody, so a busy task stays"],
    ["4", "health check, load balancer", "5 s, 2 failures in a row, 30 s apart, then it is unhealthy", "a trigger", "the same /health: fewer gateways would be the next trigger"],
    ["5", "Application Auto Scaling", "nothing, until you set it up; then more tasks, up to a maximum", "2, cold cache", "a maximum that the database can feed; three times was too few"],
    ["6", "RDS Proxy", "a caller waits up to 120 s for a free connection", "2, cold cache", "1 s is still too long: the price service gives up after 0.5 s"],
    ["7", "failover to the standby", "takes 60 to 120 s", "a trigger", "old prices meanwhile (serve_old), and the guard afterwards"],
    ["8", "SDK, for DynamoDB", "makes 4 attempts", "none", "only guards and admin tasks use it; all tries within the lease of 5 s"],
]


def deployment() -> Canvas:
    c = Canvas(2134, "Metastable failures: how it would run on AWS",
               "Not deployed: this is the plan. One region, three zones, every service in private subnets. Red numbers: AWS settings that matter for the loops.")
    green, amber, red = PAL["green"][0], PAL["amber"][0], PAL["red"][0]
    gray = PAL["gray"][0]
    floor = (232, 236, 242)

    def mark(x, y, name):
        """The number of a row in the table below."""
        k = Box(x, y, x + 26, y + 24)
        c.rect(k.x0, k.y0, k.x1, k.y1, 6, PAL["red"][1], red, 2)
        c.text_c((k.x0 + k.x1) / 2, (k.y0 + k.y1) / 2, name, 15, bold=True, color=red)

    # Region, network, zones.
    c.rect(200, 124, 1784, 1610, 18, None, gray, 2)
    c.text(218, 134, "AWS region", 19, bold=True, color=gray)
    c.rect(214, 252, 1462, 1504, 16, ZONE_FILL, gray, 2)
    c.text(230, 261, "VPC", 18, bold=True, color=gray)
    cols = [(320 + i * 308, 616 + i * 308) for i in range(3)]
    for (x0, x1), name in zip(cols, "abc"):
        c.poly([(x0, 262), (x1, 262), (x1, 1490), (x0, 1490)], floor)
        c.text(x0 + 14, 269, f"Zone {name}", 17, bold=True, color=gray)
    mids = [(a + b) / 2 for a, b in cols]

    # In front.
    ro = box(c, 20, 170, 180, 246, "Route 53", ["name to address"], "blue", title_size=18, line_size=15)
    cu = box(c, 20, 306, 180, 384, "Customers", ["wait 3 s"], "gray", title_size=19, line_size=16)
    wa = box(c, 600, 158, 952, 224, "AWS WAF", ["web ACL: a rate limit for each address"], "blue", title_size=18, line_size=16)
    lb = box(c, 334, 306, 1218, 384, "Application Load Balancer", ["a node in the public subnet of each zone; asks GET /health of every gateway task"], "blue", title_size=19, line_size=16)
    mark(1148, 314, "1")
    mark(1182, 314, "4")
    c.arrow([(cu.cx, cu.y0), (cu.cx, ro.y1)])
    c.arrow([(cu.x1, 345), (lb.x0, 345)])
    c.arrow([(776, lb.y0), (776, wa.y1)], both=True)

    # The cluster: three services in three zones, guard and operators' door in two.
    c.rect(298, 414, 1254, 1248, 14, None, PAL["teal"][0], 2)
    c.text_c((mids[0] + mids[1]) / 2, 432, "ECS on Fargate, private subnets", 15, bold=True, color=PAL["teal"][0])
    bands = {}
    for name, y, h, kind, what, notes in (("gateway", 452, 104, "blue", "Gateway task", ["doors.py: login", "gateway.py: limits"]),
                                          ("shop", 658, 86, "teal", "Shop task", ["shop_service.py, breaker.py"]), ("price", 846, 86, "teal", "Price task", ["price_service.py"])):
        c.rect(310, y, 1242, y + h, 12, None, PAL[kind][0], 1.6)
        bands[name] = Box(310, y, 1242, y + h)
        for (x0, x1) in cols:
            box(c, x0 + 14, y + 10, x1 - 14, y + h - 10, what, notes, kind, title_size=18, line_size=16)
    for m in mids:
        c.arrow([(m, lb.y1), (m, 462)])
    for y, frm, to, text in ((584, "gateway", "shop", "Service Connect: the proxy in each gateway task picks a shop task (POST /pages)"),
                             (772, "shop", "price", "Service Connect: the proxy in each shop task picks a price task (POST /prices)")):
        bar = box(c, 334, y, 1218, y + 42, text, [], "blue", title_size=16, sw=2)
        mark(1184, y + 9, "2")
        for m in mids:
            c.arrow([(m, bands[frm].y1 - 10), (m, bar.y0)])
            c.arrow([(m, bar.y1), (m, bands[to].y0 + 10)])
    for name, y, kind, titles, note in (("guard", 1024, "green", ("Guard task 1, acts", "Guard task 2, stands by"), "guard.py, watching.py"),
                                        ("admin", 1142, "blue", ("Admin API task", "Admin API task"), "admin.py: /admin/...")):
        c.rect(310, y, 934, y + 94, 12, None, PAL[kind][0], 1.6)
        bands[name] = Box(310, y, 934, y + 94)
        for (x0, x1), title in zip(cols, titles):
            box(c, x0 + 14, y + 10, x1 - 14, y + 84, title, [note], kind, title_size=18, line_size=16)
    # Guard and operators' door reach every task by themselves.
    top = bands["gateway"].cy
    c.arrow([(310, 1166), (268, 1166), (268, top), (310, top)], color=green, sw=3.5)
    c.line([(310, bands["guard"].cy), (268, bands["guard"].cy)], green, 3.5)
    _join(c, 268, bands["guard"].cy, green)
    for name in ("shop", "price"):
        c.arrow([(268, bands[name].cy), (310, bands[name].cy)], color=green, sw=3.5)
        _join(c, 268, bands[name].cy, green)

    # Stores in the network.
    for m in mids[:2]:
        c.line([(m, 922), (m, 970)])
    c.line([(mids[0], 970), (mids[2], 970)])
    c.arrow([(mids[2], 922), (mids[2], 1320)])
    c.arrow([(mids[2], 1292), (mids[0], 1292), (mids[0], 1320)])
    for x, y in ((mids[1], 970), (mids[2], 970), (mids[2], 1292)):
        _join(c, x, y)
    px = box(c, cols[0][0] + 14, 1320, cols[0][1] - 14, 1386, "RDS Proxy", ["few connections, others wait"], "purple", title_size=18, line_size=16)
    mark(px.x1 - 32, px.y0 + 6, "6")
    ca = box(c, cols[2][0] + 14, 1320, cols[2][1] - 14, 1386, "ElastiCache, primary", ["Valkey: the price cache"], "purple", title_size=18, line_size=16)
    cr = box(c, cols[1][0] + 14, 1320, cols[1][1] - 74, 1386, "Replica", ["a copy, slightly behind"], "purple", title_size=18, line_size=16)
    db = box(c, cols[0][0] + 14, 1420, cols[0][1] - 14, 1482, "RDS for PostgreSQL", ["prices, stock, versions"], "purple", title_size=18, line_size=16)
    sb = box(c, cols[1][0] + 54, 1420, cols[1][1] - 14, 1482, "RDS standby", ["synchronous copy"], "purple", title_size=18, line_size=16)
    mark(sb.x1 - 32, sb.y0 + 6, "7")
    c.arrow([(px.cx, px.y1), (px.cx, db.y0)])
    c.arrow([(db.x1, db.cy), (sb.x0, db.cy)], dash=True)
    c.arrow([(ca.x0, ca.cy), (cr.x1, ca.cy)], dash=True)

    # The way out of the network.
    ep = box(c, 1312, 480, 1436, 1490, "Endpoints", ["the private", "way to the", "services of", "the region.", "", "No NAT, no", "way to the", "internet"], "blue", title_size=17, line_size=16)
    for name in ("gateway", "shop", "price"):
        c.arrow([(1242, bands[name].cy), (ep.x0, bands[name].cy)], dash=True)
    for name in ("guard", "admin"):
        for y, dashed in ((bands[name].cy - 14, True), (bands[name].cy + 14, False)):
            _bridge(c, mids[2], y, floor)
            c.arrow([(934, y), (ep.x0, y)], dash=dashed)
    c.text(948, 1027, "image, keys, logs", 14, color=QUIET)
    c.text(948, 1092, "the notebook", 14, color=QUIET)

    # Services of the region.
    x0, x1 = 1512, 1752
    pi = box(c, x0, 150, x1, 240, "CodePipeline", ["builds the image, runs the", "tests, starts the deploy"], "amber", title_size=18, line_size=16)
    es = box(c, x0, 290, x1, 452, "ECS scheduler", ["starts and replaces tasks,", "the new one first. With", "Application Auto Scaling:", "more price tasks, up to a", "maximum"], "amber", title_size=18, line_size=16)
    mark(x0 + 6, es.y0 + 7, "3")
    mark(x1 - 32, es.y0 + 7, "5")
    er = box(c, x0, 494, x1, 582, "Amazon ECR", ["the images, each a", "list of layers"], "purple", title_size=18, line_size=16)
    s3 = box(c, x0, 622, x1, 710, "Amazon S3", ["the layers of the images,", "by a gateway endpoint"], "purple", title_size=18, line_size=16)
    se = box(c, x0, 750, x1, 840, "Secrets Manager", ["LOGIN, ADMIN, HOP and", "CONTROL key"], "purple", title_size=18, line_size=16)
    dy = box(c, x0, 880, x1, 994, "DynamoDB", ["the guard's notebook: lease,", "term, step; written only if", "the term is still right"], "purple", title_size=18, line_size=15)
    mark(x1 - 32, dy.y0 + 7, "8")
    lo = box(c, x0, 1036, x1, 1126, "CloudWatch Logs", ["one JSON line a page,", "steps, who pressed what"], "amber", title_size=18, line_size=16)
    pr = box(c, x0, 1168, x1, 1282, "Managed Prometheus", ["GET /metrics, collected by", "a sidecar in each task;", "the alerts"], "amber", title_size=17, line_size=16)
    sn = box(c, x0, 1330, x1, 1396, "Amazon SNS", ["wakes somebody up"], "amber", title_size=18, line_size=16)
    c.arrow([(pi.cx, pi.y1), (pi.cx, es.y0)], color=amber)
    c.arrow([(pi.x1, 195), (1770, 195), (1770, er.cy), (er.x1, er.cy)], color=amber)
    c.arrow([(es.x0, 432), (1254, 432)], color=amber)
    for b in (er, s3, se, lo, pr):
        c.arrow([(ep.x1, b.cy), (b.x0, b.cy)], dash=True)
    c.arrow([(ep.x1, dy.cy), (dy.x0, dy.cy)])
    c.arrow([(pr.cx, pr.y1), (pr.cx, sn.y0)], color=amber)

    # The operators.
    op = box(c, 20, 1522, 180, 1590, "Operators", ["on call"], "gray", title_size=19, line_size=16)
    vp = box(c, 262, 1522, 660, 1590, "AWS Client VPN", ["the only way to the admin API (/admin/...)"], "blue", title_size=18, line_size=16)
    c.arrow([(op.x1, 1556), (vp.x0, 1556)])
    c.arrow([(284, vp.y0), (284, 1212), (310, 1212)])
    c.arrow([(sn.cx, sn.y1), (sn.cx, 1636), (100, 1636), (100, op.y1)], color=amber)
    c.text(700, 1524, "Two copies of each store are enough: zone c has no database.", 16, color=QUIET)
    c.text(700, 1546, "RDS Proxy has subnets in two zones and is drawn once.", 16, color=QUIET)
    c.text(700, 1568, "A dot joins lines. Where one has a gap, they only cross.", 16, color=QUIET)
    c.text_c(620, 1274, "after a miss", 16, color=QUIET)
    c.text_c(1146, 1274, "each price", 16, color=QUIET)

    # The table.
    y = _panel(c, 20, 1662, 1780, 2012, "AWS settings that feed or break a loop: the defaults come from the AWS documentation (links in the guide)", "red")
    _table(c, 40, y, [40, 250, 560, 230, 624], ["", "where", "what AWS does by default", "which loop", "what this shop would set"], DEPLOY_ROWS, size=15, h=28, gap=4)
    c.arrow([(1700, 1662), (1700, 1610)], color=red, dash=True)
    legend(c, [("gray", "people, network"), ("blue", "doors, ways"), ("teal", "services"), ("green", "guard"), ("purple", "stores"), ("amber", "deploys, measures, alerts"), ("red", "see the table"),
               ("arrow", "call"), ("dash", "at the start, logs, copies"), ("arrow-green", "orders and counters, to every task"), ("arrow-amber", "deploy, start, alert"), ("dash-red", "detail of")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling, "deployment": deployment, "lld": lld}
