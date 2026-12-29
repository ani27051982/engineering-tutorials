"""Diagrams of system-design/full-systems/food-delivery (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
full-systems/food-delivery/tests/regression/golden/*.json, so the images show
what the lesson code produced (the saga timeline, the dispatch cost matrix,
the races, the learned preparation time, the dinner-rush simulation, the
per-API latency, priority shedding and the rider-location partitions).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "full-systems/food-delivery"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _vbar(c: Canvas, x, base, w, h, kind):
    stroke, fill = PAL[kind]
    if h < 1:
        c.line([(x, base), (x + w, base)], stroke, 2)
        return
    c.rect(x, base - h, x + w, base, 2, fill, stroke, 1.5)


def _axis(c: Canvas, x0, x1, base, top, vmax, ticks, unit=""):
    c.line([(x0, base), (x1, base)], QUIET, 1.5)
    for v in ticks:
        y = base - (base - top) * v / vmax
        c.line([(x0, y), (x1, y)], (226, 232, 240), 1)
        c.text(x0 - 8, y - line_height(13) / 2, f"{v:,}{unit}", 13, color=QUIET, anchor="r")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    purple = PAL["purple"][0]
    c = Canvas(1298, "Food delivery: the platform end to end",
               "full-systems/food-delivery/ (Go). Three apps, a stateless API tier, services partitioned by city, "
               "and an outbox between the order and what follows it.")
    zone(c, 20, 140, 256, 980, "Apps", "gray")
    cu = box(c, 34, 200, 242, 380, "Customer app", ["search, menu", "quote, order", "pay, track", "(long-poll)"], "gray",
             title_size=20, line_size=17)
    tb = box(c, 34, 440, 242, 570, "Restaurant tablet", ["accept or reject", "mark ready"], "gray", title_size=18, line_size=17)
    rd = box(c, 34, 700, 242, 830, "Rider app", ["ping every 5 s", "pick up, deliver"], "gray", title_size=20, line_size=17)

    zone(c, 316, 140, 566, 980, "API tier (service.go)", "blue")
    mt = box(c, 330, 185, 552, 305, "GET /metrics", ["orders/min, assign", "latency, utilisation,", "ETA error"],
             "blue", title_size=20, line_size=16)
    api = box(c, 330, 350, 552, 640, "API nodes", ["stateless, N of them", "request id, JSON logs", "",
                                                   "priority shedding:", "orders > search >", "recommendations", "",
                                                   "tracking: 1 poll/s", "per customer"], "blue", line_size=16)
    rt = box(c, 330, 690, 552, 900, "City router", ["id prefix -> city", "routing table:", "city -> region",
                                                    "(not hash mod N)"], "purple", line_size=16)

    zone(c, 650, 140, 1370, 980, "City partition, one per city (engine.go and friends)", "teal")
    mc = box(c, 664, 185, 1356, 275, "Menu cache", ["L2: TTL + stale, L1: hot keys"], "teal", line_size=17)
    se = box(c, 664, 330, 850, 435, "Search", ["geohash cells", "radius, open hours"], "teal", line_size=16)
    et = box(c, 910, 330, 1050, 435, "ETA model", ["learned prep", "+ bias"], "teal", title_size=19, line_size=16)
    pr = box(c, 1100, 330, 1356, 435, "Pricing", ["tax, distance fee", "surge, coupons"], "teal", line_size=16)
    od = box(c, 664, 485, 1140, 775, "Order service", ["state machine + saga", "Idempotency-Key per customer",
                                                       "compensations: refund,", "release stock and coupon"],
             "blue", title_size=24, line_size=18)
    iv = box(c, 1196, 530, 1356, 635, "Inventory", ["atomic reserve,", "all or nothing"], "amber", line_size=16)
    cp = box(c, 1196, 650, 1356, 735, "Coupons", ["atomic limit", "and per user"], "amber", title_size=20, line_size=16)
    ri = box(c, 664, 830, 850, 960, "Rider index", ["by 5 km block,", "hot cells movable,", "late pings dropped"], "teal", line_size=16)
    dp = box(c, 910, 830, 1140, 960, "Dispatch", ["every 30 s: min-cost", "match (Hungarian),", "stack 2 orders"],
             "blue", line_size=16)
    ob = box(c, 1196, 830, 1356, 960, "Outbox", ["same write", "as the order"], "green", line_size=16)

    zone(c, 1450, 140, 1780, 980, "Around the partition", "gray")
    ci = box(c, 1464, 185, 1766, 275, "Invalidate", ["menu cache on sold out"], "green", title_size=20, line_size=16)
    gw = box(c, 1464, 420, 1700, 600, "Payment gateway", ["key = order:charge", "client timeout 2 s",
                                                          "breaker: 5 fails, 30 s"], "amber", title_size=20, line_size=16)
    nt = box(c, 1464, 670, 1700, 760, "Push", ["inbox dedupe"], "green", title_size=20, line_size=16)
    rl = box(c, 1464, 830, 1766, 960, "Outbox relay", ["at least once"], "green", line_size=16)

    c.arrow([(cu.x1, 290), (288, 290), (288, 390), (api.x0, 390)])
    c.arrow([(tb.x1, 505), (api.x0, 505)])
    c.arrow([(rd.x1, rd.cy), (288, rd.cy), (288, 600), (api.x0, 600)])
    c.arrow([(api.cx, api.y0), (api.cx, mt.y1)])
    c.arrow([(api.cx, api.y1), (api.cx, rt.y0)])
    c.arrow([(api.x1, 370), (608, 370), (608, 230), (mc.x0, 230)])
    c.arrow([(rt.x1, 710), (608, 710), (608, 400), (se.x0, 400)])
    c.arrow([(rt.x1, 740), (od.x0, 740)])
    c.arrow([(rt.x1, 870), (ri.x0, 870)])
    c.arrow([(se.x1, 383), (et.x0, 383)])
    c.arrow([(et.cx, od.y0), (et.cx, et.y1)])
    c.arrow([(1120, od.y0), (1120, pr.y1)])
    c.arrow([(od.x1, 508), (gw.x0, 508)])
    c.text(1156, 447, "charge, refund", 16, color=QUIET)
    c.text(1156, 469, "(same key on retry)", 16, color=QUIET)
    c.arrow([(od.x1, iv.cy), (iv.x0, iv.cy)])
    c.arrow([(od.x1, cp.cy), (cp.x0, cp.cy)])
    c.arrow([(od.x1, 756), (ob.cx, 756), (ob.cx, ob.y0)])
    c.arrow([(dp.cx, dp.y0), (dp.cx, od.y1)], both=True)
    c.arrow([(dp.x0, dp.cy), (ri.x1, dp.cy)])
    c.arrow([(ob.x1, ob.cy), (rl.x0, ob.cy)], dash=True)
    c.arrow([(nt.cx, rl.y0), (nt.cx, nt.y1)], dash=True)
    c.arrow([(1734, rl.y0), (1734, ci.y1)], dash=True)
    c.arrow([(ci.x0, 230), (mc.x1, 230)])
    c.arrow([(rt.cx, rt.y1), (rt.cx, 1010)], color=purple, dash=True)

    zone(c, 20, 1010, 1780, 1178, "Partitions: a city lives in one region, with a standby in another", "purple")
    parts = _g("failure_drills")["region_outage"]["partitions_after"]
    x = 50
    for p in parts:
        x = chip(c, x, 1058, f"{p['city']}: home {p['home_region']}, standby {p['standby_region']}", "purple",
                 size=16).x1 + 20
    chip(c, x, 1058, "Pune launched as a new partition", "purple", size=16)
    _para(c, 50, 1112, "Design: orders, payments and stock replicate synchronously to the standby (RPO 0), search and menus read "
                       "local replicas. The code models the switch in one process: rider positions are lost and come "
                       "back with the next ping (5 s), and the timers of riders and tablets start again.",
          1700, 16, step=23)
    legend(c, [("gray", "apps, outside"), ("blue", "request and saga path"), ("teal", "read paths, location"),
               ("amber", "money and stock"), ("green", "events and consumers"), ("purple", "routing, regions"),
               ("arrow", "call"), ("dash", "event"), ("dash-purple", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
STATES = ["placed", "accepted", "preparing", "ready", "picked_up", "delivered"]


def _saga_panel(c: Canvas) -> None:
    zone(c, 20, 140, 1780, 500, "1. The order state machine and the saga around it (order.go, engine.go)", "blue")
    x, boxes = 60, []
    for s in STATES:
        b = chip(c, x, 200, s, "green" if s == "delivered" else "blue", size=19, h=40, pad=16, bold=True)
        boxes.append(b)
        x = b.x1 + 70
    for a, b in zip(boxes, boxes[1:]):
        c.arrow([(a.x1, 220), (b.x0, 220)])
    cx = chip(c, 560, 330, "cancelled", "red", size=19, h=40, pad=16, bold=True)
    rf = chip(c, 900, 330, "refunded", "amber", size=19, h=40, pad=16, bold=True)
    for b in boxes[:-1]:
        c.arrow([(b.cx, b.y1), (b.cx, 300), (cx.cx, 300), (cx.cx, cx.y0)], dash=True, sw=2)
    c.arrow([(cx.x1, 350), (rf.x0, 350)])
    steps = [
        ("pay", "charge with key order:charge; timeouts retry after 1, 2, 4, 8, 16 s with the same key; at most 6 tries and 10 min"),
        ("restaurant", "accept within 3 min of payment, else auto-reject; a reject before acceptance refunds"),
        ("rider", "assigned just in time (12 min before ready); silent 90 s before pickup: reassign"),
        ("compensate", "release coupon and uncooked stock at once; refund by key, which also closes the key for a late charge"),
    ]
    y = 400
    for name, text in steps:
        c.text(60, y, name, 16, bold=True)
        c.text(200, y, text, 16, color=QUIET)
        y += 24
    _para(c, 1150, 318, "Cancelled is terminal when no money moved (declined, cancelled before paying). Every "
                        "other cancel is followed by a refund, so an order always ends delivered, refunded or "
                        "cancelled with nothing charged.", 610, 16, step=22)


def _timeline_panel(c: Canvas) -> None:
    d = _g("order_saga")
    zone(c, 20, 520, 1060, 1060, "2. Five orders through the saga (order_saga.json)", "blue")
    names = {k: v.split(" ")[0] for k, v in d["orders"].items()}
    y = 556
    for k, v in d["orders"].items():
        f = d["final"][k]
        kind = {"delivered": "green", "refunded": "amber"}.get(f["state"], "red")
        chip(c, 40, y, f"{names[k]}  {f['state']}", kind, size=14, h=26, pad=8)
        c.text(220, y + 4, v[2:], 14, color=QUIET)
        y += 32
    y += 8
    for line in d["timeline"]:
        line = line.replace("blr-o000001", "A").replace("blr-o000002", "B").replace("blr-o000003", "C") \
            .replace("blr-o000004", "D").replace(" (tablet says 12 min, the platform plans with its own estimate "
                                                 "for this kitchen)", " (planned with the kitchen's declared time)")
        for i, part in enumerate(wrap(line, 14, 990)):
            c.text(40 if i == 0 else 110, y, part, 14, mono=False)
            y += 20
    g = d["gateway"]
    _para(c, 40, y + 8, f"Gateway: {g['charges']} charges, {g['captured_paise'] / 100:,.2f} captured, "
                        f"{g['refunded_paise'] / 100:,.2f} refunded, {g['orders_charged_twice']} orders charged twice. "
                        f"Captured minus refunded equals the delivered orders: "
                        f"{str(d['captured_minus_refunded_equals_delivered']).lower()}.", 990, 15, step=21)


def _dispatch_panel(c: Canvas) -> None:
    d = _g("dispatch_batching")
    zone(c, 1080, 520, 1780, 1060, "3. Matching riders (dispatch_batching.json)", "teal")
    _para(c, 1100, 556, "Cost in minutes = travel + idle (rider waits) + 2 x food waiting. Red outline: greedy "
                        "(each job takes its nearest rider in turn). Green fill: minimum total cost.", 660, 15, step=21)
    greedy = {a.split(" -> ")[0]: a.split(" -> ")[1].split(" ")[0] for a in d["greedy"]["assignments"]}
    best = {a.split(" -> ")[0]: a.split(" -> ")[1].split(" ")[0] for a in d["batched"]["assignments"]}
    jobs = ["J1", "J2", "J3"]
    x0, y0, cw, ch = 1200, 660, 170, 64
    for j, job in enumerate(jobs):
        c.text_c(x0 + j * cw + cw / 2, y0 - 18, job, 16, bold=True)
    for i, row in enumerate(d["cost_matrix"]):
        rid = row["rider"]
        c.text(1110, y0 + i * ch + ch / 2 - 10, rid, 16, bold=True)
        for j, job in enumerate(jobs):
            cell = row[job]
            bx, by = x0 + j * cw, y0 + i * ch
            fill = PAL["green"][1] if best[job] == rid else WHITE
            stroke = PAL["red"][0] if greedy[job] == rid else (203, 208, 216)
            c.rect(bx + 4, by + 4, bx + cw - 4, by + ch - 4, 8, fill, stroke, 3 if greedy[job] == rid else 1.5)
            c.text_c(bx + cw / 2, by + 24, f"{cell['cost']:.2f}", 16, bold=True)
            c.text_c(bx + cw / 2, by + 46, f"t {cell['travel']:.1f}  i {cell['rider_idle']:.1f}  "
                                           f"f {cell['food_waits']:.1f}", 12, color=QUIET)
    y = y0 + 3 * ch + 20
    c.text(1100, y, f"greedy total {d['greedy']['total_cost']:.2f}", 16, bold=True, color=PAL["red"][0])
    c.text(1400, y, f"batched total {d['batched']['total_cost']:.2f}", 16, bold=True, color=PAL["green"][0])
    stacks = ", ".join(f"{s['job']} ready {s['ready_at']}" for s in d["stacking"])
    _para(c, 1100, y + 34, f"Stacking another pool: {stacks}. Two orders share a rider only if the pickups are within "
                           f"0.5 km, the drops within 2 km, they are ready within 5 min of each other and "
                           f"neither drop is delayed by more than 8 min.",
          660, 15, step=21)


def _races_panel(c: Canvas) -> None:
    d = _g("consistency_races")
    zone(c, 20, 1080, 1060, 1430, "4. Races: check-then-act against one atomic step (consistency_races.json)", "red")
    rows = [
        ("coupon, limit 3, 5 checkouts", d["coupon_check_then_act"]["redemptions"], d["coupon_atomic"]["used"], 3),
        ("last portion, 2 buyers", d["last_portion_check_then_act"]["sold"], 1, 1),
        ("payment retry after a timeout", d["payment_new_key_per_try"]["charges"], d["payment_order_key"]["charges"], 1),
    ]
    y = 1124
    for name, bug, fix, limit in rows:
        c.text(40, y + 14, name, 15, bold=True)
        _bar(c, 340, y, 60 * bug, 20, "red", f"check then write: {bug}")
        _bar(c, 340, y + 26, 60 * fix, 20, "green", f"atomic / same key: {fix} (allowed {limit})")
        y += 70
    m = d["coupon_atomic_500_goroutines"]
    _para(c, 40, y + 4, f"500 goroutines redeem a coupon limited to {m['limit']}: {m['succeeded']} succeed, "
                        f"counter {m['used']}, active redemption records {m['active_redemptions']}. A cart that asks "
                        f"for 2 portions when 1 is left takes nothing ({d['all_or_nothing_cart']['result']}).",
          1000, 15, step=21)


def _eta_panel(c: Canvas) -> None:
    d = _g("eta_and_tracking")
    zone(c, 1080, 1080, 1780, 1430, f"5. Learning {d['restaurant']}'s kitchen (eta_and_tracking.json)", "teal")
    pts = d["prep_learning"]
    x0, x1, base, top = 1150, 1520, 1360, 1150
    _axis(c, x0, x1, base, top, 30, [0, 10, 20, 30], " m")
    step = (x1 - x0) / len(pts)
    for i, p in enumerate(pts):
        x = x0 + i * step + 6
        _vbar(c, x, base, step / 2 - 6, (base - top) * p["actual"] / 30, "amber")
        _vbar(c, x + step / 2 - 4, base, step / 2 - 6, (base - top) * p["estimate_before"] / 30, "teal")
        c.text(x, base + 6, f"#{p['order']}", 12, color=QUIET)
    pr, cd, cl = d["promise"], d["calibration_declared"], d["calibration_learned"]
    _para(c, 1540, 1140, f"Amber: real prep. Teal: estimate before the order. Declared {pr['declared_prep_min']:g} min, "
                         f"learned {pr['parts_learned']['prep']:.1f}.", 225, 14, step=20)
    _para(c, 1540, 1250, f"Promise {pr['promise_declared_min']:.1f} -> {pr['promise_learned_min']:.1f} min; within "
                         f"5 min: {cd['within_5_minutes_pct']:.0f}% -> {cl['within_5_minutes_pct']:.0f}%.", 225, 14,
          step=20)


def algorithms() -> Canvas:
    c = Canvas(1530, "Food delivery: how an order moves, and how riders are matched",
               "Worked examples of the lesson code on a virtual clock; every number is read from "
               "full-systems/food-delivery/tests/regression/golden/.")
    _saga_panel(c)
    _timeline_panel(c)
    _dispatch_panel(c)
    _races_panel(c)
    _eta_panel(c)
    legend(c, [("blue", "order path"), ("green", "delivered / correct"), ("red", "cancelled / bug"),
               ("amber", "refund / real value"), ("teal", "dispatch / estimate"), ("arrow", "transition"),
               ("dash", "compensation")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
RUSH_KIND = ["red", "blue", "green", "amber"]


def _rush_panel(c: Canvas) -> None:
    d = _g("dinner_rush_simulation")
    rs = d["results"]
    zone(c, 20, 140, 1780, 620, "1. A dinner rush in one city, four dispatch setups (dinner_rush_simulation.json)", "blue")
    _para(c, 40, 176, d["workload"] + ".", 1720, 15, step=21)
    # left: timeline of the batched + stacking run
    t = rs[2]["timeline"]
    x0, x1, base, top = 100, 820, 560, 280
    _axis(c, x0, x1, base, top, 400, [0, 100, 200, 300, 400])
    step = (x1 - x0) / len(t)
    pts = []
    for i, m in enumerate(t):
        x = x0 + i * step + 2
        _vbar(c, x, base, step - 6, (base - top) * m["placed"] / 400, "blue")
        pts.append((x + step / 2, base - (base - top) * m["riders_busy_pct"] / 100))
        if i % 4 == 0:
            c.text(x, base + 6, f"{19 + m['minute'] // 60}:{m['minute'] % 60:02d}", 13, color=QUIET)
    c.line(pts, PAL["amber"][0], 3)
    c.text(110, 262, f"{rs[2]['name']}: orders placed per 5 min (bars), riders busy % (line, top = 100%)", 14,
           color=QUIET)
    # right: per-config comparison
    cols = [("assignment p99 s, from worth assigning*", "assignment_latency_p99_s", 700), ("rider waits at restaurant, min",
                                                                     "rider_wait_at_restaurant_avg_min", 12),
            ("ETA within 5 min, %", None, 100),
            ("riders busy, mean of 19:20 to 20:00, %", "rider_utilisation_peak_pct", 100)]
    for i, r in enumerate(rs):
        chip(c, 880 + (i % 2) * 450, 262 + (i // 2) * 36, r["name"], RUSH_KIND[i], size=14, h=26, pad=8)
    y = 372
    for j, (label, key, vmax) in enumerate(cols):
        cx = 880 + (j % 2) * 450
        cy = y + (j // 2) * 102
        c.text(cx, cy - 22, label, 14, bold=True)
        for i, r in enumerate(rs):
            v = r["eta"]["within_5_minutes_pct"] if key is None else r[key]
            _bar(c, cx, cy + i * 18, 260 * v / vmax, 14, RUSH_KIND[i], f"{v:g}", 12)
    g, b = rs[0], rs[1]
    c.text(40, 590, f"Every run: {b['orders_placed']:,} orders, 0 stuck, 0 charged twice, 0 coupons over limit, "
                    f"0 portions oversold, money balanced. Greedy with declared prep times: riders wait "
                    f"{g['rider_wait_at_restaurant_avg_min']:.1f} min at restaurants; batched with learned times: "
                    f"{b['rider_wait_at_restaurant_avg_min']:.1f} min.", 14, color=QUIET)
    c.text(880, 566, f"* greedy: from acceptance; batched: from 12 min before the food is ready. From acceptance the p99 is "
                     f"{g['acceptance_to_assignment_p99_s']:,} s and {b['acceptance_to_assignment_p99_s']:,} s.", 12, color=QUIET)


def _api_panel(c: Canvas) -> None:
    d = _g("api_latency_simulation")
    zone(c, 20, 640, 890, 1040, "2. Menu reads at 4,000 req/s (api_latency_simulation.json)", "teal")
    _para(c, 40, 676, "8 API nodes, a database pool of 20 x 30 ms, one viral restaurant takes about 11.5% of menu reads. "
                      "Bars: menu p99 (log scale, 1 ms to 1,000 s); loads: database reads, about 640/s at most.", 830, 15, step=21)
    y = 740
    for i, r in enumerate(d["results"]):
        menu = next(a for a in r["apis"] if a["api"] == "menu")
        w = 360 * (math.log10(max(menu["p99_ms"], 1)) / 6)
        kind = ["red", "amber", "green"][i]
        c.text(40, y, r["name"], 14, bold=True)
        _bar(c, 40, y + 22, w, 20, kind, f"p99 {menu['p99_ms']:,.2f} ms; loads {r['db_menu_loads']:,} "
                                         f"(peak demand {r['db_menu_loads_max_per_second']:,}/s), viral menu "
                                         f"{r['db_loads_of_viral_menu']:,}", 13)
        y += 74
    best = d["results"][-1]
    _para(c, 40, y + 4, f"With stale-while-revalidate, coalescing and an L1 copy of hot menus on each node, the "
                        f"hottest L2 shard takes {best['hottest_l2_shard_pct']}% of L2 reads (even share "
                        f"{best['even_l2_shard_pct']}%), against {d['results'][1]['hottest_l2_shard_pct']}% with a "
                        f"TTL alone.", 830, 15, step=21)


def _shed_panel(c: Canvas) -> None:
    d = _g("shedding_simulation")
    zone(c, 910, 640, 1780, 1040, "3. Overload: shed recommendations, keep orders (shedding_simulation.json)", "amber")
    _para(c, 930, 676, "One node, 32 workers, limit 128 in flight. Bars: share of each class answered within 2 s.",
          830, 15, step=21)
    y = 720
    kinds = {"critical": "green", "normal": "blue", "optional": "purple"}
    for r in d["results"]:
        c.text(930, y, f"{r['name']}: goodput {r['goodput_per_s']:,}/s of {r['offered_per_s']:,}/s, "
                       f"wasted {r['wasted_work_pct']:g}%", 14, bold=True)
        y += 24
        for cl in r["classes"]:
            c.text(950, y, cl["class"], 13, color=QUIET)
            _bar(c, 1040, y, 3.2 * cl["answered_in_time_pct"], 16, kinds[cl["class"]],
                 f"{cl['answered_in_time_pct']:g}% in time, {cl['shed_pct']:g}% shed", 12)
            y += 20
        y += 14


def _part_panel(c: Canvas) -> None:
    d = _g("partition_simulation")
    zone(c, 20, 1060, 1060, 1350, "4. Rider pings by location (partition_simulation.json)", "teal")
    _para(c, 40, 1096, d["workload"] + ". Bars: busiest shard over the mean (1.0 is even); text: shards one "
                                       "nearby-riders query reads.", 1000, 15, step=21)
    y = 1160
    for r in d["results"]:
        kind = "green" if r["busiest_over_mean"] < 2 and r["shards_read_per_nearby_query"] < 16 else (
            "red" if r["busiest_over_mean"] >= 2 else "amber")
        c.text(40, y + 2, r["name"], 14, bold=True)
        _bar(c, 360, y, 60 * r["busiest_over_mean"], 20, kind,
             f"{r['busiest_over_mean']:g}x, busiest {r['busiest_shard_updates_per_s']:,}/s, "
             f"shards read per query: {r['shards_read_per_nearby_query']:g}", 13)
        y += 34
    r = d["results"][-1]
    _para(c, 40, y + 6, f"Late pings dropped by sequence number: {r['late_updates_dropped']:,}. Moving "
                        f"{r['cells_moved']} hot cells evens the load, but a query reads more shards.", 1000,
          15, step=21)


def _launch_panel(c: Canvas) -> None:
    lch = _g("partition_simulation")["launch"]
    zone(c, 1080, 1060, 1780, 1350, "5. Launching a city (partition_simulation.json)", "purple")
    c.text(1100, 1100, f"{lch['cities_before']} cities on {lch['hash_partitions_before']} partitions, one partition "
                       f"added:", 15, color=QUIET)
    _bar(c, 1100, 1140, 5 * lch["cities_moved_with_hash_mod_n"], 24, "red",
         f"hash(city) mod N moves {lch['cities_moved_with_hash_mod_n']} ({lch['cities_moved_with_hash_mod_n_pct']:g}%)",
         14)
    _bar(c, 1100, 1180, 5 * lch["cities_moved_with_routing_table"], 24, "green",
         f"routing table moves {lch['cities_moved_with_routing_table']}", 14)
    p = lch["new_partition"]
    _para(c, 1100, 1230, f"{p['city']} goes live as its own partition (home {p['home_region']}, standby "
                         f"{p['standby_region']}) with {lch['new_city_restaurants']} restaurants and "
                         f"{lch['new_city_riders']} riders; the existing cities' partitions are untouched: "
                         f"{str(lch['existing_partitions_untouched']).lower()}. A city is the natural shard: "
                         f"orders, riders and restaurants never cross it.", 660, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1440, "Food delivery at scale: dinner rush, caches, shedding and partitions",
               "Simulations that drive the real engine, cache, shedder and rider index on a virtual clock; "
               "numbers from tests/regression/golden/.")
    _rush_panel(c)
    _api_panel(c)
    _shed_panel(c)
    _part_panel(c)
    _launch_panel(c)
    legend(c, [("red", "greedy / no cache / bug"), ("blue", "batched / normal"), ("green", "the fix / critical"),
               ("amber", "stretched fleet / busy %"), ("purple", "optional / launch"), ("teal", "locality")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
