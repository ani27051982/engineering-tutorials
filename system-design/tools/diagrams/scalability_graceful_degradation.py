"""Diagrams of system-design/scalability/graceful-degradation (Java 21).

architecture: a product page API per region: router, admission, brownout controller, kill
              switches, the page deadline split across parallel calls with per-call timeouts and a
              breaker per dependency (per shard for the database-backed ones), the stale cache and
              static defaults; the eight dependencies by class with their fallbacks; the sharded
              product database; checkout that re-validates; the write-path monitor.
algorithms:   (1) one page's call timeline under the deadline: parallel with per-call timeouts,
              sequential, no per-call timeouts; (2) what each dependency's outage does to the page
              for a cached and an uncached product; (3) brownout levels by second: none, naive,
              hysteresis; (4) the expensive fallback that took the database down.
scaling:      (1) the chaos load test, five configurations; (2) the full design per region and
              second; (3) degrading per shard and per region instead of globally; (4) consistency:
              stale price at checkout and the inventory oversell risk.

The measured results are read from scalability/graceful-degradation/tests/regression/golden/; a few
settings (revenue shares, CPU units, the reserve, the fault times) are typed in here.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "scalability/graceful-degradation"

CLASS_KIND = {"critical": "red", "purchase": "amber", "optional": "blue", "write": "purple"}
SOURCE_KIND = {"live": "green", "stale": "amber", "approximate": "amber", "static": "teal", "hidden": "gray",
               "missing": "red"}
LEVEL_KIND = {0: "green", 1: "amber", 2: "red", 3: "purple"}


def _lines(c, x, y, texts, size=15, step=22, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _num(n) -> str:
    return f"{n:,}"


def _value(v) -> str:
    """Two decimals, or three where two would cut the value (0.975)."""
    return f"{v:.2f}" if abs(v * 100 - round(v * 100)) < 1e-6 else f"{v:.3f}"


def _in_force(at_end, start):
    """The golden files hold the state at the END of each second; the state during it is the one before."""
    return [start] + list(at_end[:-1])


def _pct(v) -> str:
    return f"{v:.2f}%" if v < 99.995 else "100%"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    fm = golden(PATTERN, "fallback_matrix.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1438, "Graceful degradation: a product page that bends instead of breaking",
               "scalability/graceful-degradation/ (Java 21). GET /products/{sku} calls eight services under one budget, "
               f"{fm['budgetMs']:.0f} ms (demo server: 60 ms, shorter timeouts).")
    teal, green, purple = PAL["teal"][0], PAL["green"][0], PAL["purple"][0]
    cl = box(c, 30, 170, 260, 290, "Client", ["home region", "user id picks the", "route (sticky)"], "gray",
             title_size=20, line_size=16)
    rt = box(c, 460, 170, 760, 290, "Region router", ["region weights;", "evacuate a region", "(static stability)"],
             "teal", title_size=20, line_size=16)
    ck = box(c, 1060, 170, 1400, 290, "Checkout", ["re-reads the live price; asks", "the cart to take the order;",
                                                   "conditional stock decrement"], "purple", title_size=20, line_size=16)
    db = box(c, 1470, 170, 1780, 290, "Product database", ["4 shards per region;", "catalogue and inventory",
                                                           "read 1 unit each"], "green", title_size=20, line_size=16)

    # the page service
    zone(c, 70, 340, 960, 924, "", "teal")
    c.text(942, 350, "Page service, one per region (eu, us, ap)", 19, bold=True, color=teal, anchor="r")
    ad = box(c, 95, 386, 355, 516, "Admission", ["budget gone after the wait", "for a worker (or, simulated,", "for the CPU): fail fast"],
             "teal", title_size=20, line_size=16)
    bo = box(c, 385, 386, 655, 516, "Brownout controller", ["levels 0 to 3 from error", "rate and p95, per region;",
                                                             "fast up, slow down"], "teal", title_size=20,
             line_size=16)
    ks = box(c, 685, 386, 935, 516, "Kill switches", ["one widget off, one", "region or all; wins", "over the level"],
             "teal", title_size=20, line_size=16)
    fan = box(c, 95, 580, 935, 706, "Deadline and fan-out", [
        f"deadline = arrival + {fm['budgetMs']:.0f} ms minus a 5 ms reserve",
        "every call in parallel, each with its own timeout, capped by the deadline;",
        "breaker per dependency, per region and per database shard"], "teal", title_size=20, line_size=16)
    sc = box(c, 95, 770, 355, 900, "Stale cache", ["last good value per", "SKU with its age; LRU,",
                                                   "bounded per dependency"], "green", title_size=20, line_size=16)
    asm = box(c, 480, 770, 935, 900, "Assemble the page", [
        "live, else fallback, within the deadline", "no catalogue, or over budget: 503;",
        "else a 200, the gaps in X-Degraded"], "teal", title_size=20, line_size=16)

    # what the page calls, one box per dependency
    zone(c, 1060, 340, 1780, 1010, "", "gray")
    c.text(1096, 350, "Dependencies by class, timeout and fallback", 19, bold=True, color=PAL["gray"][0])
    dep = {}
    for i, d in enumerate(fm["dependencies"]):
        y = 382 + i * 68
        stroke, fill = PAL[CLASS_KIND[d["criticality"]]]
        c.rect(1096, y, 1736, y + 58, 12, fill, stroke, 2.5)
        c.text(1110, y + 8, d["dependency"], 17, bold=True)
        c.text(1110, y + 32, f"{d['criticality']}, {d['timeoutMs']:.0f} ms", 16, color=INK)
        parts = wrap(d["fallback"], 16, 432)
        if len(parts) > 2:
            c.problems.append(f"fallback of {d['dependency']} needs {len(parts)} lines")
        for k, p in enumerate(parts):
            c.text(1294, y + (20 if len(parts) == 1 else 8 + 23 * k), p, 16, color=QUIET)
        dep[d["dependency"]] = y + 29

    # what leaves the page service
    rh = box(c, 70, 1010, 560, 1140, "Response headers", ["X-Degradation-Level: 1, X-Read-Only,",
                                                          "X-Degraded: price=stale-42s,recommendations=static",
                                                          "X-Stale-Max-Age, Retry-After on 503"], "gray",
             title_size=20, line_size=16)
    mt = box(c, 590, 1010, 768, 1140, "GET /metrics", ["pages by status", "revenue-weighted", "availability, level"],
             "gray", title_size=20, line_size=16)
    lg = box(c, 798, 1010, 976, 1140, "JSON logs", ["requestId, region,", "brownoutLevel,", "degraded parts"],
             "gray", title_size=20, line_size=16)
    wp = box(c, 1096, 1070, 1736, 1160, "Write-path monitor", [
        "probes the cart each second: 2 fails = read-only, 3 passes = back"], "purple", title_size=20, line_size=17)

    c.arrow([(cl.x1, 230), (rt.x0, 230)])
    c.text_c(360, 212, "GET /products/{sku}", 17, color=QUIET)
    c.arrow([(150, cl.y0), (150, 138), (rt.cx, 138), (rt.cx, rt.y0)], "POST /checkout",
            color=purple, label_size=17, label_color=purple)
    c.arrow([(rt.x1, 230), (ck.x0, 230)], color=purple)
    c.text_c(910, 212, "same region, price shown", 17, color=purple)
    c.arrow([(rt.cx, rt.y1), (rt.cx, 316), (ad.cx, 316), (ad.cx, ad.y0)])
    c.arrow([(ad.cx, ad.y1), (ad.cx, fan.y0)])
    c.text(ad.cx + 12, 538, "in budget", 17, color=QUIET)
    c.arrow([(bo.cx, bo.y1), (bo.cx, fan.y0)], dash=True)
    c.text(bo.cx + 12, 538, "which calls", 17, color=QUIET)
    c.arrow([(ks.cx, ks.y1), (ks.cx, fan.y0)], dash=True)
    c.text(ks.cx + 12, 538, "which are off", 17, color=QUIET)
    c.arrow([(fan.x1, 643), (1060, 643)])
    c.text_c(1010, 625, "8 calls", 17, color=QUIET)
    c.arrow([(sc.cx, fan.y1), (sc.cx, sc.y0)], color=green)
    c.text(sc.cx + 12, 728, "store live answers", 17, color=green)
    c.arrow([(sc.x1, sc.cy), (asm.x0, sc.cy)], color=green)
    c.text_c(417, sc.cy - 18, "fallback", 17, color=green)
    c.arrow([(asm.cx, fan.y1), (asm.cx, asm.y0)])
    c.text(asm.cx + 12, 728, "live answers", 17, color=QUIET)
    c.arrow([(520, asm.y1), (520, rh.y0)])
    c.text(508, 958, "the answer", 17, color=QUIET, anchor="r")
    c.arrow([(mt.cx, asm.y1), (mt.cx, mt.y0)], dash=True)
    c.text(mt.cx + 12, 958, "counts", 17, color=QUIET)
    c.arrow([(lg.cx, asm.y1), (lg.cx, lg.y0)], dash=True)
    c.text(lg.cx + 12, 958, "one line", 17, color=QUIET)
    c.arrow([(rh.x0, rh.cy), (45, rh.cy), (45, cl.y1)])
    c.text(56, 303, "200 or 503", 17, color=QUIET)
    # checkout reaches three rows, the database two
    c.arrow([(1077, ck.y1), (1077, dep["price"]), (1096, dep["price"])], color=purple)
    c.arrow([(1077, dep["price"]), (1077, dep["inventory"]), (1096, dep["inventory"])], color=purple)
    c.arrow([(1077, dep["inventory"]), (1077, dep["cart"]), (1096, dep["cart"])], color=purple)
    c.arrow([(1736, dep["inventory"]), (1758, dep["inventory"]), (1758, db.y1)], color=green)
    c.line([(1736, dep["catalogue"]), (1758, dep["catalogue"])], green, 3)
    c.text(1746, 304, "2 services read it", 17, color=green, anchor="r")
    c.arrow([(1411, wp.y0), (1411, dep["cart"] + 29)], color=purple, dash=True)
    c.text(1423, 1030, "probe", 17, color=purple)
    c.arrow([(wp.x0, wp.cy), (1010, wp.cy), (1010, asm.cy), (asm.x1, asm.cy)], color=purple, dash=True)
    c.text(1022, 1030, "read-only", 17, color=purple)

    design = next(r for r in load["results"] if r["configuration"] == "full design")
    c.text(40, 1186, f"Under the chaos load test the design served {_pct(design['successPct'])} of "
                     f"{_num(design['pages'])} pages ({design['fullPct']:.1f}% full,", 17, bold=True, color=INK)
    c.text(40, 1212, f"{design['degradedPct']:.1f}% degraded) and kept {design['revenuePct']:.1f}% of the "
                     f"revenue-weighted value; p99 {design['p99Ms']:.0f} ms.", 17, bold=True, color=INK)
    c.text(40, 1240, "Without the degradation layer the same faults served "
                     f"{_pct(load['results'][0]['successPct'])}.", 17, color=PAL["red"][0], bold=True)
    c.text(40, 1272, "Revenue shares: price 40%, inventory 30%, recommendations 12%, reviews,", 17, color=INK)
    c.text(40, 1298, "personalisation, ads 5% each, shipping 3%.", 17, color=INK)
    c.text(1010, 1186, "Brownout levels: 0 full page; 1 drop ads and live recommendations;", 17, color=INK)
    c.text(1010, 1212, "2 also drop reviews and personalisation; 3 no calls at all, serve", 17, color=INK)
    c.text(1010, 1238, "cache and defaults. A level is chosen per region, never globally.", 17, color=INK)
    c.text(1010, 1272, "A brownout cuts the CPU per page from 4.8 units to 2.8 (L1),", 17, color=QUIET)
    c.text(1010, 1298, "1.6 (L2), 1.0 (L3).", 17, color=QUIET)
    legend(c, [("teal", "router, page service"), ("red", "critical"), ("amber", "purchase"), ("blue", "optional"),
               ("purple", "write path"), ("green", "cache, database"), ("gray", "client, signals out"),
               ("arrow", "request, call, answer"), ("arrow-green", "stored data"), ("arrow-purple", "checkout"),
               ("dash", "control or signal"), ("dash-purple", "probe, read-only flag")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _timeline(c, db):
    zone(c, 20, 140, 890, 660, "1. One page, one deadline (deadline_budget.json)", "blue")
    c.text(40, 180, f"reviews +100 ms (timeout 80), recommendations hung (timeout 100); budget "
                    f"{db['budgetMs']:.0f} ms", 15, color=QUIET)
    x0, x1 = 210, 860
    scale = (x1 - x0) / 200.0

    def px(ms):
        return x0 + ms * scale

    names = {"parallel, per-call timeouts (the design)": "design",
             "sequential calls": "sequential",
             "parallel, no per-call timeouts": "no call timeouts"}
    y = 214
    for key, label in names.items():
        v = db["variants"][key]
        c.text(40, y, label, 15, bold=True, color=INK)
        c.text(40, y + 20, f"{v['page']['latencyMs']:.0f} ms, value {v['page']['revenueFraction']:.2f}", 14,
               color=QUIET)
        for i, call in enumerate(v["calls"]):
            yy = y + i * 9
            kind = "green" if call["outcome"] == "ok" else "red"
            stroke, fill = PAL[kind]
            if call["endMs"] - call["startMs"] < 0.5:
                c.rect(px(call["startMs"]) - 2, yy, px(call["startMs"]) + 2, yy + 7, 2, PAL["gray"][0], None)
            else:
                c.rect(px(call["startMs"]), yy, px(call["endMs"]), yy + 7, 2, stroke, None)
        c.line([(px(195), y - 4), (px(195), y + 76)], PAL["red"][0], 2, dash=True)
        y += 100
    for ms in (0, 50, 100, 150, 200):
        c.text(px(ms), y - 16, f"{ms}", 13, color=QUIET, anchor="m")
    c.text(px(195) - 4, 196, "deadline", 13, color=PAL["red"][0], anchor="r")
    _lines(c, 40, y + 10, [
        ("Parallel with per-call timeouts: the page costs its slowest useful call, 102 ms.", INK, True),
        "Sequential: the slow calls eat the budget and three healthy widgets never get a turn.",
        "No per-call timeouts: reviews arrive at 123 ms, but the page waits for the hung call",
        "until the deadline. A page that queued 150 ms still answers in the 45 ms left.",
    ], size=15, step=21, width=830)
    c.text(40, 627, "rows inside a block: catalogue, price, inventory, reviews, recommendations, personalisation,"
                    " ads, shipping", 13, color=QUIET)


def _matrix(c, fm):
    zone(c, 910, 140, 1780, 660, "2. One dependency down: hot (cached) and cold product", "amber")
    c.text(930, 180, "down", 15, bold=True)
    c.text(1110, 180, "cached product (sku-1)", 15, bold=True)
    c.text(1450, 180, "never cached", 15, bold=True)
    y = 210
    for row in fm["oneDependencyDown"]:
        c.text(930, y + 5, row["down"], 15, color=INK)
        for x, side in ((1110, "hotSku"), (1450, "coldSku")):
            comp = row[side]["component"]
            page = row[side]["page"]
            label = comp["source"]
            if comp.get("ageS", 0) >= 3_600:
                label = f"stale, {comp['ageS'] // 3_600} h snapshot"
            ch = chip(c, x, y, label, SOURCE_KIND[comp["source"]], size=14, h=28, pad=7)
            c.text(ch.x1 + 10, y + 5, f"{page['httpStatus']}, value {_value(page['revenueFraction'])}"
                                      f"{'' if page['buyable'] else ', no buy box'}", 14, color=QUIET)
        y += 38
    other = {o["case"]: o for o in fm["otherCases"]}
    snap = next(o for k, o in other.items() if k.startswith("catalogue down"))
    ro = next(o for k, o in other.items() if k.startswith("cart"))
    _lines(c, 930, y + 8, [
        ("Of the dependencies only the catalogue can fail the page, and only if neither the cache nor the 6 h "
         f"static snapshot has it: {snap['page']['httpStatus']}.", INK, True),
        f"Cart down: read-only mode, page still 200 (value {ro['page']['revenueFraction']:.2f}).",
        "Approximate stock says \"in stock\" only at or above a safe threshold; checkout re-checks.",
    ], size=15, step=21, width=840)


def _levels(c, bh):
    zone(c, 20, 680, 890, 1180, "3. Brownout under a flash sale (brownout_hysteresis.json)", "purple")
    c.text(40, 720, "us traffic doubles from 15 s to 40 s; at level 0 that is 125% of the page tier", 15,
           color=QUIET)
    y = 760
    x0 = 200
    w = 9
    for name, short in (("no brownout", "none"), ("naive controller", "naive"),
                        ("hysteresis (the design)", "hysteresis")):
        r = bh["configurations"][name]
        c.text(40, y + 4, short, 15, bold=True, color=INK)
        c.text(40, y + 26, f"{r['levelChanges']} changes", 14, color=QUIET)
        for s, lvl in enumerate(_in_force(r["levelBySecond"], 0)):
            stroke, _ = PAL[LEVEL_KIND[lvl]]
            h = 8 + 12 * lvl
            c.rect(x0 + s * w, y + 44 - h, x0 + s * w + w - 1, y + 44, 1, stroke, None)
        for s, f in enumerate(r["failedPctBySecond"]):
            if f > 0:
                c.rect(x0 + s * w, y + 48, x0 + s * w + w - 1, y + 48 + min(20, f), 1, PAL["red"][0], None)
        c.text(x0 + 60 * w + 10, y + 4, f"failed {_num(r['failed'])}", 14, color=INK)
        c.text(x0 + 60 * w + 10, y + 26, f"revenue {r['revenuePct']:.1f}%", 14, color=INK)
        y += 92
    c.text(x0, y - 18, "0 s", 13, color=QUIET)
    c.text(x0 + 60 * w, y - 18, "60 s", 13, color=QUIET, anchor="r")
    _lines(c, 40, y + 6, [
        ("Bar height is the level that second; red underneath is the share of pages failed that second.", INK, True),
        "Naive (one threshold, one window) drops, overloads and climbs again, a full cycle every four seconds.",
        "Hysteresis: up after one bad window, down after five good ones, a dwell that doubles after",
        "a flap, and only if the lower level's predicted load fits under 80% of capacity.",
    ], size=15, step=21, width=840)


def _expensive(c, ef):
    zone(c, 910, 680, 1780, 1180, "4. The fallback that took the database down (expensive_fallback.json)", "red")
    c.text(930, 720, "eu, recommendations hang from 10 s to 20 s; pages served per second", 15, color=QUIET)
    y = 760
    x0 = 1150
    w = 14
    labels = {"static top sellers (the fix)": "static list",
              "database query within the budget": "DB, budgeted",
              "database query, no budget (the bug)": "DB, no budget"}
    for name, short in labels.items():
        r = ef["configurations"][name]
        kind = "green" if r["successPct"] > 99.9 and r["revenuePct"] > 90 else "amber" if r["successPct"] > 99 \
            else "red"
        c.text(930, y + 4, short, 15, bold=True, color=PAL[kind][0])
        c.text(930, y + 26, f"DB peak {r['maxDbUtilisation']:.2f}x, revenue {r['revenuePct']:.0f}%", 14,
               color=QUIET)
        for s, v in enumerate(r["successPctBySecond"]):
            h = 40 * v / 100
            stroke, fill = PAL[kind]
            c.rect(x0 + s * w, y + 44 - max(1, h), x0 + s * w + w - 2, y + 44, 1, stroke, None)
        y += 80
    c.text(x0, y - 30, "0 s", 13, color=QUIET)
    c.text(x0 + 40 * w, y - 30, "40 s", 13, color=QUIET, anchor="r")
    bug = ef["configurations"]["database query, no budget (the bug)"]
    bud = ef["configurations"]["database query within the budget"]
    _lines(c, 930, y + 2, [
        ("The fallback ran an 8-unit query on the shared database for every page.", INK, True),
        f"Without a budget it queued behind itself: {bug['successDuringOutagePct']:.1f}% served in the outage, "
        f"{bug['successAfterOutagePct']:.1f}% after it, never recovered.",
        f"With a budget pages survive, but the slow page keeps the brownout at level 3: revenue "
        f"{bud['revenuePct']:.0f}%. A level that drops recommendations still ran their fallback.",
        "Fix: a precomputed list, no I/O, so the fallback costs nothing when it is needed.",
    ], size=15, step=21, width=820)


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def algorithms() -> Canvas:
    c = Canvas(1270, "How it degrades: deadlines, fallbacks, brownout levels and a bad fallback",
               "Numbers from the worked examples in scalability/graceful-degradation/tests/regression/golden/ "
               "(make golden).")
    _timeline(c, golden(PATTERN, "deadline_budget.json"))
    _matrix(c, golden(PATTERN, "fallback_matrix.json"))
    _levels(c, golden(PATTERN, "brownout_hysteresis.json"))
    _expensive(c, golden(PATTERN, "expensive_fallback.json"))
    _key(c, [("green", "live, served, level 0"), ("amber", "stale, approximate, level 1"),
             ("teal", "static default"), ("red", "timeout, failed, level 2"), ("purple", "level 3"),
             ("gray", "hidden, skipped"), ("dash-red", "deadline")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_table(c, load):
    zone(c, 20, 140, 1780, 482, "1. Chaos load test on a virtual clock (load_test.json)", "blue")
    c.text(40, 180, "eu 400, us 600, ap 200 page views/s for 60 s, us doubles 30 to 45 s; faults: eu "
                    "recommendations hang, reviews +120 ms, us price 40% errors,", 15, color=QUIET)
    c.text(40, 202, "ap shard 2 slow, eu cart down. 20,000 SKUs, Zipf 1.0. Same seed, same numbers on every "
                    "machine.", 15, color=QUIET)
    cols = [("configuration", 40), ("pages", 360), ("served", 470), ("full", 590), ("degraded", 690),
            ("revenue", 810), ("p50 ms", 930), ("p95 ms", 1040), ("p99 ms", 1150), ("levels", 1260),
            ("opens", 1350), ("eu / us / ap revenue", 1450)]
    y = 238
    for name, x in cols:
        c.text(x, y, name, 15, bold=True, color=INK)
    y += 32
    for r in load["results"]:
        good = r["configuration"] == "full design"
        bad = r["successPct"] < 90
        col = PAL["green"][0] if good else PAL["red"][0] if bad else INK
        reg = r["regions"]
        vals = [r["configuration"], _num(r["pages"]), _pct(r["successPct"]), f"{r['fullPct']:.1f}%",
                f"{r['degradedPct']:.1f}%", f"{r['revenuePct']:.1f}%", f"{r['p50Ms']:.0f}", f"{r['p95Ms']:.0f}",
                f"{r['p99Ms']:.0f}", str(r["levelChanges"]), str(r["breakerOpens"]),
                " / ".join(f"{reg[k]['revenuePct']:.1f}" for k in ("eu", "us", "ap"))]
        for (name, x), v in zip(cols, vals):
            c.text(x, y, v, 15, color=col, bold=good)
        y += 30
    _lines(c, 40, y + 8, [
        ("Revenue-weighted availability counts a page by what it can still sell: a missing price loses 70% (no buy box), "
         "hidden ads 5%, a 503 everything.", INK, True),
        "Timeouts and fallbacks turn most failures into degraded pages; breakers and the brownout add the "
        "capacity to survive the flash sale; a database fallback undoes all of it; a global scope browns out "
        "healthy regions.",
    ], size=15, step=21, width=1720)


def _per_second(c, load):
    zone(c, 20, 502, 900, 882, "2. The full design, second by second", "green")
    tl = load["fullDesignTimeline"]
    x0 = 120
    w = 12
    y = 552
    for reg in ("eu", "us", "ap"):
        t = tl[reg]
        level = _in_force(t["levelBySecond"], 0)
        read_only = _in_force(t["readOnlyBySecond"], False)
        c.text(40, y + 14, reg, 16, bold=True, color=INK)
        for s, v in enumerate(t["revenuePctBySecond"]):
            lvl = level[s]
            ro = read_only[s]
            kind = "purple" if ro else LEVEL_KIND[lvl]
            h = 60 * v / 100
            stroke, fill = PAL[kind]
            c.rect(x0 + s * w, y + 64 - max(1, h), x0 + s * w + w - 2, y + 64, 1, stroke, None)
        y += 84
    c.text(x0, y - 16, "0 s", 13, color=QUIET)
    c.text(x0 + 60 * w, y - 16, "60 s", 13, color=QUIET, anchor="r")
    ro = [s for s, v in enumerate(_in_force(tl["eu"]["readOnlyBySecond"], False)) if v]
    l1 = [s for s, v in enumerate(_in_force(tl["us"]["levelBySecond"], 0)) if v > 0]
    _lines(c, 40, y + 4, [
        ("Bar: revenue-weighted value served that second. Amber: brownout level 1; purple: read-only.",
         INK, True),
        f"eu loses recommendations (10 to 25 s) then its cart: read-only from {ro[0]} s to {ro[-1] + 1} s. us "
        f"goes to level 1 from {l1[0]} s to {l1[-1] + 1} s for the flash sale. ap loses only the slow reviews (15 to 30 s) and shard 2 (40 to 50 s).",
    ], size=15, step=21, width=840)


def _partitioning(c, part):
    zone(c, 920, 502, 1780, 882, "3. Degrade a shard or a region, not the world (partitioning.json)", "teal")
    bs = part["breakerScope"]["results"]
    y = 542
    c.text(940, y, "ap shard 2 slow for 15 s: breaker key", 15, bold=True, color=INK)
    c.text(1300, y, "opens", 15, bold=True, color=INK)
    c.text(1380, y, "calls to shard 2", 15, bold=True, color=INK)
    c.text(1560, y, "p50 on shard 2", 15, bold=True, color=INK)
    y += 28
    for g in ("global", "region", "shard"):
        r = bs[g]
        col = PAL["green"][0] if g == "shard" else INK
        c.text(940, y, r["breakerKey"], 15, color=col, bold=(g == "shard"))
        c.text(1300, y, str(r["breakerOpens"]), 15, color=col)
        c.text(1380, y, _num(r["callsToSlowShard"]), 15, color=col)
        c.text(1560, y, f"{r['shard2PagesP50Ms']:.1f} ms", 15, color=col)
        y += 26
    g = bs["global"]
    c.text(940, y + 2, f"One shard in four failing is {g['apCatalogueCallsFailedPct']:.0f}% of calls: a global "
                       "breaker never trips.", 14, color=QUIET)
    y += 36
    bsc = part["brownoutScope"]["results"]
    c.text(940, y, "us flash sale: brownout scope", 15, bold=True, color=INK)
    c.text(1300, y, "eu / us / ap level", 15, bold=True, color=INK)
    c.text(1560, y, "total revenue", 15, bold=True, color=INK)
    y += 28
    for name in ("per region", "global"):
        r = bsc[name]
        col = PAL["green"][0] if name == "per region" else PAL["red"][0]
        c.text(940, y, name, 15, color=col, bold=True)
        c.text(1300, y, " / ".join(str(r[k]["maxLevel"]) for k in ("eu", "us", "ap")), 15, color=col)
        c.text(1560, y, f"{r['totalRevenuePct']:.1f}%", 15, color=col)
        y += 26
    ev = part["evacuation"]["results"]
    y += 10
    c.text(940, y, "ap evacuated to eu and us: CPU load after, max level", 15, bold=True, color=INK)
    y += 26
    for name, r in ev.items():
        col = PAL["green"][0] if r["eu"]["maxLevel"] == 0 else PAL["amber"][0]
        c.text(940, y, f"{name}: eu {r['eu']['cpuLoadAfterEvacuation']:.2f}x, level {r['eu']['maxLevel']}; "
                       f"us {r['us']['cpuLoadAfterEvacuation']:.2f}x, level {r['us']['maxLevel']}; revenue "
                       f"{r['totalRevenuePct']:.1f}%", 14, color=col)
        y += 22
    hk = part["hotKeys"]
    c.text(940, y + 6, f"Hot keys: a {_num(hk['cacheEntriesPerRegion'])}-entry LRU holds {hk['skusCachedPct']:.0f}% of "
                       f"SKUs and answers {hk['lruHitPct']:.1f}% of requests (at best {hk['requestsCoveredPct']:.1f}%).",
           14, color=QUIET)


def _consistency(c, con):
    zone(c, 20, 902, 1780, 1212, "4. Consistency: what a stale page may promise (consistency.json)", "red")
    y = 942
    c.text(40, y, "Stale price shown, price changed underneath", 15, bold=True, color=INK)
    y += 28
    for row in con["stalePriceAtCheckout"]:
        bug = row["withoutRevalidation (the bug)"]
        fix = row["withRevalidation"]
        c.text(40, y, row["case"].replace(" during a price-service outage", ""), 14, color=INK)
        c.text(330, y, f"no re-check: charged {bug['chargedMinor']}, error {bug['errorMinor']:+d}", 14,
               color=PAL["red"][0])
        c.text(640, y, f"re-check: charged {fix['chargedMinor']}", 14, color=PAL["green"][0])
        y += 24
    _lines(c, 40, y + 6, [
        "With the re-check, checkout refuses while the price is unknown (503), then answers 409",
        "PRICE_CHANGED and charges only what the customer confirmed.",
        f"Staleness bound: a price older than {con['staleBoundPriceS'] // 60} minutes is not shown. Rewriting "
        "the cache time on every fallback kept a 25-minute-old price on sale.",
    ], size=14, step=20, width=800)
    x = 900
    y = 942
    c.text(x, y, "Oversell risk: one SKU, 40 units, sold out in about 40 s", 15, bold=True, color=INK)
    y += 28
    cols = [("refresh", x), ("threshold", x + 90), ("\"in stock\" while sold out", x + 200),
            ("oversold, no re-check", x + 430), ("refused with re-check", x + 630)]
    for name, cx in cols:
        c.text(cx, y, name, 14, bold=True, color=INK)
    y += 24
    for r in con["oversellRisk"]:
        col = PAL["red"][0] if r["oversoldWithoutRecheck"] > 0 else INK
        vals = [f"{r['cacheRefreshS']} s", str(r["safeThreshold"]), str(r["inStockShownWhenSoldOut"]),
                str(r["oversoldWithoutRecheck"]), str(r["refusedAtCheckoutWithRecheck"])]
        for (name, cx), v in zip(cols, vals):
            c.text(cx + 10, y, v, 13, color=col)
        y += 18
    c.text(x, y + 4, "With the re-check nothing is ever oversold: the gap becomes a refusal at checkout.", 14,
           bold=True, color=PAL["green"][0])


def scaling() -> Canvas:
    c = Canvas(1292, "Graceful degradation at scale: chaos, partitions and consistency",
               "Numbers from the deterministic simulation in scalability/graceful-degradation/tests/regression/"
               "golden/ (make golden).")
    load = golden(PATTERN, "load_test.json")
    _load_table(c, load)
    _per_second(c, load)
    _partitioning(c, golden(PATTERN, "partitioning.json"))
    _consistency(c, golden(PATTERN, "consistency.json"))
    legend(c, [("green", "the design, level 0"), ("amber", "level 1"), ("red", "bug, global, level 2"),
               ("purple", "read-only, level 3"), ("teal", "partitioning"), ("blue", "load test")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
