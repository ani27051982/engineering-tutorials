"""Diagrams of system-design/patterns/transactional-outbox (Java 21).

architecture: client, HTTP API and order service writing the order row and the outbox row in one
              transaction; the write-ahead log; polling relays with partition leases or a
              log-tailing (CDC) relay; the broker; the inbox consumer; cleanup and /metrics.
algorithms:   (1) dual write against the outbox at each crash point; (2) polling relays with
              SKIP LOCKED, claim leases and a takeover; (3) log tailing in commit order, the
              stored position and the cursor-poller bug; (4) the inbox consumer.
scaling:      (1) the virtual-clock load test (relay count, polling interval, CDC, faults);
              (2) partitions owned by relays, a crash and a join, and key skew; (3) broker
              down, poison and lost acks; (4) what grows (sent rows, pinned log).

Every number drawn is read from patterns/transactional-outbox/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "patterns/transactional-outbox"

LIGHT = (203, 208, 216)
RELAY_KIND = {"relay-1": "blue", "relay-2": "amber", "relay-3": "green", "relay-4": "purple"}


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _crash(s: str) -> str:
    return s.replace("simulated crash: ", "")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    dw = golden(PATTERN, "dual_write.json")
    pc = golden(PATTERN, "partitions_and_cleanup.json")
    lt = golden(PATTERN, "load_test.json")
    c = Canvas(1475, "Transactional outbox: the event commits with the order, a relay publishes it",
               "patterns/transactional-outbox/ (Java 21). POST /orders writes the order row and the outbox row in "
               "one transaction; relays publish; the consumer dedupes.")
    red = PAL["red"][0]
    cl = box(c, 20, 135, 290, 220, "Client", ["orderId: idempotency key"], "gray", title_size=20, line_size=17)
    mt = box(c, 20, 245, 290, 350, "GET /metrics", ["pending per partition, oldest", "pending age, publish lag"], "gray",
             title_size=20, line_size=16)
    api = box(c, 380, 135, 690, 350, "HTTP API", ["POST /orders, /status", "GET /outbox/stats",
                                                  "X-Request-Id, JSON logs"], "blue", title_size=20, line_size=17)
    svc = box(c, 770, 135, 1080, 350, "Order service", ["validate, replay or 409", "back-pressure: 503",
                                                        "with Retry-After"], "blue", title_size=20, line_size=17)
    cj = box(c, 1310, 205, 1780, 350, "Cleanup job", ["every 1 s: delete sent rows past retention;",
                                                      "every 10th run a checkpoint trims the log"], "amber",
             title_size=20, line_size=17)
    c.arrow([(cl.x1, cl.cy), (api.x0, cl.cy)])
    c.arrow([(api.x0, mt.cy), (mt.x1, mt.cy)])
    c.text_c(335, mt.cy - 18, "serves", 16, color=QUIET)
    c.arrow([(api.x1, svc.cy), (svc.x0, svc.cy)])

    zone(c, 20, 425, 1010, 940, "Outbox database", "green")
    od = box(c, 45, 470, 420, 590, "orders", ["status, amount, version"], "green", title_size=20, line_size=17)
    ob = box(c, 640, 470, 985, 590, "outbox", ["id, partition, aggregate, seq", "PENDING or SENT,",
                                               "claim token + lease"], "green", title_size=20, line_size=17)
    rp = box(c, 640, 615, 985, 710, "relay_partitions", ["owner, lease, epoch", "relay_members: heartbeat every 1 s"], "green",
             title_size=19, line_size=16)
    dl = box(c, 640, 735, 985, 805, "outbox_dlq", ["a marker event keeps the order"], "red", title_size=19,
             line_size=16)
    log = dw["outboxCrashAfterCommitRecord"]["log"]
    wal = box(c, 45, 675, 560, 915, "Write-ahead log (one POST /orders)", log, "teal", title_size=19, line_size=17,
              mono=True)
    c.arrow([(850, svc.y1), (850, ob.y0)])
    c.arrow([(850, 388), (330, 388), (330, od.y0)])
    c.text(342, 396, "one transaction writes the order row and the event", 17, color=QUIET)
    c.arrow([(cj.x0 + 60, cj.y1), (cj.x0 + 60, 388), (950, 388), (950, ob.y0)], dash=True)
    c.arrow([(230, od.y1), (230, wal.y0)])
    c.text(242, 622, "commit", 17, color=QUIET)
    c.arrow([(ob.x0, 560), (500, 560), (500, wal.y0)])
    c.text(488, 622, "commit", 17, color=QUIET, anchor="r")

    zone(c, 1115, 425, 1440, 940, "Relays: one mode at a time", "blue")
    three = pc["threeRelays"]
    rl = [f"{r}: {v[0]}-{v[-1]}" for r, v in three.items()]
    pr = box(c, 1135, 470, 1420, 805, "Polling relays", ["each owns partitions:", *rl, "",
                                                         "claim with SKIP LOCKED,", "publish, then mark SENT"],
             "blue", title_size=20, line_size=17)
    cdc = box(c, 1135, 830, 1420, 925, "Log-tailing relay", ["commit order, no table scans;", "a slot stores its position"],
              "teal", title_size=19, line_size=16)
    c.arrow([(pr.x0, ob.cy), (ob.x1, ob.cy)], both=True)
    c.text_c(1062, ob.cy - 18, "claim", 17, color=QUIET)
    c.text_c(1062, ob.cy + 18, "mark SENT", 16, color=QUIET)
    c.arrow([(pr.x0, rp.cy), (rp.x1, rp.cy)], dash=True)
    c.text_c(1062, rp.cy - 18, "heartbeat", 17, color=QUIET)
    c.arrow([(pr.x0, 762), (dl.x1, 762)], color=red)
    c.text_c(1062, 744, "refused", 17, color=red)
    c.arrow([(cdc.x0, 848), (900, 848), (900, dl.y1)], color=red)
    c.arrow([(wal.x1, 890), (cdc.x0, 890)])
    c.text_c(780, 872, "tail the log", 17, color=QUIET)

    br = box(c, 1545, 425, 1780, 940, "Broker", ["16 partitions", "", "key = aggregate id:", "the events of one",
                                                 "order stay in order", "", "at-least-once:", "a lost ack means",
                                                 "a duplicate", "", "too large: refused"], "gray", title_size=20,
             line_size=17)
    for r in (pr, cdc):
        c.arrow([(r.x1, r.cy), (br.x0, r.cy)])
        c.text_c(1493, r.cy - 18, "publish", 17, color=QUIET)

    Y = 1015
    zone(c, 20, Y, 1780, Y + 300, "Consumer (shipping): the inbox makes the effect exactly once", "purple")
    ib = box(c, 1490, Y + 50, 1755, Y + 150, "1. inbox", ["event id, seen at", "seen before: skip it"], "purple",
             title_size=19, line_size=17)
    ps = box(c, 1090, Y + 50, 1380, Y + 150, "2. positions", ["last applied seq per", "aggregate; is this the next?"],
             "purple", title_size=19, line_size=17)
    ov = box(c, 660, Y + 50, 950, Y + 150, "3. order_view", ["the effect: one row", "per order"], "purple",
             title_size=19, line_size=17)
    pk = box(c, 1090, Y + 205, 1380, Y + 280, "parked", ["arrived early, waits for seq - 1"], "purple", title_size=19,
             line_size=16)
    cd = box(c, 660, Y + 205, 950, Y + 280, "consumer_dlq", ["messages it cannot apply"], "red", title_size=19,
             line_size=16)
    c.arrow([(1640, br.y1), (1640, ib.y0)])
    c.text(1628, 968, "poll", 17, color=QUIET, anchor="r")
    c.arrow([(ib.x0, ib.cy), (ps.x1, ib.cy)])
    c.text_c(1435, ib.cy - 18, "new", 17, color=QUIET)
    c.arrow([(ps.x0, Y + 85), (ov.x1, Y + 85)])
    c.text_c(1020, Y + 67, "next seq", 17, color=QUIET)
    c.arrow([(ps.cx, ps.y1), (ps.cx, pk.y0)])
    c.text(ps.cx + 12, Y + 167, "too early", 17, color=QUIET)
    c.arrow([(pk.x0, pk.cy), (1020, pk.cy), (1020, Y + 125), (ov.x1, Y + 125)])
    c.text_c(1019, Y + 262, "gap filled", 17, color=QUIET)
    c.arrow([(ov.cx, ov.y1), (ov.cx, cd.y0)], color=red)
    c.text(ov.cx + 12, Y + 167, "3 failed tries", 17, color=red)
    y = _lines(c, 45, Y + 60, [("Effect, inbox row and position commit in one transaction of the consumer's own "
                                "database.", INK, False)], size=17, step=25, width=560)
    _lines(c, 45, y + 14, ["Offsets commit after the batch: a crash replays it and the inbox skips what was applied."],
           size=17, step=25, width=560)

    worst = lt["results"]
    lost = sum(r["lostEvents"] for r in worst)
    dup = sum(r["duplicatesApplied"] for r in worst)
    ooo = sum(r["outOfOrder"] for r in worst)
    pubdup = sum(r["duplicatesPublished"] for r in worst)
    c.text(40, Y + 318, f"Load test, all {len(worst)} configurations: {pubdup} duplicates published, {dup} applied "
                        f"twice, {lost} lost, {ooo} out of order per key.", 18, bold=True, color=INK)
    legend(c, [("blue", "service, relay"), ("green", "database"), ("teal", "log, CDC"),
               ("purple", "consumer"), ("amber", "background job"), ("red", "dead letters"),
               ("gray", "client, broker, metrics"), ("arrow", "call, event"), ("dash", "periodic"),
               ("arrow-red", "given up")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _dual_write(c, dw):
    zone(c, 20, 140, 890, 730, "1. Dual write against the outbox (dual_write.json)", "red")
    rows = [
        ("Commit, then publish", dw["dualWriteCommitThenPublish"], "red"),
        ("Publish, then commit", dw["dualWritePublishThenCommit"], "red"),
        ("Outbox, crash before COMMIT", dw["outboxCrashBeforeCommitRecord"], "green"),
        ("Outbox, crash after COMMIT", dw["outboxCrashAfterCommitRecord"], "green"),
    ]
    y = 185
    for title, r, kind in rows:
        chip(c, 40, y, title, kind, size=16, h=32, pad=10, bold=True)
        c.text(40, y + 42, "crash: " + _crash(r["crash"]), 15, color=QUIET)
        order = "yes" if r["orderInDatabase"] else "no"
        res = r.get("anomaly") or r.get("result")
        c.text(40, y + 68, f"order in database: {order}, messages on broker: {r['messagesOnBroker']}", 15,
               color=INK)
        c.text(40, y + 92, res, 15, bold=True, color=PAL[kind][0])
        y += 124
    a = dw["outboxCrashAfterCommitRecord"]
    c.text(40, 692, f"Recovery replayed {a['transactionsReplayed']} transaction; the relay marked "
                    f"{a['relayMarkedSent']} sent; the consumer applied {a['consumerApplied']}.", 15, color=QUIET)


def _polling(c, pr):
    zone(c, 910, 140, 1780, 730, "2. Polling relays: SKIP LOCKED, leases, takeover (polling_relays.json)",
         "blue")
    steps = pr["steps"]
    y = 182
    c.text(930, y, "outbox: " + ", ".join(" ".join(s.split(" ")[:2]) for s in steps[0]["outbox"]),
           14, color=QUIET, mono=True)
    y += 34
    for s in steps[1:-1]:
        title = s["step"]
        if "claimed" in s:
            res = "claims " + (", ".join(x.split(" ")[0] for x in s["claimed"]) or "nothing")
        elif "markedSent" in s:
            res = f"marks {s['markedSent']} sent"
        elif "polls" in s:
            res = "; ".join("claims " + ", ".join(x.split(" ")[0] for x in p["claimed"]) for p in s["polls"])
        else:
            res = "crash before marking sent"
        kind = "red" if "crash" in s else "amber" if "polls" in s else "blue"
        for part in wrap(title, 15, 820, True):
            c.text(930, y, part, 15, bold=True, color=INK)
            y += 21
        c.text(950, y, res, 15, color=PAL[kind][0])
        y += 23
        if "why" in s:
            for part in wrap(s["why"], 14, 800):
                c.text(950, y, part, 14, color=QUIET)
                y += 20
        y += 8
    last = steps[-1]
    y += 4
    x = 930
    for m in last["broker"]:
        ev, _, who = m.split(" ")[0], m.split(" ")[1], m.split(" ")[-1]
        dup = sum(1 for o in last["broker"] if o.split(" ")[0] == ev) > 1
        b = chip(c, x, y, f"{ev} {who.replace('relay-', '')}", "amber" if dup else "gray", size=13, h=26, pad=6,
                 mono=True)
        x = b.x1 + 6
    y += 36
    inbox, naive = last["inbox"], last["naive"]
    c.text(930, y, f"{last['brokerDuplicates']} duplicates on the broker. Inbox: applied {inbox['applied']}, "
                   f"skipped {inbox['duplicatesSkipped']}, applied twice {inbox['duplicateApplies']}.", 15,
           bold=True, color=PAL["green"][0])
    c.text(930, y + 24, f"A consumer without an inbox applied {naive['applied']}, "
                        f"{naive['duplicateApplies']} of them twice.", 15, bold=True, color=PAL["red"][0])


def _log_tailing(c, lt):
    zone(c, 20, 750, 890, 1208, "3. Log tailing in commit order (log_tailing.json)", "teal")
    log = lt["logOfTwoWrites"]
    half = (len(log) + 1) // 2
    for i, s in enumerate(log):
        col, row = i // half, i % half
        c.text(40 + col * 420, 795 + row * 24, s, 14, mono=True,
               color=PAL["teal"][0] if "COMMIT" in s else INK)
    fs = lt["firstStep"]
    cr = lt["crashBeforeStoringPosition"]
    cp = lt["cursorPollerBug"]
    sp = lt["slotPinsTheLog"]
    _lines(c, 40, 930, [
        (f"Insert and delete in one transaction: the table holds {lt['outboxRowsInTable']} rows, the log still "
         f"carries both events. One read: {fs['recordsRead']} records, {fs['eventsPublished']} events, "
         f"position stored at {fs['slotPosition']}.", INK, False),
        (f"Crash after publishing {cr['publishedBeforeCrash']}, before storing the position: the restart "
         f"republished {cr['republishedAfterRestart']}; the consumer applied {cr['consumerApplied']} and "
         f"skipped {cr['consumerDuplicatesSkipped']}.", QUIET, False),
        (f"Cursor poller (WHERE id > cursor): commits in order {', '.join(cp['commitOrder'])}, published only "
         f"{', '.join(cp['cursorPollerPublished'])}; evt-1 is skipped forever.", PAL["red"][0], True),
        (f"A status scan claims {', '.join(x.split(' ')[0] for x in cp['statusScanClaims'])}; the log reader "
         "sees commit order, so neither loses evt-1.", PAL["green"][0], False),
        (f"Log kept after a checkpoint: {sp['walRecordsAfterCheckpointWhileCaughtUp']} records while the reader "
         f"keeps up, {sp['walRecordsAfterCheckpointWithReaderDown']:,} with it down, "
         f"{sp['walRecordsAfterReaderCaughtUp']} after it catches up.", PAL["amber"][0], True),
    ], size=15, step=22, width=830)


def _consumer(c, fl, pr):
    zone(c, 910, 750, 1780, 1208, "4. Inbox consumer: dedupe and per-aggregate order (failures.json)", "purple")
    steps = [("event id in the inbox?", "skip: duplicate", "gray"),
             ("seq <= last applied?", "skip: duplicate (inbox row cleaned up)", "gray"),
             ("seq > last applied + 1?", "park until the predecessor arrives", "amber"),
             ("otherwise", "apply effect + inbox row + position, then drain parked", "green")]
    y = 795
    for i, (q, a, kind) in enumerate(steps):
        b = chip(c, 930, y, q, "purple", size=15, h=32, pad=10, bold=True)
        c.arrow([(b.x1, b.cy), (1220, b.cy)])
        chip(c, 1220, y, a, kind, size=15, h=32, pad=10)
        if i + 1 < len(steps):
            c.text((b.x1 + 1220) / 2 - 4, y - 5, "yes", 14, color=QUIET, anchor="m")
            c.arrow([(950, b.y1), (950, y + 56)])
            c.text(962, b.y1 + 3, "no", 14, color=QUIET)
        y += 56
    c.text(930, y + 4, "A handler that keeps failing moves the message to consumer_dlq after 3 tries.", 15,
           color=QUIET)
    cs = fl["consumerSide"]
    ps = pr["plainSkipLocked"]
    _lines(c, 930, y + 44, [
        (f"{cs['events']} events in reordered and redelivered batches. Applied {cs['applied']}, parked {cs['parkedBecauseEarly']} early, skipped "
         f"{cs['duplicatesSkipped']} duplicates, {cs['deadLetteredByConsumer']} to the consumer DLQ.", INK, False),
        (f"Applied twice: {cs['duplicateApplies']}. Out of order: {cs['outOfOrderApplies']}.", PAL["green"][0],
         True),
        (f"A consumer without an inbox applied {cs['naiveOutOfOrderApplies']} out of order.", PAL["red"][0], True),
        (f"Plain SKIP LOCKED with no per-aggregate rule put {ps['broker'][0].split(' ')[1]} before "
         f"{ps['broker'][1].split(' ')[1]} on the broker; the inbox parked {ps['inboxParked']} and applied "
         f"{ps['inboxOutOfOrderApplies']} out of order (naive: {ps['naiveOutOfOrderApplies']}).", QUIET, False),
    ], size=15, step=22, width=830)


def algorithms() -> Canvas:
    c = Canvas(1288, "Transactional outbox: crash points, relays, the log, the inbox",
               "Every line is a worked example from patterns/transactional-outbox/tests/regression/golden/ "
               "(make golden).")
    _dual_write(c, golden(PATTERN, "dual_write.json"))
    pr = golden(PATTERN, "polling_relays.json")
    _polling(c, pr)
    _log_tailing(c, golden(PATTERN, "log_tailing.json"))
    _consumer(c, golden(PATTERN, "failures.json"), pr)
    legend(c, [("green", "correct outcome"), ("red", "anomaly"), ("amber", "duplicate, parked, waiting"),
               ("blue", "relay step"), ("teal", "log"), ("purple", "consumer"), ("gray", "skipped, sent once"),
               ("arrow", "then")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_table(c, lt):
    w = lt["workload"]
    zone(c, 20, 140, 1780, 640, f"1. Virtual clock: {w['ratePerSec']:,.0f} writes/s for {w['durationMs'] // 1000} s, "
                                f"{w['aggregates']:,} orders (Zipf {w['zipfS']}), {w['partitions']} partitions "
                                "(load_test.json)", "blue")
    cols = [(40, "configuration"), (420, "publish lag p99 (log scale, ms)"), (1010, "p50"), (1090, "p95"),
            (1180, "events/s"), (1280, "DB queries/s"), (1420, "rows scanned/s"), (1570, "dup pub"),
            (1660, "lost, dup app")]
    for x, h in cols:
        c.text(x, 182, h, 14, bold=True, color=PAL["blue"][0])
    rows = lt["results"]
    top = math.log10(max(r["p99Ms"] for r in rows) * 1.2)
    for i, r in enumerate(rows):
        y = 216 + i * 56
        kind = "teal" if "CDC" in r["config"] else "blue"
        if "faults" in r["config"]:
            kind = "amber"
        c.text(40, y + 6, r["config"], 15, bold=True)
        bw = max(4, 470 * math.log10(max(r["p99Ms"], 1)) / top)
        c.rect(420, y, 420 + bw, y + 30, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(420 + bw + 8, y + 6, f"{r['p99Ms']:,.0f}", 15, bold=True, color=PAL[kind][0])
        c.text(1010, y + 6, f"{r['p50Ms']:,.0f}", 15)
        c.text(1090, y + 6, f"{r['p95Ms']:,.0f}", 15)
        c.text(1180, y + 6, f"{r['throughputPerSec']:,.0f}", 15)
        c.text(1280, y + 6, f"{r['pollQueriesPerSec']:,.0f}", 15)
        c.text(1420, y + 6, f"{r['rowsScannedPerSec']:,.0f}", 15)
        c.text(1570, y + 6, str(r["duplicatesPublished"]), 15, color=PAL["amber"][0] if r["duplicatesPublished"]
               else INK)
        c.text(1660, y + 6, f"{r['lostEvents']}, {r['duplicatesApplied']}", 15, bold=True, color=PAL["green"][0])
    c.text(40, 610, "One relay cannot keep up (backlog grows); 4 to 8 relays share the partitions; a shorter poll "
                    "interval buys latency with queries; CDC reads the log and scans no rows.", 15, color=QUIET)


def _partitions(c, pc):
    zone(c, 20, 660, 890, 1130, "2. Partitions follow relays (partitions_and_cleanup.json)", "green")
    states = [("3 relays", pc["threeRelays"]), ("relay-2 dies", pc["afterRelay2Crashed"]["owned"]),
              ("relay-4 joins", pc["relay4Joins"][-1])]
    cell = 42
    for k in range(16):
        c.text_c(160 + k * cell + cell / 2, 712, str(k), 13, color=QUIET)
    for j, (label, owned) in enumerate(states):
        y = 730 + j * 52
        c.text(40, y + 10, label, 15, bold=True)
        owner = {p: r for r, ps in owned.items() for p in ps}
        for k in range(16):
            kind = RELAY_KIND.get(owner.get(k), "gray")
            c.rect(160 + k * cell, y, 160 + k * cell + cell - 4, y + 38, 6, PAL[kind][1], PAL[kind][0], 1.8)
    x = 40
    for r, kind in RELAY_KIND.items():
        b = chip(c, x, 896, r, kind, size=14, h=28, pad=8)
        x = b.x1 + 12
    c.text(x + 6, 900, "fair share = ceil(16 / live relays)", 14, color=QUIET)
    ks = pc["keySkew"]
    pend = ks["pendingPerPartition"]
    peak = max(pend)
    for k, n in enumerate(pend):
        h = 90 * n / peak
        kind = "red" if n == peak else "gray"
        c.rect(160 + k * cell, 1050 - h, 160 + k * cell + cell - 4, 1050, 4, PAL[kind][1], PAL[kind][0], 1.4)
    c.text(40, 990, "events per", 14, bold=True)
    c.text(40, 1010, "partition", 14, bold=True)
    _lines(c, 40, 1066, [
        (f"Hot key: {ks['hottestOrder']} has {ks['hottestOrderEvents']} of {ks['events']:,} events, so its "
         f"partition takes {ks['hottestPartitionShare']:.1%} (even share {ks['evenShare']:.2%}). More partitions do "
         "not split one aggregate.", QUIET, False),
    ], size=15, step=22, width=830)


def _bars(c, x, y, rows, width=420, size=15):
    """Horizontal bars on a linear scale: rows of (label, value, kind). Returns the next y."""
    peak = max(v for _, v, _ in rows) or 1
    for label, v, kind in rows:
        c.text(x, y + 4, label, size, color=INK)
        w = max(4, width * v / peak)
        c.rect(x + 250, y, x + 250 + w, y + 26, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(x + 258 + w, y + 4, f"{v:,}", size, bold=True, color=PAL[kind][0])
        y += 34
    return y


def _faults(c, fl, cl):
    zone(c, 910, 660, 1780, 1130, "3. Broker down, poison, lost acks, cleanup (failures.json)", "amber")
    bd = fl["brokerDown"]
    c.text(930, 702, "back-off ceilings (ms):", 15, bold=True)
    x = 1130
    for v in bd["backoffCeilingsMs"]:
        b = chip(c, x, 698, f"{v:,}", "amber", size=13, h=28, pad=7, mono=True)
        x = b.x1 + 6
    y = _lines(c, 930, 744, [
        (f"Broker down: the outbox held {bd['pendingAtPeak']} rows, back-pressure refused "
         f"{bd['writesRefusedByBackPressure']} writes (503 + Retry-After); back up, it drained in "
         f"{bd['drainedInMs']:,} ms. Publish calls while down:", INK, False),
    ], size=15, step=22, width=830)
    y = _bars(c, 930, y + 6, [("jittered back-off", bd["publishCallsFailedWhileDown"], "green"),
                              ("retry every poll", bd["publishCallsWithoutBackoffWouldBe"], "red")])
    pm = fl["poisonMessage"]
    la = fl["lostAcks"]
    y = _lines(c, 930, y + 8, [
        (f"Poison message: {pm['dlqRows']} row to outbox_dlq; a DeadLettered marker took its place so the "
         f"order's next event still waits for it. Consumer applied {pm['consumerApplied']}, "
         f"{pm['outOfOrderApplies']} out of order.", INK, False),
        (f"Lost acks: {la['acksLost']} timeouts after the broker stored the message, so "
         f"{la['brokerDuplicates']} duplicates; {la['events']} events, {la['consumerApplied']} applied, "
         f"{la['duplicateApplies']} twice.", INK, False),
    ], size=15, step=22, width=830)
    cleanup = cl["cleanup"]
    c.text(930, y + 10, "Rows one idle poll visits (4,000 events sent):", 15, bold=True)
    y = _bars(c, 930, y + 40, [("before cleanup", cleanup["rowsScannedByOneIdleRoundBeforeCleanup"], "amber"),
                               ("after cleanup", cleanup["rowsScannedByOneIdleRoundAfterCleanup"], "green")])
    c.text(930, y + 6, "A stopped log reader pins the log: alert on slot lag as on oldest pending age.", 15,
           color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1210, "Transactional outbox at scale: relays, partitions, faults",
               "Numbers from the deterministic simulation and examples in "
               "patterns/transactional-outbox/tests/regression/golden/ (make golden).")
    _load_table(c, golden(PATTERN, "load_test.json"))
    pc = golden(PATTERN, "partitions_and_cleanup.json")
    _partitions(c, pc)
    _faults(c, golden(PATTERN, "failures.json"), pc)
    legend(c, [("blue", "polling, relay-1"), ("teal", "log tailing"), ("amber", "faults, relay-2"),
               ("green", "correct, relay-3"), ("purple", "relay-4"), ("red", "hot partition, bad"),
               ("gray", "other")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
