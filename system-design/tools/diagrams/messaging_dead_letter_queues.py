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

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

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
    c = Canvas(1180, "Dead-letter queues: an order pipeline that survives production",
               "messaging/dead-letter-queues/ (Node.js 22, standard library). Classify every failure, route each kind "
               "its own way, keep per-key order, replay safely.")
    pr = box(c, 30, 170, 300, 300, "Producers", ["order service,", "POST /orders"], "gray", title_size=20, line_size=16)
    zone(c, 330, 140, 700, 520, "orders topic (key = order id)", "blue", size=17)
    for i in range(4):
        y0 = 185 + i * 62
        box(c, 355, y0, 675, y0 + 50, f"partition {i}" if i < 3 else "... partition 7", [], "blue", title_size=16)
    c.text(355, 440, "one worker per partition,", 15, color=QUIET)
    c.text(355, 463, "one record at a time, in order", 15, color=QUIET)

    zone(c, 730, 140, 1290, 520, "Processor (pipeline.js)", "purple", size=17)
    pc = box(c, 755, 185, 1265, 300, "validate, call, classify the error", ["SchemaError: poison  |  503, timeout: transient",
                                                                          "OUT_OF_STOCK: semantic  |  TypeError: unknown"],
             "purple", title_size=18, line_size=15)
    ht = box(c, 755, 320, 1265, 420, "Hold table + parking lot (in the broker)",
             ["key held while its head retries or is dead-lettered;", "later events of that key wait, released in order"],
             "amber", title_size=17, line_size=15)
    gt = box(c, 755, 440, 1265, 505, "Gate: admin pause, storm breaker, downstream breaker", [], "red", title_size=15)

    ds = box(c, 1330, 170, 1770, 300, "Fulfilment service (fake)", ["idempotent by idempotency key;", "503 / slow / out of stock"],
             "green", title_size=18, line_size=15)
    rj = box(c, 1330, 330, 1770, 430, "orders.rejected", ["business outcome: no retry,", "the order service is told"],
             "teal", title_size=18, line_size=15)
    mt = box(c, 1330, 450, 1770, 540, "GET /metrics, JSON logs", ["DLQ depth, oldest age, redrive rate"], "green",
             title_size=17, line_size=15)

    zone(c, 30, 560, 1290, 760, "Retry tiers: separate topics, consumed after not-before (5 s, 1 m, 10 m)", "amber", size=17)
    tiers = []
    for i, (name, delay) in enumerate([("orders.retry.5s", "+5 s"), ("orders.retry.1m", "+60 s"), ("orders.retry.10m", "+600 s")]):
        x0 = 60 + i * 300
        tiers.append(box(c, x0, 610, x0 + 260, 720, name, [delay, "same key, same partition"], "amber", title_size=17, line_size=15))
    c.text(975, 606, "A failed record moves out at once:", 15, color=QUIET)
    c.text(975, 628, "the partition is never blocked.", 15, color=QUIET)
    c.text(975, 656, "Its later events park behind it,", 15, color=QUIET)
    c.text(975, 678, "so per-key order holds. Each tier", 15, color=QUIET)
    c.text(975, 700, "is read by the same processor.", 15, color=QUIET)

    zone(c, 30, 790, 1290, 1090, "orders.dlq (keyed like the source)", "red", size=17)
    en = box(c, 60, 840, 640, 1060, "DLQ envelope", ["payload, headers (request id, idempotency key)",
                                                    "error kind, class, message, stack hash",
                                                    "attempt history: where, when, what",
                                                    "first / last failure, source partition + offset",
                                                    "status: open, replaying, replayed, discarded"],
             "red", title_size=18, line_size=15)
    rd = box(c, 680, 840, 1260, 960, "Redrive job (consumer group over orders.dlq)",
             ["filter (kind, class, stack hash, key), named fix,", "dry run, token bucket rate, dedupe by key"],
             "purple", title_size=16, line_size=15)
    rt = box(c, 680, 985, 1260, 1060, "orders.redrive -> processor (same headers)", [], "purple", title_size=16)
    zone(c, 1330, 570, 1770, 900, "Limits and alarms", "gray", size=17)
    _lines(c, 1355, 615, ["Retention: 14 days, then expired (counted).", "Size limit: oldest open entry evicted (data "
                          "loss: alert on any eviction).", "Storm alert: DLQ ratio over 10 s above max(1%, 10x the learned "
                          "baseline).", "Storm breaker: counts bugs and transient dead letters only, so a burst of poison "
                          "never stops good data. Paused messages wait in the log.", "Downstream breaker: pauses when half "
                          "the calls fail."], 15, step=22, width=390)
    box(c, 1330, 930, 1770, 1090, "Admin API (X-Admin-Token)", ["GET /dlq, /dlq/summary, /dlq/{id}", "POST /admin/redrive, .../discard",
                                                             "POST /admin/consumers/pause"], "gray", title_size=17, line_size=15)

    c.arrow([(pr.x1, 235), (355, 235)], "publish", at=(320, 214), label_size=15)
    c.arrow([(675, 210), (pc.x0, 210)])
    c.arrow([(pc.x1, 235), (ds.x0, 235)], "call", at=(1298, 214), label_size=15)
    c.arrow([(pc.x1, 280), (1300, 280), (1300, 380), (rj.x0, 380)], dash=True)
    c.arrow([(745, 520), (745, 540), (40, 540), (40, 665), (tiers[0].x0, 665)], dash=True)
    c.text_c(420, 540, "transient: next tier", 15, color=PAL["amber"][0], bg=WHITE)
    for a, b in zip(tiers, tiers[1:]):
        c.arrow([(a.x1, 665), (b.x0, 665)])
    c.arrow([(tiers[2].cx, tiers[2].y1), (tiers[2].cx, 775), (500, 775), (500, en.y0)], dash=True)
    c.text_c(645, 775, "tiers exhausted: DLQ", 15, color=PAL["red"][0], bg=WHITE)
    c.text(520, 809, "poison and bugs come here at once, without a retry", 15, color=PAL["red"][0])
    c.arrow([(en.x1, 900), (rd.x0, 900)])
    c.arrow([(rd.cx, rd.y1), (rd.cx, rt.y0)])
    c.arrow([(rt.x1, 1022), (1300, 1022), (1300, 470), (gt.x1, 470)])
    legend(c, [("blue", "log"), ("purple", "processing / redrive"), ("amber", "retry, parking"), ("red", "DLQ, breakers"),
               ("teal", "business outcome"), ("green", "downstream, metrics"), ("arrow", "flow"), ("dash", "on failure")])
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
