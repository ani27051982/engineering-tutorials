"""Diagrams of system-design/patterns/saga (Java 21).

architecture: client, HTTP API and order service; orchestrator instances owning partitions by
              lease, the lease table and the durable, fenced saga log; the faulty bus; the three
              idempotent participants (inventory with pending reservations and tombstones,
              payment as the pivot, shipping as the retriable step).
algorithms:   (1) the orchestrated state machine with the pivot and the message trail of one
              order; (2) the same saga by choreography; (3) faults handled per step;
              (4) countermeasures for the lack of isolation (lost update, dirty read).
scaling:      (1) the virtual-clock load test; (2) partitions before a crash, after it and after
              the restart, with fencing tokens; (3) a zombie orchestrator with and without
              fencing; (4) plain versus bounded-load rendezvous.

Every number drawn is read from patterns/saga/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "patterns/saga"

OWNER_KIND = {"orch-1": "blue", "orch-2": "amber", "orch-3": "green", "orch-4": "purple", "-": "gray"}


def _lines(c, x, y, texts, size=16, step=23, color=QUIET, width=800, mono=False):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        parts = [s] if mono else wrap(s, size, width, bold)
        for part in parts:
            c.text(x, y, part, size, bold=bold, color=col, mono=mono)
            y += step
    return y


def _num(n) -> str:
    return f"{n:,}"


def _ms(v) -> str:
    return f"{v:,.0f}" if v >= 100 else f"{v:.1f}"


def _saga(sagas, order_id):
    return next(s for s in sagas if s["orderId"] == order_id)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    basics = golden(PATTERN, "orchestration_basics.json")
    crash = golden(PATTERN, "crash_and_rebalance.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1395, "Saga at scale: partitioned orchestrators, a durable log, idempotent participants",
               "patterns/saga/ (Java 21). POST /orders starts an order saga: reserve inventory, charge payment "
               "(the pivot), book shipping, commit.")
    purple = PAL["purple"][0]
    cl = box(c, 20, 135, 260, 230, "Client", ["orderId makes the", "request idempotent"], "gray",
             title_size=20, line_size=17)
    mt = box(c, 20, 252, 260, 370, "GET /metrics", ["started, ended, in flight,", "stuck, inconsistent,",
                                                      "partitions owned, p99"], "gray", title_size=20, line_size=16)
    api = box(c, 345, 135, 560, 370, "HTTP API", ["POST /orders", "GET /sagas/{id}", "cancel, crash, restart",
                                                  "X-Request-Id,", "JSON logs"], "blue", title_size=20, line_size=17)
    osv = box(c, 620, 135, 870, 370, "Order service", ["order PENDING until", "the saga ends:", "APPROVED or",
                                                       "REJECTED; tracks", "choreographed sagas"], "blue",
              title_size=20, line_size=17)
    c.arrow([(cl.x1, cl.cy), (api.x0, cl.cy)])
    c.arrow([(api.x0, mt.cy), (mt.x1, mt.cy)])
    c.text_c(303, mt.cy - 18, "serves", 16, color=QUIET)
    c.arrow([(api.x1, osv.cy), (osv.x0, osv.cy)])

    Z = 465
    zone(c, 20, Z, 870, 1030, "Orchestrators: partitions of order ids, one owner each by lease", "blue")
    c.arrow([(670, osv.y1), (670, Z)])
    c.text(658, 406, "start saga", 17, color=QUIET, anchor="r")
    c.arrow([(820, Z), (820, osv.y1)])
    c.text(808, 406, "end order", 17, color=QUIET, anchor="r")
    x, rail = 45, Z + 210
    for inst, parts in crash["ownershipBefore"].items():
        o = box(c, x, Z + 48, x + 185, Z + 180, inst, ["partitions", ", ".join(str(p) for p in parts), "token 1"],
                "blue", title_size=19, line_size=17)
        c.line([(o.cx, o.y1), (o.cx, rail)])
        x += 205
    lt = box(c, 45, Z + 260, 290, Z + 420, "Lease table", ["partition: owner session,", "fencing token, expiry",
                                                            "heartbeat and renew every", "667 ms; a lease lasts 2 s"],
             "teal", title_size=19, line_size=16)
    lg = box(c, 320, Z + 260, 575, Z + 420, "Saga log (durable)", ["one row per saga: state,",
                                                                   "attempt, command id, token",
                                                                   "written before each send;",
                                                                   "older tokens refused"], "teal", title_size=19,
             line_size=16)
    sw = box(c, 645, Z + 260, 845, Z + 420, "Stuck sweeper", ["every 5 s in each", "instance: no progress",
                                                              "for 30 s means", "flag and alert"], "amber",
             title_size=19, line_size=16)
    c.line([(o.cx - 615, rail), (o.cx, rail)])
    for x, label in ((lt.cx, "acquire, renew"), (lg.cx, "fenced write"), (o.cx, "runs")):
        c.arrow([(x, rail), (x, lt.y0)])
        c.text(x + 12, rail + 11, label, 17, color=QUIET)
    c.arrow([(sw.x0, sw.cy), (lg.x1, sw.cy)], both=True)
    c.text_c((sw.x0 + lg.x1) / 2, sw.cy - 18, "scan", 16, color=QUIET)
    _lines(c, 45, Z + 432, [
        "Partition = hash(orderId) mod P. The owner of a partition runs all its sagas.",
        "A crash: leases expire, live instances take the partitions with a higher token and",
        "resume every open saga from the log by resending its current step (same command id).",
    ], size=16, step=22, width=800)
    c.text(45, Z + 504, f"Load test: new owners {load['results'][0]['takeoverMs'] / 1000:.2f} s after a crash; "
                        f"crash and restart resume {_num(load['results'][0]['resumed'])} sagas.", 16, bold=True,
           color=INK)
    c.text(45, Z + 530, "A zombie owner that wakes up later is refused by the log (fencing).", 16, bold=True,
           color=INK)

    bus = box(c, 995, 135, 1185, 1030, "Message bus", ["commands and", "replies, or", "events", "", "faulty on",
                                                       "purpose:", "drops,", "duplicates,", "delays and",
                                                       "reorders"], "gray", title_size=20, line_size=17)
    c.arrow([(osv.x1, osv.cy), (bus.x0, osv.cy)], both=True, dash=True)
    c.text_c(932, osv.cy - 18, "events", 17, color=QUIET)
    c.arrow([(870, 580), (bus.x0, 580)])
    c.text_c(932, 562, "command", 17, color=QUIET)
    c.arrow([(bus.x0, 760), (870, 760)])
    c.text_c(932, 742, "reply", 17, color=QUIET)

    zone(c, 1280, 135, 1780, 1030, "Participants: a transaction and an inbox", "green")
    inv = box(c, 1305, 185, 1755, 425, "Inventory", ["reserve: PENDING (the semantic lock),", "only if in stock",
                                                     "commit: sold", "release: back on the shelf",
                                                     "release first: a tombstone refuses", "the late reserve"],
              "green", title_size=20, line_size=17)
    pay = box(c, 1305, 465, 1755, 665, "Payment: the pivot", ["charge or decline,", "one charge per saga",
                                                              "after it the saga only goes forward"], "red",
              title_size=20, line_size=17)
    shp = box(c, 1305, 705, 1755, 905, "Shipping: retriable", ["book a shipment; retried with back-off",
                                                               "until it works",
                                                               "(or a sweeper flags the saga)"],
              "green", title_size=20, line_size=17)
    for b in (inv, pay, shp):
        c.arrow([(bus.x1, b.cy), (b.x0, b.cy)], both=True)
    _lines(c, 1305, 935, ["Each step is one local transaction. The inbox answers a copy of a command again and "
                          "does not run it again."], size=17, step=24, color=INK, width=450)

    T = 1105
    c.arrow([(bus.cx, bus.y1), (bus.cx, T)], dash=True, color=purple)
    c.text(bus.cx + 12, 1057, "the messages of one saga on this bus", 17, color=purple)
    zone(c, 20, T, 1780, T + 176, "One order end to end (orchestration_basics.json, quiet bus, 1.3 ms per hop)",
         "gray")
    o1 = _saga(basics["sagas"], "o-1")
    trail = basics["messageTrailOfO1"]
    indent = min(len(t) - len(t.lstrip()) for t in trail)
    for i, line in enumerate(trail):
        col = 40 if i < 4 else 930
        c.text(col, T + 42 + (i % 4) * 25, line[indent:], 16, mono=True, color=INK)
    c.text(40, T + 145, f"o-1: {o1['state']} in {o1['durationMs']} ms with {o1['messages']} messages; "
                        f"o-2 (declined card) and o-3 (out of stock) are compensated.", 16, bold=True,
           color=PAL["green"][0])
    legend(c, [("blue", "service, orchestrator"), ("teal", "durable state"), ("amber", "background check"),
               ("green", "participant"), ("red", "pivot"), ("gray", "client, bus, metrics"),
               ("arrow", "call, command, reply"), ("dash", "choreography events"), ("dash-purple", "example of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _state_machine(c, basics):
    zone(c, 20, 140, 890, 640, "1. Orchestration: states, pivot and compensation", "blue")
    y = 200
    xs = []
    x = 40
    for s, kind in (("RESERVING", "green"), ("CHARGING", "red"), ("SHIPPING", "amber"),
                    ("COMMITTING", "amber"), ("COMPLETED", "green")):
        b = chip(c, x, y, s, kind, size=15, h=34, pad=9, bold=True)
        xs.append(b)
        x = b.x1 + 34
    for a, b in zip(xs, xs[1:]):
        c.arrow([(a.x1 + 2, a.cy), (b.x0 - 2, b.cy)])
    c.text(xs[1].cx, y - 21, "the pivot", 15, bold=True, color=PAL["red"][0], anchor="m")
    res, chg = xs[0], xs[1]
    done = chip(c, 40, 322, "COMPENSATED", "gray", size=15, h=34, pad=9, bold=True)
    comp = chip(c, 350, 322, "COMPENSATING", "red", size=15, h=34, pad=9, bold=True)
    c.arrow([(comp.x0 - 2, comp.cy), (done.x1 + 2, done.cy)])
    # Three ways to fail, each drawn from the state it really leaves: out of stock has nothing
    # to release, no answer and a cancel release the reservation, and so does a declined card.
    c.arrow([(62, res.y1 + 2), (62, done.y0 - 2)], dash=True)
    c.text(72, 298, "out of stock", 14, color=QUIET)
    c.arrow([(135, res.y1 + 2), (135, 290), (375, 290), (375, comp.y0 - 2)], dash=True)
    c.text(148, 268, "no answer from inventory, or cancelled", 14, color=QUIET)
    c.arrow([(270, chg.y1 + 2), (270, 254), (460, 254), (460, comp.y0 - 2)], dash=True)
    c.text(472, 272, "card declined", 14, color=QUIET)
    c.text(comp.x1 + 20, 318, "COMPENSATING gives the reserved stock", 15, color=QUIET)
    c.text(comp.x1 + 20, 340, "back; out of stock has nothing to give back", 15, color=QUIET)
    _lines(c, 40, 380, [
        ("Before the pivot every step can be undone, so a failure compensates.", INK, True),
        "After the pivot (the card is charged) the saga only goes forward: shipping and commit are",
        "retried until they work, and a step that never works is flagged stuck for a person.",
        ("Each step: write the new state to the log, then send the command with a timeout.", INK, True),
        "A retry resends the same command id, so the participant's inbox answers it again without",
        "running it twice. A reply for an older command id is ignored as stale.",
    ], size=15, step=22, width=830)
    o2 = _saga(basics["sagas"], "o-2")
    o3 = _saga(basics["sagas"], "o-3")
    y = 530
    for s in (o2, o3):
        c.text(40, y, f"{s['orderId']}: {s['reason']} after {s['durationMs']} ms, {s['messages']} messages, "
                      f"reservation {s['effects']['reservation'] or 'none'}, charges {s['effects']['charges']}",
               15, color=INK)
        y += 26
    cons = basics["consistency"]
    c.text(40, y + 8, f"Checked against the services: {cons['inconsistent']} inconsistent, stock imbalance "
                      f"{cons['stockImbalance']}.", 15, bold=True, color=PAL["green"][0])


def _choreography(c, ch):
    zone(c, 910, 140, 1780, 640, "2. Choreography: services react to events", "teal")
    y = 190
    events = [("ORDER_CREATED", "blue", "order service"), ("INVENTORY_RESERVED", "green", "inventory"),
              ("PAYMENT_CHARGED", "red", "payment"), ("SHIPPING_BOOKED", "amber", "shipping"),
              ("RESERVATION_COMMITTED", "green", "inventory")]
    prev = None
    chips = []
    for ev, kind, who in events:
        b = chip(c, 930, y, ev, kind, size=15, h=32, pad=9, mono=True)
        c.text(b.x1 + 14, y + 6, "published by " + who, 15, color=QUIET)
        if prev is not None:
            c.arrow([(prev.x0 + 30, prev.y1), (b.x0 + 30, b.y0)])
        prev = b
        chips.append(b)
        y += 52
    dec = chip(c, 1440, 242, "PAYMENT_DECLINED", "red", size=15, h=32, pad=9, mono=True)
    rel = chip(c, 1440, 320, "INVENTORY_RELEASED", "gray", size=15, h=32, pad=9, mono=True)
    c.arrow([(dec.cx, dec.y1), (rel.cx, rel.y0)])
    c.arrow([(1310, chips[1].cy), (dec.x0, dec.cy)], dash=True)
    c.text(1440, 208, "compensation path", 15, bold=True, color=PAL["red"][0])
    o4 = _saga(ch["sagas"], "o-4")
    lost = [h.strip() for h in o4["history"] if "re-published" in h][0]
    lost_at = lost.split(" ms", 1)[0]
    y = 460
    y = _lines(c, 930, y, [
        ("No orchestrator: each service subscribes to the events it needs.", INK, True),
        "The order service tracks progress and re-publishes the last event when nothing moves.",
        f"o-4: shipping's copy of PAYMENT_CHARGED was lost; re-published at {lost_at} ms; done in "
        f"{o4['durationMs']} ms.",
    ], size=15, step=22, width=840)
    cmp = ch["comparedWithOrchestration"]
    parts = ", ".join(f"{k} {v['choreographyMessages']} vs {v['orchestrationMessages']}" for k, v in cmp.items())
    c.text(930, y + 10, f"Messages per saga, choreography vs orchestration: {parts}.", 15, color=INK)
    c.text(930, y + 36, f"Consistency: {ch['consistency']['inconsistent']} inconsistent.", 15, bold=True,
           color=PAL["green"][0])


def _faults(c, f):
    zone(c, 20, 660, 890, 1180, "3. Faults handled per step (faults_and_retries.json)", "amber")
    rows = []
    for s in f["sagas"]:
        h = s["history"]
        retries = sum(1 for x in h if "retry in" in x)
        rows.append((s["orderId"], s["state"], s["durationMs"], retries, s.get("stuck")))
    what = {
        "o-1": "reserve duplicated, first charge reply lost",
        "o-2": "payment unavailable twice",
        "o-3": "shipping unavailable four times (after the pivot)",
        "o-4": "reserve held up 5 s on the bus",
        "o-5": "address shipping can never book",
    }
    y = 705
    for oid, state, dur, retries, stuck in rows:
        kind = "green" if state == "COMPLETED" else "gray" if state == "COMPENSATED" else "red"
        b = chip(c, 40, y, f"{oid} {state}{' (stuck)' if stuck else ''}", kind, size=14, h=30, pad=8, bold=True)
        c.text(b.x1 + 12, y + 5, what[oid], 15, color=INK)
        dtext = f"{dur} ms" if dur is not None else "still retrying at 60 s"
        c.text(60, y + 34, f"{retries} {'retry' if retries == 1 else 'retries'}, {dtext}", 14, color=QUIET)
        y += 66
    k = f["counters"]
    dups = sum(k["duplicatesAnsweredFromInbox"].values())
    y = _lines(c, 40, y + 2, [
        f"{dups} duplicates answered from inboxes, {k['staleRepliesIgnored']} stale replies ignored, "
        f"{k['tombstonesWritten']} tombstone refused {k['lateReservesRefused']} late reserve, "
        f"{k['stuckFlagged']} saga flagged stuck.",
    ], size=15, step=22, width=830, color=INK)
    rs = f["retryStorm"]
    a, b = rs["withoutJitter"], rs["withEqualJitter"]
    _lines(c, 40, y + 4, [
        (f"Retry storm, 200 sagas: busiest 10 ms has {a['busiest10msWindow']} shipping calls without jitter, "
         f"{b['busiest10msWindow']} with equal jitter ({b['windowsWithCalls']} windows instead of "
         f"{a['windowsWithCalls']}).", PAL["amber"][0], True),
    ], size=15, step=22, width=830)


def _isolation(c, iso):
    zone(c, 910, 660, 1780, 1180, "4. No isolation between steps: countermeasures (isolation.json)", "purple")
    lu = iso["lostUpdate"]
    y = 705
    c.text(930, y, "Lost update: two sagas want the last unit", 16, bold=True, color=INK)
    y += 30
    for name, r in lu.items():
        kind = "red" if r["oversold"] else "green"
        b = chip(c, 930, y, name, kind, size=14, h=28, pad=8, bold=True)
        c.text(b.x1 + 12, y + 4, f"sold {r['unitsSold']}, oversold {r['oversold']}", 15, color=INK)
        y += 38
    y += 6
    c.text(930, y, "Dirty read: a cancel sees the order PENDING", 16, bold=True, color=INK)
    y += 30
    labels = {"c-1": "semantic lock, cancel while reserving", "c-2": "semantic lock, cancel while charging",
              "c-3": "no lock, cancel while charging"}
    for oid, r in iso["dirtyRead"].items():
        kind = "green" if r["consistent"] else "red"
        b = chip(c, 930, y, oid, kind, size=14, h=28, pad=8, bold=True)
        c.text(b.x1 + 12, y + 4, labels[oid], 15, color=INK)
        c.text(b.x1 + 12, y + 26, f"{r['cancelResult']}: {r['finalState']}, order {r['orderStatus']}, "
                                   f"charges {r['effects']['charges']}", 14, color=QUIET)
        y += 60
    _lines(c, 930, y + 4, [
        "Reserve is a conditional, commutative update; the PENDING reservation and the PENDING",
        "order are semantic locks: other sagas and a cancel see the saga is in flight.",
    ], size=15, step=22, width=830)


def algorithms() -> Canvas:
    c = Canvas(1270, "How the saga works: pivot, compensation, faults and isolation",
               "Numbers from the worked examples in patterns/saga/tests/regression/golden/ (make golden).")
    _state_machine(c, golden(PATTERN, "orchestration_basics.json"))
    _choreography(c, golden(PATTERN, "choreography.json"))
    _faults(c, golden(PATTERN, "faults_and_retries.json"))
    _isolation(c, golden(PATTERN, "isolation.json"))
    legend(c, [("green", "done, consistent"), ("red", "pivot, compensation, bug"), ("amber", "retriable"),
               ("blue", "order service"), ("gray", "compensated"), ("arrow", "next step"),
               ("dash", "failure before the pivot")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_table(c, load):
    zone(c, 20, 140, 1780, 470, "1. Load test on a virtual clock (load_test.json)", "blue")
    w = load["workload"]
    c.text(40, 182, f"{_num(int(w['ratePerSec']))} sagas/s for {w['durationMs'] // 1000} s, {w['partitions']} "
                    f"partitions on {w['instances']} orchestrators; bus drops 0.5% and duplicates 1%; "
                    f"step failures 1 to 3%; orch-2 crashes at {w['crashAtMs'] // 1000} s and returns at "
                    f"{w['restartAtMs'] // 1000} s.", 16, color=QUIET)
    cols = [("configuration", 40), ("sagas", 360), ("completed", 470), ("compensated", 600), ("stuck", 750),
            ("inconsistent", 840), ("p50 ms", 990), ("p95 ms", 1100), ("p99 ms", 1210), ("msgs/saga", 1330),
            ("resumed", 1460), ("takeover", 1580)]
    y = 228
    for name, x in cols:
        c.text(x, y, name, 16, bold=True, color=INK)
    y += 36
    for r in load["results"]:
        bad = r["inconsistent"] > 0
        col = PAL["red"][0] if bad else INK
        vals = [r["config"], _num(r["sagas"]), _num(r["completed"]), _num(r["compensated"]), str(r["stuck"]),
                _num(r["inconsistent"]), _ms(r["p50Ms"]), _ms(r["p95Ms"]), _ms(r["p99Ms"]),
                f"{r['messagesPerSaga']:.2f}", "n/a" if r["resumed"] is None else _num(r["resumed"]),
                "n/a" if r["takeoverMs"] is None else f"{r['takeoverMs'] / 1000:.2f} s"]
        for (name, x), v in zip(cols, vals):
            c.text(x, y, v, 16, color=col, bold=(name == "inconsistent"))
        y += 34
    base = load["results"][0]
    _lines(c, 40, y + 8, [
        (f"Inconsistent must be 0, and is, with dedupe on. Without it the same faults charge "
         f"{_num(load['results'][-1]['doubleCharges'])} cards twice.", INK, True),
        f"The {base['stuck']} stuck sagas have an unshippable address; the sweeper flags them. A 10 s lease "
        f"waits longer to take over, which is the p95 and p99 of the second row.",
    ], size=16, step=24, width=1720)


def _grid(c, x, y, title, owners, tokens, highlight=()):
    c.text(x, y, title, 16, bold=True, color=INK)
    y += 28
    for p in range(16):
        cx = x + (p % 8) * 50
        cy = y + (p // 8) * 58
        owner = owners.get(p, "-")
        stroke, fill = PAL[OWNER_KIND[owner]]
        c.rect(cx, cy, cx + 44, cy + 50, 8, fill, stroke, 3 if p in highlight else 1.6)
        c.text(cx + 22, cy + 4, str(p), 14, bold=True, anchor="m")
        c.text(cx + 22, cy + 26, f"t{tokens[p]}", 13, anchor="m", color=QUIET)


def _rebalance(c, cr):
    zone(c, 20, 490, 900, 960, "2. Crash and rebalance, 16 partitions (crash_and_rebalance.json)", "green")

    def owners(m):
        return {p: inst for inst, ps in m.items() for p in ps}

    cs = cr["crash"]
    _grid(c, 40, 535, "before: 4 each, token 1", owners(cr["ownershipBefore"]), cr["tokensBefore"])
    _grid(c, 470, 535, f"after orch-2 crashes ({cs['everyPartitionOwnedAgainAfterMs'] / 1000:.2f} s)",
          owners(cs["ownershipAfter"]), cs["tokensAfter"], cs["partitionsAbandoned"])
    rs = cr["restart"]
    _grid(c, 40, 700, "after orch-2 restarts", owners(rs["ownershipAfterRestart"]), rs["tokensAfterRestart"])
    at = cr["afterTakeover"]
    _lines(c, 470, 728, [
        f"orch-2 held {len(cs['partitionsAbandoned'])} partitions with {cs['sagasInFlightThere']} sagas in "
        f"flight; all {at['completedOf40']} of 40 sagas completed.",
        f"{at['resumedFromLog']} resumed from the log; {at['repliesLostWhileUnowned']} replies arrived with no "
        f"owner and were recovered by resending.",
        f"Slowest saga: {_ms(at['slowestSagaInAbandonedPartitionsMs'])} ms in an abandoned partition, "
        f"{_ms(at['slowestSagaElsewhereMs'])} ms elsewhere.",
    ], size=15, step=22, width=410)
    ob, oa = owners(cr["ownershipBefore"]), owners(cs["ownershipAfter"])
    moved_twice = sum(1 for t in rs["tokensAfterRestart"] if t == 3)
    healthy = [p for p in range(16) if ob[p] != oa[p] and p not in cs["partitionsAbandoned"]]
    _lines(c, 40, 870, [
        f"tN is the fencing token: it goes up every time a partition gets a new owner session, so the "
        f"{moved_twice} partitions that moved twice have token 3 after the restart. Bounded load also moves healthy "
        f"partitions ({', '.join(str(p) for p in healthy)}) to keep every instance at its share.",
    ], size=15, step=22, width=840)


def _zombie(c, cr):
    zone(c, 920, 490, 1780, 960, "3. Zombie orchestrator: paused, then wakes up", "red")
    f, u = cr["zombieWithFencing"], cr["zombieWithoutFencing"]
    _lines(c, 940, 535, [
        f"orch-1 owns {f['order']} with token {f['orch1Token']}, pauses at {f['pausedAt']} (think a long GC).",
        f"Its lease expires; {f['takenOverBy']} takes the partition with token {f['newToken']} and moves the saga "
        f"to {f['stateWhenOrch1Wakes']}. Then orch-1 wakes up at {f['resumedAt']} and acts on its old view: "
        "reserve timed out, so compensate.",
    ], size=15, step=22, width=820, color=INK)
    y = 650
    for title, r, kind in (("with fencing", f, "green"), ("without fencing", u, "red")):
        b = chip(c, 940, y, title, kind, size=15, h=30, pad=9, bold=True)
        c.text(b.x1 + 14, y + 5, f"saga {r['finalState']}, order {r['orderStatus']}, reservation "
                                 f"{r['effects']['reservation']}, charges {r['effects']['charges']}, "
                                 f"shipments {r['effects']['shipments']}", 15, color=INK)
        y += 40
        if r["rejected"]:
            c.text(960, y, "log refused: " + r["rejected"][0].replace("write of ", ""), 14, color=QUIET)
        else:
            c.text(960, y, "problem: " + r["problem"].split(" (")[0], 14, color=PAL["red"][0])
        y += 50
    _lines(c, 940, y, [
        "Every write carries the writer's token; a new owner first raises the partition's token in the",
        "log, which refuses lower ones. The zombie's first write fails and it sends nothing.",
    ], size=15, step=22, width=820)


def _assignment(c, cr):
    zone(c, 20, 980, 1780, 1170, "4. Which instance owns a partition: plain versus bounded-load rendezvous",
         "purple")
    a = cr["assignment"]
    y = 1024
    c.text(40, y, "partitions", 16, bold=True)
    c.text(200, y, "plain rendezvous, per instance", 16, bold=True)
    c.text(560, y, "bounded load, per instance", 16, bold=True)
    c.text(900, y, "moved when one of 4 leaves: plain / bounded", 16, bold=True)
    y += 32
    for k, r in a.items():
        c.text(40, y, k.split(" ")[0], 16)
        c.text(200, y, " ".join(str(v) for v in r["plainRendezvous"]), 16, color=PAL["red"][0])
        c.text(560, y, " ".join(str(v) for v in r["boundedLoad"]), 16, color=PAL["green"][0])
        c.text(900, y, f"{r['movedWhenOrch2LeavesPlain']} / {r['movedWhenOrch2LeavesBounded']}", 16)
        y += 28
    c.text(1340, 1024, "Plain rendezvous moves only the", 15, color=QUIET)
    c.text(1340, 1048, "leaver's partitions but is lumpy;", 15, color=QUIET)
    c.text(1340, 1072, "bounded load caps each instance", 15, color=QUIET)
    c.text(1340, 1096, "at ceil(P / N) and moves a few more.", 15, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1260, "Saga at scale: throughput, crashes, fencing and partition ownership",
               "Numbers from the deterministic simulation and examples in patterns/saga/tests/regression/golden/ "
               "(make golden).")
    _load_table(c, golden(PATTERN, "load_test.json"))
    cr = golden(PATTERN, "crash_and_rebalance.json")
    _rebalance(c, cr)
    _zombie(c, cr)
    _assignment(c, cr)
    legend(c, [("blue", "orch-1"), ("amber", "orch-2"), ("green", "orch-3, correct"), ("purple", "orch-4"),
               ("red", "bug, skew"), ("gray", "unowned")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
