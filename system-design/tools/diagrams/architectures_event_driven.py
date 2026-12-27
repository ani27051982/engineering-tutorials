"""Diagrams of system-design/architectures/event-driven (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
architectures/event-driven/tests/regression/golden/*.json, so the images
show what the lesson code produced: one order's causation tree rebuilt
from logs, thin events against event-carried state, schema compatibility
and upcasting, partition skew and out-of-order arrival, read-your-own-write
against a lagging view, choreography against orchestration, the
virtual-clock load test, a lagging consumer catching up, the one hour
replay and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "architectures/event-driven"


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


def _results():
    return {r["config"].split(":")[0].split(" (")[0].split(",")[0]: r for r in _g("load_test")["results"]}


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    res = _results()
    base = res["baseline"]
    lt = _g("load_test")
    w, p = lt["workload"], lt["platform"]
    c = Canvas(1314, "Event-driven food ordering: services that react to events on a partitioned log",
               f"architectures/event-driven/ (Node.js 22, standard library). Numbers: the virtual-clock run at "
               f"{w['ordersPerMin']:,} orders/min, {p['partitions']} partitions per topic (load_test.json).")
    amber, blue, purple, red, teal = (PAL[k][0] for k in ("amber", "blue", "purple", "red", "teal"))
    small = {"title_size": 19, "line_size": 16}

    # Left: the customer and the view the customer reads.
    app = box(c, 20, 335, 280, 515, "Customer app", ["POST /orders", "GET /orders/{id}", "X-Min-Version: 1"], "gray",
              **small)
    view = box(c, 20, 590, 280, 886, "Order view (2)",
               ["reads all 4 topics;", "applies orderVersion n+1", "only, parks early events,", "drops duplicates;",
                f"lag p99 {base['viewLagP99Ms']:g} ms at baseline.", "X-Min-Version waits 200 ms,",
                "then the write model"], "green", **small)

    # The write side.
    zone(c, 350, 170, 640, 886, "Order service", "amber")
    read = box(c, 365, 215, 625, 335, "Read API", ["what thin events make", "every consumer call back",
                                                   "(here a method call)"], "amber", **small)
    osvc = box(c, 365, 365, 625, 640, "Order API (write side)",
               ["validates, stores the order", "(the write model),", "publishes OrderPlaced v2", "(outbox in production);",
                "201, X-Order-Version: 1"], "amber", **small)
    comp = box(c, 365, 680, 625, 810, "Compensation", ["order group (1):", "PaymentFailed ->", "OrderCancelled"],
               "amber", **small)

    # The log.
    zone(c, 745, 170, 1085, 886, f"Log: 4 topics x {p['partitions']} partitions", "blue")
    tops = []
    for i, (name, types) in enumerate([("orders", "OrderPlaced, OrderCancelled"),
                                       ("payments", "PaymentAuthorized, PaymentFailed"),
                                       ("kitchen", "OrderAccepted, FoodReady"),
                                       ("dispatch", "CourierAssigned, OrderDelivered")]):
        b = box(c, 760, 215 + i * 120, 1070, 305 + i * 120, name, [types], "blue", **small)
        for k in range(p["partitions"]):
            c.rect(b.x0 + 109 + k * 12, b.y1 - 13, b.x0 + 117 + k * 12, b.y1 - 7, 2, PAL["blue"][0])
        tops.append(b)
    orders, payments, _, dispatch = tops
    dlq = box(c, 760, 688, 1070, 772, "<topic>.dlq", [f"{p['retry']['maxAttempts']} attempts; view, analytics too;",
                                                      "transient errors retry for ever"], "red", **small)
    reg = box(c, 760, 786, 1070, 870, "Schema registry", ["FULL_TRANSITIVE, checked on", "deploy and on publish"],
              "purple", **small)

    # The consumer groups, each half a step below the topic it reads.
    zone(c, 1165, 170, 1500, 886, "Consumer groups (members)", "teal", size=18)
    pay, kit, dis, ntf = (box(c, 1180, 275 + i * 120, 1452, 365 + i * 120, name, lines, "teal", **small)
                          for i, (name, lines) in enumerate([
                              ("payment (4)", ["orders -> PaymentAuthorized", "or PaymentFailed"]),
                              ("kitchen (2)", ["payments, orders (local copy)", "-> OrderAccepted, FoodReady"]),
                              ("dispatch (2)", ["kitchen -> CourierAssigned,", "OrderDelivered"]),
                              ("notification (2)", ["dispatch, orders", "-> push"])]))
    rules = [box(c, 1545, 215, 1780, 395, "Group membership",
                 ["partitions spread round", "robin; a dead member", f"leaves after {p['sessionTimeoutMs'] // 1000} s;",
                  "commits from an older", "generation are fenced"], "teal", **small),
             box(c, 1545, 415, 1780, 595, "Every member",
                 ["fetch, handle, commit;", "a crash before the", "commit: redelivery, so",
                  "every handler is", "idempotent by order"], "teal", **small)]
    phone = box(c, 1545, 645, 1780, 755, "Push to phone", ["courier assigned,", "delivered, cancelled"], "gray", **small)

    # The projections and the people who run it.
    ana = box(c, 745, 967, 1085, 1197, "Analytics projection (1)",
              ["reads all 4 topics;", "sums per city and currency,", "dedupe by (order, event type),",
               "commutative: any order works;", "replay rebuilds it from offset 0", "and replaces the live copy"],
              "green", **small)
    ops = box(c, 1165, 1007, 1420, 1157, "Support, on call",
              ["GET /flows/{correlationId}", "GET /metrics", "POST /admin/replay"], "gray", **small)
    trace = box(c, 1500, 967, 1780, 1197, "Tracing from logs",
                ["every publish and handle, also", "in order service, view and", "analytics: correlationId,",
                 "causationId, offset. GET /flows",
                 "rebuilds the tree, names the", "missing step of a stuck flow", "and the dead letters"], "purple", **small)
    run = box(c, 20, 967, 640, 1197, f"Baseline results ({w['durationSec']} s at {w['ordersPerMin']:,}/min)",
              [f"order to delivered p50 {base['p50Ms']:g} ms, p99 {base['p99Ms']:g} ms",
               f"{base['eventsPerOrder']:g} events per order, {base['bytesPerEvent']} bytes each",
               f"max lag {base['maxLagEvents']} events ({base['maxLagGroup']})",
               f"{base['duplicatesAbsorbed']:,} duplicate deliveries absorbed",
               f"{base['dlq']} dead letters ({base['dlq'] // 4} poison events x 4 groups)"], "gray", **small)

    # Requests and reads.
    c.arrow([(app.x1, 425), (osvc.x0, 425)])
    c.text_c(315, 406, "POST", 17, color=QUIET)
    c.arrow([(150, app.y1), (150, view.y0)], "GET", at=(150, 548), label_size=17)
    c.arrow([(view.x1, 616), (osvc.x0, 616)])
    c.arrow([(ntf.x1, 700), (phone.x0, 700)])
    c.arrow([(ops.x0, ops.cy), (ana.x1, ops.cy)])
    c.arrow([(ops.x1, ops.cy), (trace.x0, ops.cy)])
    c.text_c(1125, ops.cy - 20, "replay", 17, color=QUIET)
    c.text_c(1460, ops.cy - 20, "flows", 17, color=QUIET)
    c.arrow([(1240, ops.y0), (1240, 886)], "GET /metrics", at=(1240, 952), label_size=17)

    # Publishes: each service writes to its own topic.
    c.arrow([(osvc.x1, 420), (665, 420), (665, 240), (orders.x0, 240)], color=blue)
    c.arrow([(comp.x1, 715), (690, 715), (690, 270), (orders.x0, 270)], color=blue)
    for svc, topic in zip((pay, kit, dis), tops[1:]):
        c.arrow([(svc.x0, topic.y0 + 15), (topic.x1, topic.y0 + 15)], color=blue)

    # Fetches: each group reads batches from its topics.
    for topic, svc in zip(tops, (pay, kit, dis, ntf)):
        c.arrow([(topic.x1, topic.y1 - 15), (svc.x0, topic.y1 - 15)], color=teal)
    c.arrow([(payments.x0, 380), (715, 380), (715, 770), (comp.x1, 770)], color=teal)
    c.arrow([(orders.x1, 240), (1477, 240), (1477, 660), (ntf.x1, 660)], color=teal)
    c.arrow([(1477, kit.cy), (kit.x1, kit.cy)], color=teal)
    c.arrow([(770, 886), (770, 914), (150, 914), (150, view.y1)], "all 4 topics", at=(480, 914), color=teal,
            label_size=17)
    c.arrow([(980, 886), (980, ana.y0)], "all 4 topics", color=teal, label_size=17)

    # Dead letters, schema checks, logs, call-backs and what the panels describe.
    c.arrow([(1165, 742), (dlq.x1, 742)], color=red)
    c.arrow([(640, 828), (reg.x0, 828)], color=purple, dash=True)
    c.arrow([(1165, 828), (reg.x1, 828)], color=purple, dash=True)
    c.arrow([(1330, 886), (1330, 922), (1640, 922), (1640, trace.y0)], "log lines", color=purple, label_size=17)
    c.arrow([(1330, 170), (1330, 142), (585, 142), (585, read.y0)], "thin events: call back for the order (view and analytics too)",
            color=amber, dash=True, label_size=17)
    for b in rules:
        c.arrow([(b.x0, b.cy), (1500, b.cy)], dash=True)
    c.arrow([(run.x1, 1082), (692, 1082), (692, 940), (870, 940), (870, 886)], dash=True)
    legend(c, [("amber", "order service"), ("blue", "event log"), ("teal", "consumer group"), ("green", "read model"),
               ("purple", "registry, tracing"), ("red", "dead letters"), ("gray", "client, load test"),
               ("arrow", "request or call"), ("arrow-blue", "publish an event"), ("arrow-teal", "fetch a batch"),
               ("arrow-red", "dead-letter"), ("arrow-purple", "log lines"), ("dash-purple", "schema check"),
               ("dash-amber", "thin-event call back"), ("dash", "rule or result of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
STEP_KIND = {"OrderPlaced": "amber", "PaymentAuthorized": "teal", "PaymentFailed": "red", "OrderCancelled": "red",
             "OrderAccepted": "teal", "FoodReady": "teal", "CourierAssigned": "teal", "OrderDelivered": "green"}


def _tree_panel(c: Canvas) -> None:
    f = _g("flow")
    ch = f["choreography"]
    zone(c, 20, 130, 600, 640, "1. One order, rebuilt from logs (flow.json)", "blue")
    y = 172
    for depth, s in enumerate(ch["steps"]):  # a linear causation chain: each step is caused by the one before
        x = 40 + depth * 22
        b = chip(c, x, y, s["type"], STEP_KIND[s["type"]], size=14, h=28, pad=8, bold=True)
        c.text(b.x1 + 8, y + 5, f"{s['producer']}, +{s['atMs']} ms", 13, color=QUIET)
        y += 33
    y += 4
    c.text(40, y, f"Each event's causationId is the event before it; {ch['durationMs']} ms end to end.", 13,
           color=QUIET)
    y += 30
    d = f["declined"]
    c.text(40, y, "A declined card (compensation):", 14, bold=True)
    y += 26
    x = 40
    for line in d["tree"]:
        t = line.strip().split(" [")[0]
        b = chip(c, x, y, t, STEP_KIND[t], size=13, h=26, pad=7)
        x = b.x1 + 12
    y += 40
    po = f["poison"]
    st = po["stuck"]
    y = _para(c, 40, y, f"A poison order: stuck after {st['after']}, waiting for {st['waitingFor']}; "
                        f"{po['failures']} failed attempts, "
                        f"dead-lettered by {len(po['deadLettered'])} groups. The other orders kept moving.", 540, 13, step=19)
    orch = f["orchestration"]
    cmds = [x.strip().split(" [")[0] for x in orch["tree"] if x.strip().split(" [")[0] in
            ("AuthorizePayment", "PrepareFood", "AssignCourier", "CancelOrder")]
    y += 8
    c.text(40, y, "The same order, orchestrated:", 14, bold=True)
    y += 26
    x = 40
    for t in cmds:
        b = chip(c, x, y, t, "purple", size=13, h=26, pad=7)
        x = b.x1 + 12
    _para(c, 40, y + 38, f"{orch['events']} events plus {orch['commands']} commands; {orch['durationMs']} ms end to "
                         "end, because every step goes through the orchestrator.", 540, 13, step=19)


def _styles_panel(c: Canvas) -> None:
    es = _g("event_styles")
    ch = {r["flow"]: r for r in _g("choreography")["rows"]}
    zone(c, 620, 130, 1190, 640, "2. Event styles and flow styles", "amber")
    y = 172
    c.text(640, y, "Order read API down for 10 s, 200 orders (event_styles.json):", 14, bold=True)
    y += 30
    for s in es["styles"]:
        o = s["outage"]
        name = "thin (notification)" if s["style"] == "notification" else "fat (state transfer)"
        kind = "red" if o["completedWhileDown"] == 0 else "green"
        c.text(640, y + 3, name, 13, bold=True)
        _bar(c, 810, y, o["completedWhileDown"] + 1, 22, kind, f"{o['completedWhileDown']} done while down", 13)
        y += 28
        c.text(810, y, f"{s['bytesPerEvent']} B/event, {s['callbacksPerOrder']:g} call-backs/order", 13, color=QUIET)
        y += 30
    y += 6
    c.text(640, y, "Choreography vs orchestration (choreography.json):", 14, bold=True)
    y += 30
    for name in ("choreography", "orchestration"):
        r = ch[name]
        chip(c, 640, y, name, "teal" if name == "choreography" else "purple", size=13, h=26, pad=7, bold=True)
        c.text(790, y + 4, f"{r['messagesPerOrder']:g} msgs/order, p50 {r['p50Ms']:g} ms, "
                           f"{len(r['serviceEdges'])} service edges", 13, color=QUIET)
        y += 34
    y = _para(c, 640, y + 2, "Add a fraud check: choreography changes " +
              " and ".join(x.split(" (")[0] for x in ch["choreography"]["addFraudCheck"]["change"]) +
              "; orchestration changes only the orchestrator.", 530, 13, step=19)
    y = _para(c, 640, y + 4, "Where is my order: choreography rebuilds it from logs, orchestration reads "
                             "the orchestrator's state.", 530, 13, step=19)
    src = es["eventSourcing"]
    y += 12
    c.text(640, y, "Fields of OrderPlaced each consumer depends on:", 14, bold=True)
    y += 26
    x = 640
    for cp in es["coupling"]:
        b = chip(c, x, y, f"{cp['consumer']} {cp['fieldsFromEvent']}", "gray", size=12, h=24, pad=6)
        x = b.x1 + 8
    _para(c, 640, y + 36, f"Event sourcing: folding the {len(src['events'])} events gives "
                          f"{src['folded']['status']} v{src['folded']['version']}, the same as the view.",
          530, 13, step=19)


def _schema_panel(c: Canvas) -> None:
    s = _g("schema_evolution")
    zone(c, 1210, 130, 1780, 640, "3. Schema evolution (schema_evolution.json)", "purple")
    y = 172
    for col, x in (("BACKWARD", 1550), ("FORWARD", 1624), ("FULL_TRANSITIVE", 1716)):
        c.text(x, y, col, 11, bold=True, anchor="m")
    y += 24
    for r in s["compatibility"]:
        label = r["change"].split(": ", 1)[-1] if r["change"].startswith("v3:") else r["change"].split(": ")[0]
        label = ("v3: " if r["change"].startswith("v3:") else "") + label
        if len(wrap(label, 12, 360)) > 1:
            label = wrap(label, 12, 350)[0] + " ..."
        c.text(1230, y + 2, label, 12)
        for key, x in (("BACKWARD", 1550), ("FORWARD", 1624), ("FULL_TRANSITIVE", 1716)):
            ok = r[key]
            chip(c, x - 12, y, "ok" if ok else "no", "green" if ok else "red", size=11, h=20, pad=5)
        y += 28
    y += 8
    c.text(1230, y, "Registering in order:", 14, bold=True)
    y += 26
    for d in s["deploys"]:
        kind = "green" if d["registered"] else "red"
        chip(c, 1230, y, "registered" if d["registered"] else "REJECTED", kind, size=12, h=24, pad=6)
        c.text(1340, y + 3, d["schema"], 13, color=QUIET)
        y += 30
    y += 6
    up = s["upcast"]
    rv = s["revenueFromV1"]
    y = _para(c, 1230, y, f"A v1 London order read as v3: with the upcaster {up['withUpcaster']['currency']}, "
                          f"{up['withUpcaster']['totalCents']} cents; defaults alone say "
                          f"{up['defaultsOnly']['currency']} and no totalCents.", 530, 13, step=19)
    _para(c, 1230, y + 2, f"Over {rv['orders']:,} v1 orders, defaults alone move "
                          f"{rv['withUpcaster']['GBP'] // 100:,} GBP of revenue into EUR.", 530, 13, step=19)


def _partition_panel(c: Canvas) -> None:
    o = _g("ordering")
    pt = o["partitioning"]
    zone(c, 20, 660, 600, 1125, "4. Partition keys and skew (ordering.json)", "blue")
    y = 700
    c.text(40, y, f"{pt['orders']:,} orders on 8 partitions:", 14, bold=True)
    y += 28
    top = max(pt["byRestaurant"]["counts"])
    for key, kind in (("byOrder", "green"), ("byRestaurant", "red")):
        name = "key = orderId" if key == "byOrder" else "key = restaurantId"
        c.text(40, y, f"{name} (max/mean {pt[key]['maxOverMean']:g})", 13, color=QUIET)
        y += 22
        for i, n in enumerate(pt[key]["counts"]):
            h = 60 * n / top
            stroke, fill = PAL[kind]
            c.rect(50 + i * 58, y + 60 - h, 90 + i * 58, y + 60, 3, fill, stroke, 2)
        y += 72
    y = _para(c, 40, y, f"Restaurant {pt['hottestRestaurant']['id']} alone is {pt['hottestRestaurant']['sharePct']}% "
                        "of orders: per-restaurant order costs a hot partition.", 540, 13, step=19)
    rp = o["repartition"]
    pk = o["perKey"]
    y += 8
    y = _para(c, 40, y, f"Per key: {pk['perKeyInversions']} inversions in {pk['events']:,} events, while "
                        f"{pk['arrivedAfterALaterPublishedEvent']} events were overtaken by other keys. "
                        f"Growing 4 to 8 partitions with a backlog moved {rp['keysMoved']} of {rp['keys']} keys and "
                        f"put {rp['eventsOutOfOrder']} events out of order.", 540, 13, step=19)
    _bar(c, 40, y + 6, 3 * rp["naiveDelivered"], 22, "red", f"naive view: {rp['naiveDelivered']} delivered", 13)
    _bar(c, 40, y + 36, 3 * rp["viewDelivered"], 22, "green", f"version-checked: {rp['viewDelivered']}", 13)


def _arrival_panel(c: Canvas) -> None:
    o = _g("ordering")
    zone(c, 620, 660, 1190, 1125, "5. Out of order, duplicates, poison", "green")
    y = 700
    c.text(640, y, "One order's events arriving across topics:", 14, bold=True)
    y += 26
    for x, h in ((640, "arrives"), (840, "check"), (935, "view"), (1045, "last write wins")):
        c.text(x, y, h, 12, bold=True, color=QUIET)
    y += 22
    for r in o["crossTopic"]:
        kind = {"applied": "green", "parked": "amber", "duplicate": "gray"}[r["versionCheck"]]
        c.text(640, y + 4, f"{r['arrives']} v{r['orderVersion']}", 13)
        chip(c, 840, y, r["versionCheck"], kind, size=12, h=24, pad=6)
        bad = r["naiveStatus"] != r["viewStatus"]
        c.text(935, y + 4, f"{r['viewStatus']}", 12, color=QUIET)
        c.text(1045, y + 4, r["naiveStatus"], 12, color=PAL["red"][0] if bad else QUIET)
        y += 30
    y += 6
    idem = o["idempotency"]["analyticsValue"]
    y = _para(c, 640, y, f"{o['idempotency']['redelivered']} redelivered records: charges stay "
                         f"{o['idempotency']['charges']['after']}; deduplicated analytics EUR "
                         f"{idem['afterDedupe']['EUR'] // 100:,}, naive {idem['afterNaive']['EUR'] // 100:,}.", 530, 13, step=19)
    y += 6
    c.text(640, y, "One poison event, 99 good ones, 10 s later:", 14, bold=True)
    y += 26
    for r in o["poison"]:
        kind = "green" if r["dlq"] else "red"
        _bar(c, 640, y, 3 * r["handled"], 22, kind, f"DLQ {'on' if r['dlq'] else 'off'}: {r['handled']} handled, "
                                                    f"lag {r['lagAfter10s']}", 13)
        y += 30


def _ryow_panel(c: Canvas) -> None:
    co = _g("consistency")
    zone(c, 1210, 660, 1780, 1125, f"6. Read your own write {co['readAfterMs']} ms later", "teal")
    y = 700
    _para(c, 1230, y, f"GET right after POST, 600 orders (consistency.json). With X-Min-Version the server waits "
                      f"up to {co['waitMs']} ms, then answers from the write model.", 530, 13, step=19)
    y += 50
    for r in co["rows"]:
        c.text(1230, y, r["view"], 14, bold=True)
        y += 24
        c.text(1230, y, f"visible after p50 {r['placedLagP50Ms']:g} ms, p99 {r['placedLagP99Ms']:g} ms", 13,
               color=QUIET)
        y += 26
        _bar(c, 1230, y, 3 * r["withoutToken"]["notFoundPct"] + 1, 20, "red",
             f"no token: {r['withoutToken']['notFoundPct']:g}% 404", 13)
        y += 28
        wt = r["withToken"]
        x = 1230
        for key, kind in (("readModelPct", "green"), ("afterWaitPct", "amber"), ("writeModelPct", "blue")):
            w = 3 * wt[key]
            if w > 0:
                stroke, fill = PAL[kind]
                c.rect(x, y, x + w, y + 20, 3, fill, stroke, 2)
                x += w
        y += 26
        c.text(1230, y, f"token: {wt['readModelPct']:g}% view, {wt['afterWaitPct']:g}% after wait, "
                        f"{wt['writeModelPct']:g}% write model, 0% 404", 12, color=QUIET)
        y += 40


def algorithms() -> Canvas:
    c = Canvas(1210, "How the events flow: causation, styles, schemas, ordering, consistency",
               "Each panel is a worked example from the lesson's golden files (virtual clock, fixed seeds).")
    _tree_panel(c)
    _styles_panel(c)
    _schema_panel(c)
    _partition_panel(c)
    _arrival_panel(c)
    _ryow_panel(c)
    legend(c, [("green", "good, read model"), ("amber", "order, parked, waited"), ("teal", "reaction"),
               ("red", "error, anomaly, rejected"), ("purple", "orchestration, schema"), ("blue", "write model"),
               ("gray", "duplicate, field count")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_panel(c: Canvas) -> None:
    lt = _g("load_test")
    w = lt["workload"]
    zone(c, 20, 130, 1780, 560, "1. Load test on a virtual clock (load_test.json)", "purple")
    c.text(40, 170, f"{lt['results'][0]['orders']:,} orders at {w['ordersPerMin']:,}/min for {w['durationSec']} s, "
                    f"then {w['drainSec']} s to drain; 1 poison event in {w['poisonEvery']:,}; "
                    f"{w['producerDuplicateRate'] * 100:g}% of publishes written twice. Same seed, same numbers.",
           14, color=QUIET)
    heads = [(40, "config"), (520, "not done %"), (630, "p50 ms"), (735, "p99 ms"), (845, "max lag (group)"),
             (1040, "msgs/order"), (1145, "call-backs"), (1250, "dups absorbed"), (1385, "DLQ"),
             (1460, "read-after-write miss %")]
    y = 208
    for x, h in heads:
        c.text(x, y, h, 13, bold=True)
    for r in lt["results"]:
        y += 40
        kind = "red" if r["errorPct"] > 10 or r["p50Ms"] > 1000 else ("amber" if r["maxLagEvents"] > 1000 else "green")
        name = r["config"]
        if len(wrap(name, 13, 460)) > 1:
            name = wrap(name, 13, 450)[0] + " ..."
        chip(c, 40, y - 5, name, kind, size=13, h=28, pad=7)
        vals = [f"{r['errorPct']:g}", f"{r['p50Ms']:,}", f"{r['p99Ms']:,}", f"{r['maxLagEvents']:,} ({r['maxLagGroup']})",
                f"{r['messagesPerOrder']:g}", f"{r['callbacksPerOrder']:g}", f"{r['duplicatesAbsorbed']:,}",
                f"{r['dlq']:,}", f"{r['readAfterWriteMissPct']:g}"]
        for (x, _), v in zip(heads[1:], vals):
            c.text(x, y, v, 14)


def _catchup_panel(c: Canvas) -> None:
    crash = next(r for r in _g("load_test")["results"] if "series" in r)
    base = _results()["baseline"]
    zone(c, 20, 580, 890, 1030, "2. Analytics crashes at 60 s, back at 120 s", "amber")
    s = crash["series"]
    x0, y0, x1, y1 = 90, 640, 860, 930
    top = max(p["lag"] for p in s)
    tmax = max(p["t"] for p in s)
    c.line([(x0, y1), (x1, y1)], PAL["gray"][0], 2)
    c.line([(x0, y0), (x0, y1)], PAL["gray"][0], 2)
    pts = [(x0 + (x1 - x0) * p["t"] / tmax, y1 - (y1 - y0) * p["lag"] / top) for p in s]
    c.line(pts, PAL["amber"][0], 3)
    for t in range(0, tmax + 1, 60):
        c.text(x0 + (x1 - x0) * t / tmax, y1 + 8, f"{t} s", 12, color=QUIET, anchor="m")
    c.text(x0 - 8, y0 - 8, f"{top:,}", 12, color=QUIET, anchor="r")
    c.text(x0 - 8, y1 - 10, "0", 12, color=QUIET, anchor="r")
    peak = max(s, key=lambda p: p["lag"])
    c.text(x0 + (x1 - x0) * peak["t"] / tmax + 10, y0 + 4, f"lag {peak['lag']:,} events", 13, color=QUIET)
    _para(c, 40, 962, f"The group noticed after the session timeout; the restarted member caught up in "
                      f"{crash['catchUpSec']} s. All consumers together absorbed {crash['duplicatesAbsorbed']:,} "
                      f"duplicates ({base['duplicatesAbsorbed']:,} without the crash). "
                      f"Orders never waited: p99 {crash['p99Ms']:g} ms.", 830, 13, step=19)


def _replay_panel(c: Canvas) -> None:
    rp = _g("load_test")["replay"]
    zone(c, 910, 580, 1310, 1030, "3. Replay 1 hour", "green")
    y = _para(c, 930, 620, f"{rp['totals']['orders']:,} orders, {rp['results'][0]['events']:,} events, "
                           f"first {rp['v1Minutes']} min as v1; one consumer per partition.", 360, 13, step=19)
    y += 10
    top = max(r["rebuildSec"] for r in rp["results"])
    for r in rp["results"]:
        name = f"{r['partitions']} by {r['keyBy']}"
        kind = "red" if r["keyBy"] == "restaurant" else ("green" if r["partitions"] > 1 else "amber")
        c.text(930, y, name, 13, bold=True)
        y += 22
        _bar(c, 930, y, 230 * r["rebuildSec"] / top, 22, kind, f"{r['rebuildSec']:g} s", 13)
        y += 36
    skew = rp["results"][-1]
    _para(c, 930, y, f"Same result every time. Keyed by restaurant, the busiest partition holds "
                     f"{skew['busiestPartitionPct']:g}% of the events, so 16 consumers are no faster than 4.",
          360, 13, step=19)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    a = cap["assumptions"]
    zone(c, 1330, 580, 1780, 1030, "4. Capacity (capacity.json)", "teal")
    y = _para(c, 1350, 620, f"{a['ordersPerDay'] // 1_000_000}.{a['ordersPerDay'] % 1_000_000 // 100_000}M orders/day, "
                            f"peak x{a['peakFactor']}, {a['eventsPerOrder']} events of {a['eventBytesOnWire']} B, "
                            f"replication {a['replication']}, payment {a['paymentMsPerEvent']} ms per event.",
              410, 13, step=19)
    y += 10
    for row in cap["at"]:
        c.text(1350, y, f"{row['multiplier']}x: {row['peakEventsPerSec']:,} events/s at peak", 14, bold=True)
        c.text(1350, y + 22, f"{row['partitionsPerTopic']:,} partitions/topic, {row['brokers']} brokers", 13,
               color=QUIET)
        c.text(1350, y + 42, f"{row['hotStorageGB']:,} GB hot, replay a day {row['replayOneDaySec']} s", 13,
               color=QUIET)
        y += 76
    _para(c, 1350, y + 4, f"Partitions per topic = payment consumers needed at peak with "
                          f"{a['consumerHeadroom']}x headroom, rounded up to a multiple of 8.", 410, 13, step=19)


def scaling() -> Canvas:
    c = Canvas(1110, "Running the event-driven platform at scale",
               "The virtual-clock load test, a lagging consumer catching up, a one hour replay and the capacity plan.")
    _load_panel(c)
    _catchup_panel(c)
    _replay_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "keeps up"), ("amber", "falls behind, recovers"), ("red", "fails or wastes"),
               ("purple", "simulation"), ("teal", "capacity")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
