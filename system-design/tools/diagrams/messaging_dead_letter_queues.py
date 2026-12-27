"""Diagrams of system-design/messaging/dead-letter-queues (Node.js 22).

architecture: the producer, the orders topic and its partitions, the processor that
              classifies every failure, the retry tiers, the hold table and parking lot,
              the rejected topic, the partitioned DLQ with its envelope, redrive jobs,
              the storm and downstream breakers, the fulfilment service and /metrics.
algorithms:   (1) seven orders, four kinds of failure, four routes; (2) head-of-line
              blocking, per-key order and the parking lot; (3) backoff with and without
              jitter after an outage; (4) a redrive at three rates.
scaling:      (1) the virtual-clock load test, six designs; (2) a DLQ storm with and
              without the storm breaker; (3) DLQ partitions keyed by order or by
              merchant; (4) the capacity plan at 1x, 10x and 100x.

Every number drawn is read from messaging/dead-letter-queues/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, ZONE_FILL, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "messaging/dead-letter-queues"


def _g(name):
    return golden(PATTERN, name + ".json")


def _lines(c, x, y, texts, size=16, step=23, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _bar(c, x, y, w, h, kind, label=None, size=14):
    """A horizontal bar with an optional value label to its right; returns the label's right edge."""
    w = max(w, 3)
    c.rect(x, y, x + w, y + h, 5, PAL[kind][1], PAL[kind][0], 1.6)
    if label is None:
        return x + w
    return c.text(x + w + 8, y + (h - 17) / 2, label, size, bold=True, color=PAL[kind][0])[2]


