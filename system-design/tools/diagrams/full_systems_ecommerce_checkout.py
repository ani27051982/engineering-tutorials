"""Diagrams of system-design/full-systems/ecommerce-checkout (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
full-systems/ecommerce-checkout/tests/regression/golden/*.json, so the
images show what the lesson code produced: the checkout saga with its
compensations, each safety piece taken away in turn (idempotency keys,
atomic holds, a reservation TTL, compensation, the outbox, status
queries, re-validation), the payment processor cases, the normal-day and
flash-sale load tests on a virtual clock, partitioning and the capacity
plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "full-systems/ecommerce-checkout"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _n(x):
    """Thousands with commas, no trailing .0."""
    if x is None:
        return "-"
    if isinstance(x, float) and not x.is_integer():
        return f"{x:,}"
    return f"{int(x):,}"


def _usd(cents):
    sign = "-" if cents < 0 else ""
    return f"{sign}${abs(cents) / 100:,.2f}"


def _pair(rows, flag):
    return next(r for r in rows if not r[flag]), next(r for r in rows if r[flag])


def _table(c: Canvas, x0, y, cols, rows, size=14, rh=34, bad=None):
    """cols: [(title, width)]; rows: [[cell, ...]]; bad(i, j, cell) -> kind or None."""
    x = x0
    for t, wd in cols:
        c.text(x, y, t, size, bold=True)
        x += wd
    y += rh - 4
    for i, row in enumerate(rows):
        x = x0
        for j, ((_, wd), cell) in enumerate(zip(cols, row)):
            kind = bad(i, j, cell) if bad else None
            if kind:
                stroke, fill = PAL[kind]
                c.rect(x - 6, y - 7, x + wd - 12, y + line_height(size) + 7, 6, fill, stroke, 1.4)
            c.text(x, y, str(cell), size)
            x += wd
        y += rh
    return y


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
STEPS = ["load_cart", "validate", "price", "reserve_stock", "hold_promos", "authorize",
         "commit_stock", "create_order", "commit_promos", "clear_cart"]
UNDO = {"reserve_stock": "release_stock", "hold_promos": "release_promo", "authorize": "void_auth",
        "commit_stock": "uncommit_stock"}


def architecture() -> Canvas:
    k = _g("partitioning")["keys"]
    green, teal, red = PAL["green"][0], PAL["teal"][0], PAL["red"][0]
    c = Canvas(1490, "E-commerce checkout: carts, a checkout saga, payments and a flash sale",
               "full-systems/ecommerce-checkout/ (Node.js 22, standard library). Stateless services in front, "
               "partitioned stores behind, one orchestrated saga per checkout.")

    zone(c, 20, 130, 216, 1050, "Clients", "gray")
    guest = box(c, 32, 190, 204, 310, "Guest", ["X-Guest-Id", "cart only"], "gray", 19, 16)
    user = box(c, 32, 400, 204, 540, "Signed in", ["X-User-Id", "Idempotency-Key", "X-Last-Order-Id"], "gray", 19, 16)
    bots = box(c, 32, 570, 204, 680, "Bots", ["many accounts,", "first 200 ms"], "gray", 19, 16)
    admin = box(c, 32, 790, 204, 930, "Admin", ["prices, faults,", "ship, degrade,", "audit"], "gray", 19, 16)

    zone(c, 270, 130, 530, 1050, "Edge", "blue")
    deg = box(c, 284, 180, 516, 300, "Degrader", ["slots > 70%: recs off", "< 50% for 10 s: on"], "amber", 19, 16)
    api = box(c, 284, 350, 516, 690, "HTTP API", ["X-Request-Id", "JSON logs", "GET /metrics", "1 s availability cache",
                                                  "checkout slots (503)"], "blue", 21, 16)
    room = box(c, 284, 750, 516, 930, "Waiting room", ["flash sale only", "lottery for 10 s,", "1 place per device;",
                                                       "admits while sold +", "active < units"], "amber", 19, 16)

    zone(c, 600, 130, 1020, 1050, "Stateless services (any instance)", "teal")
    recs = box(c, 614, 200, 1006, 280, "Recommendations", ["switched off first"], "teal", 19, 16)
    cartsvc = box(c, 614, 320, 1006, 420, "Carts", ["merge on login, versioned writes,", "sweep for abandoned carts"], "teal", 19, 16)
    orch = box(c, 614, 470, 1006, 820, "Checkout orchestrator", ["saga per (user, Idempotency-Key)", "start: price, hold stock (TTL)",
                                                                 "pay: authorize, commit, order", "compensates in reverse; recover()"],
               "teal", 21, 17)
    pricing = box(c, 614, 870, 778, 1000, "Pricing", ["promotions: best", "combination;", "tax"], "teal", 19, 16)
    pay = box(c, 796, 870, 1006, 1000, "Payment gateway", ["status query before", "retry, fence, breaker,", "B fallback"], "teal", 18, 16)

    zone(c, 1130, 130, 1470, 830, "Partitioned stores", "purple")
    cartkv = box(c, 1138, 210, 1462, 370, "Cart KV", [k["carts"], "cart:g:{guestId}"], "purple", 19, 16)
    saga = box(c, 1138, 430, 1462, 510, "Saga log", [k["sagas"]], "purple", 19, 16)
    inv = box(c, 1138, 530, 1462, 640, "Inventory", [k["inventory"], "holds with TTL, 16 buckets"], "purple", 19, 16)
    promo = box(c, 1138, 660, 1462, 725, "Promo uses", ["promo:{code}:{userId}"], "purple", 19, 16)
    orders = box(c, 1138, 741, 1462, 818, "Orders + outbox", [k["orders"] + ", one atomic write"], "purple", 19, 16)

    zone(c, 1130, 850, 1470, 1005, "Card processors", "gray")
    pa = box(c, 1138, 888, 1462, 936, "Processor A: primary", [], "gray", 18)
    pb = box(c, 1138, 948, 1462, 996, "Processor B: fallback", [], "gray", 18)

    zone(c, 1540, 130, 1780, 1050, "After the order", "green")
    mail = box(c, 1554, 180, 1766, 290, "Email, analytics", ["CartAbandoned too", "(design, not coded)"], "green", 19, 16)
    idx = box(c, 1590, 330, 1766, 420, "Order index", [k["index"]], "green", 19, 16)
    bus = box(c, 1554, 480, 1766, 610, "Relay + event bus", ["at least once"], "green", 18, 16)
    ful = box(c, 1554, 720, 1766, 900, "Fulfilment", ["inbox dedupe", "ship per warehouse", "capture per shipment"], "green", 19, 16)

    c.arrow([(guest.x1, guest.cy), (243, guest.cy), (243, 400), (api.x0, 400)])
    c.arrow([(user.x1, user.cy), (api.x0, user.cy)])
    c.arrow([(bots.x1, 610), (api.x0, 610)])
    c.arrow([(admin.x1, admin.cy), (243, admin.cy), (243, 660), (api.x0, 660)])
    c.arrow([(api.cx, api.y0), (api.cx, deg.y1)])
    c.arrow([(api.cx, api.y1), (api.cx, room.y0)])
    c.arrow([(deg.x1, 240), (recs.x0, 240)])
    c.arrow([(api.x1, 385), (cartsvc.x0, 385)])
    c.arrow([(api.x1, 580), (orch.x0, 580)])
    c.arrow([(room.x1, 780), (orch.x0, 780)])
    c.arrow([(orch.cx, orch.y0), (orch.cx, cartsvc.y1)])
    c.arrow([(pricing.cx, orch.y1), (pricing.cx, pricing.y0)])
    c.arrow([(pay.cx, orch.y1), (pay.cx, pay.y0)])
    c.arrow([(cartsvc.x1, 345), (cartkv.x0, 345)])
    for y in (490, inv.cy, promo.cy, orders.cy):
        c.arrow([(orch.x1, y), (saga.x0, y)])
    c.arrow([(pay.x1, pa.cy), (pa.x0, pa.cy)])
    c.arrow([(pay.x1, pb.cy), (pb.x0, pb.cy)], dash=True)
    c.arrow([(cartsvc.x1, 400), (1505, 400), (1505, 520), (bus.x0, 520)], "CartAbandoned", at=(1300, 400), color=green)
    c.arrow([(orders.x1, 765), (1505, 765), (1505, 570), (bus.x0, 570)], color=green)
    c.arrow([(idx.cx, bus.y0), (idx.cx, idx.y1)], color=green)
    c.arrow([(1572, bus.y0), (1572, mail.y1)], color=green)
    c.arrow([(bus.cx, bus.y1), (bus.cx, ful.y0)], color=green)
    c.arrow([(ful.x0, 798), (orders.x1, 798)])
    c.arrow([(ful.cx, ful.y1), (ful.cx, 1028), (pay.cx, 1028), (pay.cx, pay.y1)], "capture, one per shipment", at=(1300, 1028))
    c.arrow([(orch.x0, 805), (565, 805), (565, 1080)], color=teal, dash=True)

    zone(c, 20, 1080, 1780, 1376, "The saga: start holds stock, pay commits; a failure before the order undoes the steps in reverse "
                                  "(each step and each undo carries an idempotency key)", "teal", 18)
    x, y = 40, 1130
    boxes = {}
    for s in STEPS:
        b = chip(c, x, y, s, "teal", size=17, h=38, pad=11, bold=s == "create_order")
        boxes[s] = b
        if s != STEPS[-1]:
            c.arrow([(b.x1, y + 19), (b.x1 + 44, y + 19)])
        x = b.x1 + 44
    for s, u in UNDO.items():
        b = boxes[s]
        ub = chip(c, b.x0, 1208, u, "red", size=16, h=34, pad=8)
        c.arrow([(b.cx, b.y1), (b.cx, ub.y0)], color=red, dash=True)
    c.text_c(boxes["create_order"].cx, 1192, "the pivot: no undo", 16, color=QUIET)
    for x, y, s in (
            (40, 1266, "POST /checkout runs load_cart to reserve_stock (soft hold, TTL 15 min)."),
            (40, 1290, "POST /checkout/{id}/pay runs the rest."),
            (40, 1318, "create_order is the pivot: before it, a failure compensates;"),
            (40, 1342, "after it, the saga only moves forward (retries)."),
            (940, 1266, "The order row and its OrderCreated event are one write;"),
            (940, 1290, "the relay publishes it; fulfilment captures per shipment."),
            (940, 1318, "Same Idempotency-Key again: the saga log answers with the first result"),
            (940, 1342, "(or IN_PROGRESS), never a second order.")):
        c.text(x, y, s, 16, color=QUIET)
    legend(c, [("gray", "outside"), ("blue", "edge"), ("amber", "guard"), ("teal", "stateless service, saga step"),
               ("purple", "store"), ("green", "after the order"), ("red", "undo"),
               ("arrow", "call"), ("arrow-green", "event"), ("dash", "fallback"), ("dash-red", "undo of"),
               ("dash-teal", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _missing_panel(c: Canvas) -> None:
    ch = _g("checkout")
    ca = _g("cart")
    pr = _g("pricing")
    pay = _g("payments")["authorize"]
    zone(c, 20, 130, 1100, 770, "1. Take one piece away: what goes wrong (worked examples, golden files)", "red")
    rs = _pair(ch["retriedSubmit"], "idempotency")
    ov = {r["inventoryMode"]: r for r in ch["oversell"]}
    ab = ch["abandonedReservations"]
    cr = _pair(ch["crashAfterAuthorize"], "compensate")
    oe = _pair(ch["orderEvent"], "outbox")
    blind = next(r for r in pay if "blind retry" in r["case"])
    query = next(r for r in pay if r["case"] == "response lost at A, status query")
    sp = _pair(ca["stalePrice"], "revalidate")
    pu = _pair(pr["perUserLimit"], "promoAtomic")
    rl = _pair(ca["retriedLogin"], "mergeMarker")
    cc = _pair(ca["concurrentAdds"], "casWrites")
    rows = [
        ("idempotency key", "retried pay, double click", f"{rs[0]['ordersFor2Buyers']} orders for 2 buyers", f"{rs[1]['ordersFor2Buyers']} orders"),
        ("atomic stock hold", f"5 shoppers, {ov['naive']['stock']} lamps", f"{ov['naive']['orders']} orders, oversold {ov['naive']['oversold']}",
         f"{ov['holds']['orders']} orders, oversold {ov['holds']['oversold']}"),
        ("reservation TTL", "8 carts hold 80, leave", f"{ab[0]['after20MinAvailable']} left after 20 min", f"{ab[1]['after20MinAvailable']} back"),
        ("compensation", "dies after authorize", f"{cr[0]['openAuths']} auth open, {cr[0]['heldCaps']} caps held", f"{cr[1]['openAuths']} open, {cr[1]['heldCaps']} held"),
        ("transactional outbox", "dies after order write", f"event lost, {oe[0]['openAuths']} auth open", f"shipped {oe[1]['shipped']}, captured {oe[1]['captured']}"),
        ("status query", "A loses the response", f"{blind['openHolds']} holds on the card", f"{query['openHolds']} hold"),
        ("price re-validation", "tee price up in cart", f"{_usd(sp[0]['staleCents'])} under price", sp[1]["firstAnswer"]),
        ("atomic promo hold", "WELCOME5 twice at once", f"used {pu[0]['uses']} times", f"used {pu[1]['uses']} time"),
        ("merge marker", "login sent twice", f"mug x{rl[0]['mugQty']} (want {rl[0]['expected']})", f"mug x{rl[1]['mugQty']}"),
        ("atomic cart update", "2 devices add at once", f"{len(cc[0]['lines'])} of {cc[0]['expectedLines']} lines", f"{len(cc[1]['lines'])} lines"),
        ("best combination", "SAVE10, TAKE15, FREESHIP", f"greedy {_usd(pr['greedy']['totalDiscountCents'])} off",
         f"{_usd(pr['best']['totalDiscountCents'])} off"),
    ]
    cols = [("piece", 220), ("case", 250), ("without it", 300), ("with it", 270)]
    _table(c, 40, 175, cols, [list(r) for r in rows], size=15, rh=48,
           bad=lambda i, j, cell: "red" if j == 2 else ("green" if j == 3 else None))


def _payments_panel(c: Canvas) -> None:
    p = _g("payments")
    zone(c, 1120, 130, 1780, 770, "2. Payment processors (payments.json)", "teal")
    y = 175
    c.text(1140, y, "authorize: time to answer, holds left on the card", 15, bold=True)
    y += 34
    top = max(r["ms"] for r in p["authorize"])
    names = {
        "response lost at A, blind retry at B": "lost response, blind retry",
        "response lost at A, status query": "lost response, status query",
        "request lost at A, status query, fence, B": "lost request, query, fence",
        "A answers 503, fallback to B": "503, fallback to B",
        "response lost at A and its status endpoint down: void by key": "unknown: void by key",
        "A times out, no fallback, no void: hold left behind": "unknown, no void",
    }
    for r in p["authorize"]:
        c.text(1140, y, names[r["case"]], 14)
        y += 22
        kind = "red" if r["openHolds"] > 1 or (r["result"] == "PAYMENT_UNKNOWN" and r["openHolds"]) else "teal"
        _bar(c, 1140, y, 300 * r["ms"] / top, 22, kind, f"{_n(r['ms'])} ms, {r['result']}, holds {r['openHolds']}", 13)
        y += 40
    b = _pair(p["breaker"], "breaker")
    y += 4
    c.text(1140, y, "A fails every call, 40 authorizations", 15, bold=True)
    y += 30
    for name, r in (("breaker off", b[0]), ("breaker on", b[1])):
        c.text(1140, y + 3, name, 14)
        _bar(c, 1250, y, 8 * r["callsToA"], 22, "red" if r["callsToA"] > 20 else "green", f"{r['callsToA']} calls to A", 13)
        y += 32


def _pricing_panel(c: Canvas) -> None:
    pr = _g("pricing")
    o = pr["order"]
    ch = _g("checkout")["splitShipment"]
    zone(c, 20, 790, 1100, 1090, "3. Pricing an order and splitting it across warehouses", "amber")
    y = 835
    c.text(40, y, "Order to NY (pricing.json)", 15, bold=True)
    y += 30
    for label, v in (("subtotal", o["subtotalCents"]), ("item discounts", -o["itemDiscountCents"]),
                     ("order discount", -o["orderDiscountCents"]), ("shipping", o["shippingCents"]), ("tax", o["taxCents"])):
        c.text(40, y, label, 14)
        c.text(330, y, _usd(v), 14, anchor="r")
        y += 24
    c.text(40, y, "total", 14, bold=True)
    c.text(330, y, _usd(o["totalCents"]), 14, bold=True, anchor="r")
    ta = pr["taxAllocation"]
    _para(c, 40, y + 34, f"A {_usd(ta['orderDiscountCents'])} order discount spread over lines (for tax): largest remainder "
                         f"allocates {_usd(ta['exact']['allocated'])}, rounding each line down {_usd(ta['floor']['allocated'])}.",
          300, 13, step=19)
    x = 400
    y = 835
    c.text(x, y, f"Split shipment (checkout.json): one authorization of {_usd(ch['authorizedCents'])}", 15, bold=True)
    y += 34
    for s in ch["shipments"]:
        lines = ", ".join(f"{ln['sku']} x{ln['qty']}" for ln in s["lines"])
        chip(c, x, y, s["wh"], "purple", size=14, h=30, pad=8, bold=True)
        c.text(x + 110, y + 5, f"{lines}: {_usd(s['amountCents'])}, {s['etaDays']} d", 14)
        y += 42
    for cap in ch["captures"]:
        c.text(x, y, f"ship, then capture {_usd(cap['cents'])} with key {cap['key']}", 14, color=QUIET)
        y += 24
    _para(c, x, y + 10, f"Captured {_usd(ch['capturedCents'])} of {_usd(ch['authorizedCents'])}: the card is charged only for what has "
                        "shipped, and a shipment that is cancelled is released from the authorization instead.", 680, 14, step=20)


def _cart_panel(c: Canvas) -> None:
    ca = _g("cart")
    zone(c, 1120, 790, 1780, 1090, "4. Cart merge on login (cart.json)", "blue")
    y = 835
    for m in ca["merge"]["conflicts"]:
        c.text(1140, y, f"{m['sku']}: guest {m['guest']} + signed in {m['user']} -> {m['result']}", 14, bold=True)
        y += 22
        c.text(1160, y, m["rule"], 14, color=QUIET)
        y += 30
    c.text(1140, y, "merged: " + ", ".join(f"{ln['sku']} x{ln['qty']}" for ln in ca["merge"]["lines"]), 14)
    y += 34
    a = ca["abandonment"]
    _para(c, 1140, y, f"CartAbandoned after 30 idle minutes: sweeps at {', '.join(str(m) for m in a['afterMin'])} min emit "
                      f"{', '.join(str(e) for e in a['events'])} events (one per idle cart, again only after it changes).",
          620, 14, step=20)


def algorithms() -> Canvas:
    c = Canvas(1170, "How checkout stays correct: each safety piece, and what breaks without it",
               "Worked examples on a virtual clock: every number below comes from the lesson's golden files.")
    _missing_panel(c)
    _payments_panel(c)
    _pricing_panel(c)
    _cart_panel(c)
    legend(c, [("red", "bug or loss"), ("green", "fixed"), ("teal", "processor call"), ("amber", "pricing"),
               ("purple", "warehouse"), ("blue", "cart")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
DAY_SHORT = {
    "naive (no keys, check-then-decrement, blind retry)": "naive",
    "saga + outbox + keys, holds without TTL, processor A only": "saga, no TTL, A only",
    "+ reservation TTL": "+ reservation TTL",
    "+ processor B fallback (status query, fence, breaker)": "+ processor B",
    "+ graceful degradation (recommendations off)": "+ degradation",
}
FLASH_SHORT = {
    "1 counter, atomic holds": "1 counter",
    "16 buckets, atomic holds": "16 buckets",
    "16 buckets + waiting room": "16 buckets + room",
    "16 buckets + waiting room, holds without TTL": "room, no hold TTL",
}


def _day_panel(c: Canvas) -> None:
    sim = _g("load_test")
    d = sim["workload"]["day"]
    zone(c, 20, 130, 1780, 470, "1. Normal day on a virtual clock (load_test.json)", "blue")
    _para(c, 40, 170, f"{d['shoppersPerSec']} shoppers/s for {d['durationSec']} s; processor A browns out from "
                      f"{d['brownout']['fromSec']} to {d['brownout']['toSec']} s; the bus delivers {d['dupRate'] * 100:g}% twice; "
                      f"the order service dies after {d['crashAfterWriteRate'] * 100:g}% of its writes.", 1700, 14, step=20)
    cols = [("design", 260), ("orders", 120), ("double orders", 150), ("charged twice", 150), ("units leaked", 150),
            ("auths open", 130), ("events lost", 130), ("stale price", 130), ("5xx %", 100), ("recs served %", 160),
            ("pay p99 ms", 140)]
    rows = [[DAY_SHORT[r["config"]], _n(r["orders"]), _n(r["doubleOrders"]), _n(r["doubleCharged"]), _n(r["leakedUnits"]),
             _n(r["openAuths"]), _n(r["lostEvents"]), _n(r["staleOrders"]), f"{r['serverErrorPct']:g}",
             f"{r['recsServedPct']:g}", _n(r["payP99Ms"])] for r in sim["normalDay"]]

    def bad(i, j, cell):
        if 2 <= j <= 7:
            return "red" if cell != "0" else "green"
        return None

    _table(c, 40, 215, cols, rows, size=15, rh=44, bad=bad)


def _flash_panel(c: Canvas) -> None:
    sim = _g("load_test")
    f = sim["workload"]["flash"]
    naive = _g("flash_naive")
    zone(c, 20, 490, 1100, 860, "2. Flash sale (load_test.json, flash_naive.json)", "amber")
    _para(c, 40, 530, f"{_n(f['units'])} units; {_n(f['humans'])} people plus {_n(f['bots'])} bots with "
                      f"{f['accountsPerBot']} accounts each; one inventory partition serves an operation in "
                      f"{f['inventory']['serviceMs']:g} ms.", 1040, 14, step=20)
    cols = [("design", 220), ("sold", 100), ("oversold", 110), ("start 5xx %", 130), ("checkout p99", 150),
            ("bots got %", 130), ("hottest part. %", 160)]
    rows = [[FLASH_SHORT[r["config"]], _n(r["unitsSold"]), _n(r["oversold"]), f"{r['startErrorPct']:g}",
             f"{_n(r['checkoutP99Ms'])} ms", f"{r['botSharePct']:g}", f"{r['hottestPartitionPct']:g}"] for r in sim["flashSale"]]

    def bad(i, j, cell):
        if j == 2:
            return "green"
        if j == 3 and cell != "0":
            return "red"
        if j == 5 and float(cell) > 10:
            return "red"
        if j == 6 and float(cell) > 50:
            return "red"
        return None

    y = _table(c, 40, 580, cols, rows, size=15, rh=42, bad=bad)
    nv = naive["rows"][0]
    _para(c, 40, y + 4, f"Naive design at a tenth of the size ({_n(naive['units'])} units, {_n(naive['shoppers'])} shoppers): "
                        f"check at start, read-then-write at pay sold {_n(nv['unitsSold'])}, oversold {_n(nv['oversold'])}.",
          1040, 14, color=PAL["red"][0], step=20)


def _partition_panel(c: Canvas) -> None:
    p = _g("partitioning")
    zone(c, 1120, 490, 1780, 860, "3. Partitioning and read-your-writes", "purple")
    y = 535
    a = p["addNinthPartition"]
    c.text(1140, y, f"8 -> 9 partitions, {_n(a['carts'])} carts: keys moved", 15, bold=True)
    y += 30
    for name, v in (("hash ring", a["ringMovedPct"]), ("hash mod N", a["moduloMovedPct"])):
        c.text(1140, y + 3, name, 14)
        _bar(c, 1260, y, 3.5 * v, 22, "purple" if v < 50 else "red", f"{v:g}%", 13)
        y += 30
    rb = _pair(p["rebalance"], "copy")
    c.text(1140, y, f"carts still found: {rb[0]['foundPct']:g}% without copying, {rb[1]['foundPct']:g}% with", 14, color=QUIET)
    y += 34
    s = p["ordersSpread"]
    c.text(1140, y, f"{_n(s['orders'])} orders by order id: busiest partition {s['maxOverMean']:g}x the mean", 14)
    y += 26
    h = p["hotSku"]
    c.text(1140, y, f"hot SKU: 1 key on {h['oneKey']['partitionsUsed']} partition, {h['buckets']['buckets']} buckets "
                    f"on {h['buckets']['partitionsUsed']}", 14)
    y += 36
    r = p["readYourWrites"]
    c.text(1140, y, "\"my orders\" right after paying", 15, bold=True)
    y += 28
    for label, v in (("index only", r["rightAfter"]), ("+ X-Last-Order-Id", r["rightAfterWithLastOrderId"]),
                     ("1 s later", r["oneSecondLater"])):
        kind = "green" if v["sees"] else "red"
        chip(c, 1140, y, f"{label}: {v['sees']} ({v['source']})", kind, size=14, h=28, pad=8)
        y += 36


def _capacity_panel(c: Canvas) -> None:
    d = _g("capacity")
    a = d["assumptions"]
    zone(c, 20, 880, 1780, 1130, "4. Capacity plan (capacity.json)", "green")
    _para(c, 40, 920, f"{_n(a['ordersPerDay'])} orders/day at 1x, peak {a['peakFactor']}x the average, {a['startsPerOrder']:g} "
                      f"checkouts started per order, {a['storeOpsPerStart']} + {a['storeOpsPerOrder']} store operations per "
                      f"start and order, {a['replicas']} replicas, payment accounts at {a['paymentTpsPerAccount']} TPS each.",
          1700, 14, step=20)
    cols = [("scale", 90), ("peak orders/s", 160), ("store ops/s", 150), ("partitions", 130), ("instances", 120),
            ("payment TPS", 140), ("accounts", 110), ("events/s", 120), ("orders GB/yr", 150),
            ("flash ops/s", 150), ("buckets", 110), ("with room", 120)]
    rows = [[f"{r['scale']}x", _n(r["peakOrdersPerSec"]), _n(r["storeOpsPerSec"]), _n(r["storePartitions"]),
             _n(r["checkoutInstances"]), _n(r["paymentTps"]), _n(r["paymentAccounts"]), _n(r["eventsPerSec"]),
             _n(r["orderStorageGBPerYear"]), _n(r["flashHotOpsPerSec"]), _n(r["flashBucketsNoRoom"]),
             _n(r["flashBucketsWithRoom"])] for r in d["rows"]]
    _table(c, 40, 970, cols, rows, size=15, rh=40)


def scaling() -> Canvas:
    c = Canvas(1210, "Running it at scale: a normal day, a flash sale, partitions and capacity",
               "Deterministic simulation on a virtual clock (make load-test); the real HTTP run is machine-dependent "
               "and only checked for correctness.")
    _day_panel(c)
    _flash_panel(c)
    _partition_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "correct / healthy"), ("red", "bug, loss or hot spot"), ("blue", "normal day"),
               ("amber", "flash sale"), ("purple", "partitions")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