def _sec(ms):
    if ms >= 10_000:
        return f"{ms / 1000:,.0f} s"
    if ms >= 1_000:
        return f"{ms / 1000:.1f} s"
    return f"{ms:.0f} ms" if ms >= 10 else f"{ms:.1f} ms"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    red, purple, green = (PAL[k][0] for k in ("red", "purple", "green"))
    c = Canvas(1480, "Dead-letter queues: an order pipeline that survives production",
               "messaging/dead-letter-queues/ (Node.js 22, standard library). Classify every failure, route each kind "
               "its own way, keep per-key order, replay safely.")
    # left: who writes and who operates
    pr = box(c, 30, 200, 260, 310, "Producers", ["order service"], "gray", title_size=20, line_size=17)
    c.rect(30, 420, 260, 1330, 14, PAL["gray"][1], PAL["gray"][0], 2.5)
    for y, t in ((430, "HTTP API"), (612, "Operator calls"), (800, "Observe"), (1168, "Dead letters")):
        c.text_c(145, y + 12, t, 20 if y == 430 else 17, bold=True)
    for y, t in ((470, "POST /orders"), (496, "GET /orders/{id}"), (650, "/admin/consumers/"), (674, "pause, resume"),
                 (724, "all of /admin needs"), (748, "X-Admin-Token"), (840, "GET /health"), (866, "GET /metrics"),
                 (892, "one JSON log line"), (916, "per request"), (1210, "POST /admin/redrive"), (1234, "filter, fix, rate"),
                 (1284, "GET /dlq, /summary"), (1308, "/{id}, .../discard")):
        c.text_c(145, y, t, 16, color=QUIET)
    c.arrow([(pr.cx, pr.y1), (pr.cx, 420)])
    c.text(pr.cx + 12, 354, "POST /orders", 17, color=QUIET)

    zone(c, 345, 140, 600, 640, "orders topic", "blue", size=18)
    c.text(363, 176, "key = order id", 16, color=QUIET)
    for i in range(4):
        y0 = 214 + i * 72
        box(c, 365, y0, 580, y0 + 54, f"partition {i}" if i < 3 else "... partition 7", [], "blue", title_size=17)
    _lines(c, 365, 520, ["one worker per partition,", "one record at a time,", "in order"], 16, step=25, width=230)

    # the processor: the gate, the hold table and the classifier
    zone(c, 690, 140, 1405, 640, "Processor (pipeline.js)", "purple", size=18)
    ht = box(c, 712, 184, 985, 344, "Hold table, parking lot", ["outside the consumers: a key", "is held while its head retries",
                                                                 "or is dead-lettered; its later", "events wait, in order"],
             "amber", title_size=18, line_size=16)
    gt = box(c, 712, 384, 985, 620, "Gate before each record", ["admin pause", "storm breaker: bugs and",
                                                                  "transient dead letters only,", "a burst of poison never",
                                                                  "stops good data", "downstream breaker:",
                                                                  "over half the calls fail"],
             "red", title_size=18, line_size=16)
    pc = box(c, 1125, 184, 1385, 620, "Validate, call, classify", ["", "SchemaError:", "poison", "", "503, timeout:",
                                                                    "transient", "", "OUT_OF_STOCK:", "semantic", "",
                                                                    "TypeError:", "unknown (a bug)"],
             "purple", title_size=18, line_size=16)
    c.arrow([(260, 470), (345, 470)])
    c.text_c(302, 452, "publish", 17, color=QUIET)
    c.arrow([(600, 450), (gt.x0, 450)])
    c.text_c(645, 432, "read", 17, color=QUIET)
    c.arrow([(gt.x1, 430), (pc.x0, 430)])
    c.text_c(1055, 412, "if open", 17, color=QUIET)
    c.arrow([(pc.x0, 560), (gt.x1, 560)], color=purple, dash=True)
    c.text_c(1055, 542, "outcomes", 17, color=purple)
    c.arrow([(pc.x0, 230), (ht.x1, 230)], dash=True)
    c.text_c(1055, 212, "hold, park", 17, color=QUIET)
    c.arrow([(ht.x1, 310), (pc.x0, 310)])
    c.text_c(1055, 292, "release", 17, color=QUIET)

    # right: what the processor calls, writes and exposes
    ds = box(c, 1510, 184, 1770, 314, "Fulfilment service", ["a fake: 503, slow, no stock;", "idempotent by", "idempotency key"],
             "green", title_size=18, line_size=16)
    rj = box(c, 1510, 346, 1770, 470, "orders.rejected", ["business outcome, no retry:", "for the order service", "to read"],
             "teal", title_size=18, line_size=16)
    mt = box(c, 1510, 502, 1770, 620, "/metrics, JSON logs", ["DLQ depth, oldest age,", "redrive rate"], "gray",
             title_size=18, line_size=16)
    c.arrow([(pc.x1, 250), (ds.x0, 250)])
    c.text_c(1457, 232, "call", 17, color=QUIET)
    c.arrow([(pc.x1, 410), (rj.x0, 410)], dash=True)
    c.text_c(1457, 392, "semantic", 17, color=QUIET)
    c.arrow([(pc.x1, 560), (mt.x0, 560)], color=green, dash=True)
    c.text_c(1457, 542, "counts", 17, color=green)

    # retry tiers
    zone(c, 430, 740, 1405, 950, "Retry tiers: separate topics, read after not-before (5 s, 1 m, 10 m)", "amber", size=18)
    tiers = []
    for i, (name, delay) in enumerate([("orders.retry.5s", "+5 s"), ("orders.retry.1m", "+60 s"),
                                       ("orders.retry.10m", "+600 s")]):
        x0 = 450 + i * 340
        tiers.append(box(c, x0, 782, x0 + 255, 878, name, [delay, "same key, same partition"], "amber", title_size=18,
                         line_size=16))
    for a, b in zip(tiers, tiers[1:]):
        c.arrow([(a.x1, 838), (b.x0, 838)], dash=True)
        c.text_c((a.x1 + b.x0) / 2, 820, "fails", 17, color=QUIET)
    c.text(450, 896, "A failed record moves out after one attempt, so no partition waits for a retry delay. Later events", 16,
           color=QUIET)
    c.text(450, 920, "of its key park behind it, so per-key order holds. The same processor reads each tier.", 16, color=QUIET)
    c.arrow([(1200, pc.y1), (1200, 740)], dash=True)
    c.text(1188, 680, "transient: next tier", 17, color=QUIET, anchor="r")
    c.arrow([(930, 740), (930, gt.y1)])
    c.text(918, 700, "retry", 17, color=QUIET, anchor="r")

    # the DLQ and the redrive
    c.rect(345, 1040, 1405, 1330, 18, ZONE_FILL, red, 1.6)
    c.text(405, 1050, "orders.dlq (keyed like the source)", 18, bold=True, color=red)
    en = box(c, 965, 1080, 1385, 1310, "DLQ envelope", ["payload, headers", "(request id, idempotency key)",
                                                        "error kind, class, message, stack hash",
                                                        "attempt history: where, when, what",
                                                        "first / last failure",
                                                        "source partition + offset",
                                                        "status: open, replaying, replayed, discarded"],
             "red", title_size=18, line_size=16)
    rt = box(c, 365, 1080, 850, 1130, "orders.redrive (same headers)", [], "blue", title_size=18)
    rd = box(c, 365, 1175, 850, 1270, "Redrive job (group over orders.dlq)",
             ["filter (kind, class, stack hash, key), named fix,", "dry run, token bucket rate, dedupe by key"],
             "purple", title_size=18, line_size=16)
    c.arrow([(tiers[2].x1 - 65, tiers[2].y1), (tiers[2].x1 - 65, en.y0)], dash=True)
    c.text(tiers[2].x1 - 77, 988, "all tiers failed", 17, color=QUIET, anchor="r")
    c.arrow([(1345, pc.y1), (1345, 690), (1457, 690), (1457, 1190), (en.x1, 1190)], dash=True)
    c.text(1445, 976, "poison, bug:", 17, color=QUIET, anchor="r")
    c.text(1445, 1000, "at once", 17, color=QUIET, anchor="r")
    c.arrow([(en.x0, 1222), (rd.x1, 1222)])
    c.text_c(907, 1204, "entries", 17, color=QUIET)
    c.arrow([(607, rd.y0), (607, rt.y1)])
    c.text(619, 1142, "replay", 17, color=QUIET)
    c.arrow([(387, rt.y0), (387, 690), (800, 690), (800, gt.y1)])
    c.text_c(590, 708, "redriven records", 17, color=QUIET)

    # the operator's calls
    c.arrow([(260, 662), (740, 662), (740, gt.y1)], color=purple)
    c.text_c(302, 644, "pause", 17, color=purple)
    c.arrow([(260, 1222), (rd.x0, 1222)], color=purple)
    c.text_c(302, 1204, "start", 17, color=purple)
    c.arrow([(260, 1296), (en.x0, 1296)], color=purple)
    c.text_c(620, 1296, "inspect, discard", 17, color=purple, bg=WHITE)

    zone(c, 1510, 740, 1770, 1330, "Limits and alarms", "gray", size=18)
    c.arrow([(1640, mt.y1), (1640, 740)], color=green, dash=True)
    c.text(1652, 670, "alert on", 17, color=green)
    y = 790
    for title, *text in (("Storm alert", "DLQ ratio over 10 s above", "max(1%, 10x the learned", "baseline)."),
                         ("While paused", "messages wait in the log,", "not in the DLQ."),
                         ("Retention", "14 days, then expired", "(counted)."),
                         ("Size limit", "oldest open entry evicted:", "data loss, so alert on any", "eviction.")):
        y = _lines(c, 1526, y, [(title, QUIET, True), *text], 16, step=26, width=234) + 26
    c.arrow([(1510, 1270), (en.x1, 1270)], color=purple, dash=True)
    c.text_c(1457, 1252, "applies to", 17, color=purple)
    legend(c, [("blue", "topic"), ("purple", "processing, redrive"), ("amber", "retry, parking"), ("red", "DLQ, breakers"),
               ("teal", "business outcome"), ("green", "downstream"), ("gray", "producer, API, metrics"),
               ("arrow", "records"), ("dash", "on failure"), ("arrow-purple", "operator call"),
               ("dash-purple", "rule or signal"), ("dash-green", "counters and alerts")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
ROUTE_KIND = {"orders": "blue", "retry.5s": "amber", "retry.1m": "amber", "retry.10m": "amber", "parked": "amber",
              "released": "green"}
OUT_KIND = {"done": "green", "dlq": "red", "rejected": "teal", "parked": "amber"}


def _classification_panel(c: Canvas) -> None:
    g = _g("classification")
    zone(c, 20, 140, 890, 820, "1. Classify, then route (classification.json)", "purple")
    y = 186
    for o in g["orders"]:
        c.text(40, y, o["order"], 16, bold=True)
        c.text(200, y + 1, o["what"][:84] + ("..." if len(o["what"]) > 84 else ""), 14, color=QUIET)
        e = o["events"][0]
        x = 40
        y += 28
        for step in e["route"]:
            x = chip(c, x, y, step, ROUTE_KIND.get(step, "gray"), size=13, h=26, pad=7).x1 + 6
        label = e["outcome"] + (f" ({e['kind']})" if e["kind"] else "")
        x = chip(c, x + 8, y, label, OUT_KIND[e["outcome"]], size=13, h=26, pad=7, bold=True).x1 + 10
        rest = o["events"][1:]
        tail = "later events: " + ", ".join(r["outcome"] for r in rest)
        if e["atSec"]:
            tail = f"at {e['atSec']:g} s; " + tail
        c.text(x, y + 4, tail, 13, color=QUIET)
        y += 52
    _lines(c, 40, y + 2, ["Poison and bugs skip the retries; a business rule is an answer, not a failure; only transient "
                          "errors wait in the tiers."], 15, step=21, width=830)


def _ordering_panel(c: Canvas) -> None:
    g = _g("ordering")
    zone(c, 910, 140, 1780, 820, "2. Head-of-line blocking and per-key order (ordering.json)", "amber")
    y = _lines(c, 930, 180, [g["setup"] + "."], 14, step=20, width=830)
    y += 8
    c.text(930, y, "other orders behind A: p50", 15, bold=True)
    c.text(1360, y, "order A ends as", 15, bold=True)
    y += 30
    rows = g["rows"]
    mx = max(r["otherOrdersP50Ms"] for r in rows)
    for r in rows:
        c.text(930, y, r["strategy"], 15)
        kind = "red" if r["otherOrdersP50Ms"] > 1000 else "green"
        _bar(c, 930, y + 24, max(3, 360 * r["otherOrdersP50Ms"] / mx), 22, kind, _sec(r["otherOrdersP50Ms"]), 13)
        ok = r["orderAStatus"] == "SHIPPED"
        applied = " ".join(str(a["seq"]) for a in r["orderA"])
        chip(c, 1360, y + 20, r["orderAStatus"], "green" if ok else "red", size=13, h=26, pad=7, bold=True)
        c.text(1470, y + 24, f"applied {applied}" + (f", lost {r['lostParked']}" if r["lostParked"] else ""), 13, color=QUIET)
        y += 64
    hp = g["poisonAtHead"]
    _lines(c, 930, y + 4, [f"Poison at the head of a partition: retried in place, the good messages behind it wait "
                           f"{_sec(hp[0]['goodP50Ms'])} (p50); sent to the DLQ at once, {_sec(hp[1]['goodP50Ms'])}."],
           14, step=20, width=830)


def _backoff_panel(c: Canvas) -> None:
    g = _g("backoff")
    zone(c, 20, 840, 890, 1350, "3. Backoff and jitter after an outage (backoff.json)", "blue")
    y = _lines(c, 40, 880, [g["setup"] + "."], 14, step=20, width=830)
    y += 6
    c.text(40, y, "peak calls per 100 ms after recovery", 15, bold=True)
    c.text(520, y, "clients done, p50", 15, bold=True)
    y += 30
    rows = g["rows"]
    mxp = max(r["peakPer100msAfterRecovery"] for r in rows)
    mxd = max(r["p50DoneSec"] for r in rows)
    for r in rows:
        c.text(40, y, r["policy"], 15)
        kind = "red" if r["overloaded"] else "green"
        _bar(c, 40, y + 22, 300 * r["peakPer100msAfterRecovery"] / mxp, 20, kind, f"{r['peakPer100msAfterRecovery']:,}", 13)
        _bar(c, 520, y + 22, 220 * r["p50DoneSec"] / mxd, 20, kind, f"{r['p50DoneSec']:g} s", 13)
        y += 58
    _lines(c, 40, y + 2, ["Without jitter every client retries in the same 100 ms (capacity 50). Jitter spreads them: "
                          "fewer calls and nothing over capacity."], 14, step=20, width=830)


def _redrive_panel(c: Canvas) -> None:
    g = _g("redrive")
    zone(c, 910, 840, 1780, 1350, "4. Redrive 2,000 fixed poison orders at three rates (redrive.json)", "red")
    y = _lines(c, 930, 880, ["Live traffic 400 messages/s, downstream capacity 800 calls/s. Each replay also releases "
                             "the 2 events parked behind it."], 14, step=20, width=830)
    y += 6
    rows = g["rates"]
    mx = max(r["overloaded503"] for r in rows) or 1
    for r in rows:
        rate = "unlimited" if r["rate"] == "unlimited" else f"{r['rate']} replays/s"
        c.text(930, y, rate, 16, bold=True)
        y += 26
        _bar(c, 930, y, 300 * r["overloaded503"] / mx, 20, "red" if r["overloaded503"] else "green", f"{r['overloaded503']:,} x 503", 13)
        c.text(1400, y + 1, f"back in the DLQ {r['failedAgain']:,}", 14, color=PAL["red"][0] if r["failedAgain"] else QUIET)
        y += 28
        c.text(930, y, f"live traffic: {r['liveSentToRetry']:,} sent to retry, p99 {_sec(r['liveP99Ms'])}, "
                       f"{r['liveDeadLettered']} dead-lettered", 14, color=QUIET)
        y += 34
    d = g["dedupe"]
    _lines(c, 930, y, [f"Dedupe: a worker crash replayed {d['workerCrash']['replayedAgain']} entries twice; the idempotency "
                       f"key absorbed all {d['workerCrash']['duplicatesAbsorbed']}. Without idempotency, replaying "
                       f"{d['ambiguousTimeouts'][1]['replayed']} timed-out shipments shipped "
                       f"{d['ambiguousTimeouts'][1]['doubleShipments']} twice."], 14, step=20, width=830)


def algorithms() -> Canvas:
    c = Canvas(1440, "Dead-letter queues: classify, retry, keep order, replay",
               "Every number is read from messaging/dead-letter-queues/tests/regression/golden/ (virtual clock, fixed "
               "seeds).")
    _classification_panel(c)
    _ordering_panel(c)
    _backoff_panel(c)
    _redrive_panel(c)
    legend(c, [("blue", "main topic"), ("amber", "retry tier / parked"), ("green", "done / healthy"), ("red", "DLQ / overload"),
               ("teal", "rejected"), ("purple", "classification")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
SHORT = {
    "naive: retry everything in place": "naive, in place",
    "classified, transient retried in place": "classified, in place",
    "retry topics, no parking lot": "retry topics, no parking",
    "retry topics + parking lot": "retry topics + parking",
    "retry topics + parking lot + downstream breaker": "+ downstream breaker",
    "retry topics + parking lot, 4 partitions": "+ parking, 4 partitions",
}


def _load_panel(c: Canvas) -> None:
    g = _g("load_test")
    w = g["workload"]
    rows = g["results"]
    zone(c, 20, 140, 1780, 610, "1. Load test on a virtual clock, six designs (load_test.json)", "blue")
    _lines(c, 40, 178, [f"{round(w['ordersPerSec'] * 3)} messages/s for {w['durationSec']} s on {w['partitions']} partitions; "
                        f"downstream down {w['fullOutage']['fromSec']}-{w['fullOutage']['toSec']} s, {w['poisonBurst']['orders']} "
                        f"poison orders at {w['poisonBurst']['atSec']} s, warehouse {w['warehouseOutage']['warehouse']} down "
                        f"{w['warehouseOutage']['fromSec']}-{w['warehouseOutage']['toSec']} s, 0.2% slow calls, "
                        "0.5% out of stock."], 15, width=1700)
    cols = [(40, "design"), (330, "end-to-end p50"), (720, "max consumer lag (messages)"), (1110, "events out of order"),
            (1450, "DLQ / retries")]
    for x, h in cols:
        c.text(x, 222, h, 15, bold=True)
    mx50 = max(r["p50Ms"] for r in rows)
    mxl = max(r["maxLag"] for r in rows)
    mxo = max(r["outOfOrder"] for r in rows) or 1
    y = 256
    for r in rows:
        c.text(40, y + 2, SHORT[r["config"]], 15)
        _bar(c, 330, y, max(3, 280 * r["p50Ms"] / mx50), 22, "red" if r["p50Ms"] > 1000 else "green", _sec(r["p50Ms"]), 13)
        _bar(c, 720, y, max(3, 280 * r["maxLag"] / mxl), 22, "red" if r["maxLag"] > 5000 else "green", f"{r['maxLag']:,}", 13)
        _bar(c, 1110, y, max(3, 220 * r["outOfOrder"] / mxo), 22, "red" if r["outOfOrder"] else "green", f"{r['outOfOrder']:,}", 13)
        t = r["retries"]
        retries = f"in place {t['inPlace']:,}" if t["inPlace"] else f"{t['5s']:,} / {t['1m']:,} / {t['10m']:,}"
        c.text(1450, y + 2, f"{r['dlq']:,}  |  {retries}", 14, mono=True)
        y += 40
    park = [r for r in rows if r["config"] == "retry topics + parking lot"][0]
    _lines(c, 40, y + 8, ["In place, one failing key stalls its partition: p50 in tens of seconds. Retry topics keep the p50 "
                          f"near {_sec(park['p50Ms'])} but without a parking lot later events overtake their retried head. "
                          f"The price of order: a p99 of {_sec(park['p99Ms'])} for the keys behind the 10 minute tier, and "
                          f"up to {park['maxParked']:,} parked events. The downstream breaker stops retrying into a full "
                          "outage (fewer retries, a short pause instead)."], 15, width=1700)


def _storm_panel(c: Canvas) -> None:
    g = _g("storm")
    zone(c, 20, 630, 1180, 1190, "2. DLQ storm: a bad deploy makes 40% of messages throw (storm.json)", "red")
    _lines(c, 40, 668, [g["setup"] + "."], 14, step=20, width=1120)
    a, b = g["runs"]
    tl_a = {p["t"]: p for p in a["timeline"]}
    tl_b = {p["t"]: p for p in b["timeline"]}
    ts = [t for t in sorted(tl_a) if t >= 115]
    x0, y_base = 120, 900
    c.text(40, 730, "dead letters per 5 s", 15, bold=True)
    c.text(640, 730, "consumer lag (messages)", 15, bold=True)
    mx = max(p["deadLettered5s"] for p in a["timeline"]) or 1
    mxl = max(p["mainLag"] for p in b["timeline"]) or 1
    step = 26
    for i, t in enumerate(ts):
        x = x0 + i * step
        ha = 140 * tl_a[t]["deadLettered5s"] / mx
        hb = 140 * tl_b[t]["deadLettered5s"] / mx
        c.rect(x, y_base - ha, x + 10, y_base, 2, PAL["red"][1], PAL["red"][0], 1.2)
        c.rect(x + 11, y_base - max(hb, 1), x + 21, y_base, 2, PAL["green"][1], PAL["green"][0], 1.2)
        hl = 140 * tl_b[t]["mainLag"] / mxl
        c.rect(600 + i * step, y_base - max(hl, 1), 600 + i * step + 18, y_base, 2, PAL["amber"][1], PAL["amber"][0], 1.2)
    c.line([(x0 - 6, y_base), (x0 + len(ts) * step, y_base)], QUIET, 1.5)
    c.line([(594, y_base), (600 + len(ts) * step, y_base)], QUIET, 1.5)
    c.text(x0 - 6, y_base + 6, f"{ts[0]} s", 13, color=QUIET)
    c.text(x0 + (len(ts) - 3) * step, y_base + 6, f"{ts[-1]} s", 13, color=QUIET)
    c.text(594, y_base + 6, f"{ts[0]} s", 13, color=QUIET)
    c.text(600 + (len(ts) - 3) * step, y_base + 6, f"{ts[-1]} s", 13, color=QUIET)
    c.text(40, 760, f"max {mx:,}", 13, color=QUIET)
    c.text(1040, 760, f"max {mxl:,}", 13, color=QUIET)
    y = y_base + 40
    for run, kind in [(a, "red"), (b, "green")]:
        chip(c, 40, y, run["run"], kind, size=14, h=28, pad=8, bold=True)
        c.text(270, y + 5, f"DLQ added {run['dlqAdded']:,}, evicted {run['evicted']:,}, parked at end {run['parkedAtEnd']:,}, "
                           f"p99 {_sec(run['p99Ms'])}", 14)
        y += 38
    br = " -> ".join(f"{t['to'].replace('_', '-')} {t['atSec']:g} s" for t in b["breaker"])
    _lines(c, 40, y + 4, [f"Alert {a['alertAfterSec']:g} s after the deploy (DLQ ratio above {a['alertLimit']:g}, baseline "
                          f"{a['baselineBeforeDeploy']:g}). Breaker: {br}. The messages wait in the log (lag, amber) instead "
                          "of filling the DLQ; the same TypeError has one stack hash, so one redrive replays them all."],
           14, step=20, width=1120)


def _partition_panel(c: Canvas) -> None:
    g = _g("storm")["partitions"]
    zone(c, 1200, 630, 1780, 1190, "3. DLQ partitions: choice of key", "teal")
    _lines(c, 1220, 668, ["The DLQ topic has 8 partitions so a big redrive can use 8 workers. Keyed like the source "
                          "(order id) it spreads evenly; keyed by merchant (Zipf) one partition holds the hot merchant."],
           14, step=20, width=540)
    y = 760
    for label, counts, ratio, kind in [("keyed by order", g["keyedByOrder"], g["keyedByOrderMaxOverMean"], "teal"),
                                       ("keyed by merchant", g["keyedByMerchant"], g["keyedByMerchantMaxOverMean"], "amber")]:
        c.text(1220, y, f"{label}: max/mean {ratio:g}", 15, bold=True)
        y += 28
        mx = max(g["keyedByMerchant"])
        for i, n in enumerate(counts):
            h = 110 * n / mx
            c.rect(1230 + i * 62, y + 110 - max(h, 1), 1270 + i * 62, y + 110, 3, PAL[kind][1], PAL[kind][0], 1.4)
            c.text(1250 + i * 62, y + 116, f"{n:,}", 12, anchor="m", color=QUIET)
        y += 150


def _capacity_panel(c: Canvas) -> None:
    g = _g("capacity")
    a = g["assumptions"]
    zone(c, 20, 1210, 1780, 1560, "4. Capacity plan (capacity.json)", "gray")
    _lines(c, 40, 1248, [f"Assumptions: {a['processMsPerMessage']} ms per message, {a['consumerUtilisation'] * 100:g}% target "
                         f"utilisation, peak {a['peakFactor']}x average, {a['transientRate'] * 100:g}% transient failures, "
                         f"{a['dlqRate'] * 100:g}% dead-lettered, {a['envelopeBytes']:,} byte envelope x {a['replication']} "
                         f"replicas, DLQ kept {a['dlqRetentionDays']} days, a storm of {a['stormFailRate'] * 100:g}% for "
                         f"{a['stormMinutesWithoutBreaker']} minutes without a breaker or {a['stormSecondsWithBreaker']} s "
                         "with one."], 14, step=20, width=1700)
    heads = [(40, "scale"), (160, "peak msg/s"), (330, "partitions"), (480, "instances"), (630, "tiers msg/s"),
             (830, "DLQ/day"), (990, "DLQ kept"), (1140, "storm, no breaker"), (1360, "with breaker"), (1560, "safe redrive/s")]
    y = 1312
    for x, h in heads:
        c.text(x, y, h, 15, bold=True)
    for r in g["at"]:
        y += 34
        vals = [f"{r['multiplier']}x", f"{r['peakPerSec']:,}", f"{r['partitions']:,}", f"{r['consumerInstances']:,}",
                "/".join(f"{v:,}" for v in r["tierPerSec"]), f"{r['dlqPerDay']:,}", f"{r['dlqStorageGB']:g} GB",
                f"{r['stormEntriesNoBreaker']:,}", f"{r['stormEntriesBreaker']:,}", f"{r['safeRedrivePerSec']:,}"]
        for (x, _), v in zip(heads, vals):
            c.text(x, y, v, 15, mono=True)
    _lines(c, 40, y + 44, ["The plan grows linearly; what changes at 10x and 100x is operational: a storm without a breaker "
                           "writes 60x the entries, and a redrive that is safe at 1x must be rate-limited per partition "
                           "and per downstream at 100x."], 14, step=20, width=1700)


def scaling() -> Canvas:
    c = Canvas(1650, "Dead-letter queues at scale: designs, storms, partitions, capacity",
               "Virtual-clock simulations that drive the real pipeline; numbers read from "
               "messaging/dead-letter-queues/tests/regression/golden/.")
    _load_panel(c)
    _storm_panel(c)
    _partition_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "healthy / with breaker"), ("red", "slow, overloaded, out of order"), ("amber", "lag / hot partition"),
               ("teal", "even partitions"), ("blue", "load test"), ("gray", "capacity")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
