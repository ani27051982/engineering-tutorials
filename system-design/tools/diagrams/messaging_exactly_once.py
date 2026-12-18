"""Diagrams of system-design/messaging/exactly-once (Rust): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
messaging/exactly-once/tests/regression/golden/*.json, so the images show
what the lesson code produced (the exhaustive impossibility check, the
producer's sequence and epoch checks, a transaction's markers, the inbox,
idempotency keys and the virtual-clock load test).

Author: Animesh Kumar Dubey
"""

from render_diagrams import (EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

PATTERN = "messaging/exactly-once"

GRID = (226, 230, 236)


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=13):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1090, "Exactly-once processing: a payment's path and the four places a duplicate is stopped",
               "messaging/exactly-once/ (Rust, standard library). Delivery is at least once everywhere; each "
               "numbered check turns a redelivery into a no-op.")
    cl = box(c, 30, 200, 250, 340, "Clients", ["retry on timeout,", "resubmit from", "another device"], "gray",
             title_size=20, line_size=16)
    api = box(c, 290, 180, 620, 360, "HTTP API", ["server.rs, pipeline.rs", "(1) Idempotency-Key:", "same key -> stored answer,",
                                                  "other body -> 409"], "blue", title_size=20, line_size=16)
    zone(c, 660, 140, 1170, 650, "Log broker (broker.rs), acks=all", "teal")
    pay = box(c, 690, 190, 1140, 330, "topic payments, 4 partitions",
              ["(2) per partition: pid -> epoch,", "next sequence, last 5 batches:", "dup = no-op, gap = refused"],
              "teal", title_size=18, line_size=16)
    ent = box(c, 690, 370, 1140, 500, "topic entries",
              ["commit / abort markers,", "last stable offset (LSO),", "aborted-transaction index"], "teal",
              title_size=18, line_size=16)
    box(c, 690, 540, 1140, 620, "failover: the new leader rebuilds", ["the producer table from its log"], "gray", title_size=16, line_size=15)
    co = box(c, 660, 700, 1170, 860, "Transaction coordinator (txn.rs)",
             ["InitProducerId: epoch + 1 fences the zombie", "PrepareCommit (decision logged)", "-> markers -> CompleteCommit"],
             "purple", title_size=19, line_size=16)
    pr = box(c, 1220, 180, 1770, 340, "Processor (read-process-write)",
             ["reads payments (read_committed), writes entries", "and its input offset in ONE transaction",
              "(the simulation, sim.rs)"], "purple", title_size=19, line_size=16)
    zone(c, 1220, 390, 1770, 860, "Ledger sink group (group.rs, ledger.rs)", "green")
    s0 = box(c, 1250, 440, 1490, 540, "sink-0", ["partitions 0, 1"], "green", title_size=18, line_size=16)
    s1 = box(c, 1510, 440, 1740, 540, "sink-1", ["partitions 2, 3"], "green", title_size=18, line_size=16)
    db = box(c, 1250, 590, 1740, 760, "Ledger DB, one shard per partition",
             ["(3) inbox row + ledger entry", "in one local transaction;", "the shard moves with its partition"],
             "green", title_size=18, line_size=16)
    c.text(1310, 785, "reads read_committed: aborted data", 15, color=QUIET)
    c.text(1310, 807, "is never applied", 15, color=QUIET)
    card = box(c, 290, 700, 620, 860, "Card API (external.rs)",
               ["(4) idempotency key =", "payment id: a retried", "charge is replayed"], "amber", title_size=19, line_size=16)
    mt = box(c, 30, 900, 620, 1000, "GET /metrics, JSON logs with request_id",
             ["duplicates caught per layer, ledger minus card = 0, lag"], "gray", title_size=17, line_size=15)
    box(c, 660, 900, 1770, 1000, "Not covered by any broker feature: a client that resubmits a payment as a NEW message",
        ["only (1) and (3) catch it, because they are keyed by the payment id, not by a producer sequence"], "red",
        title_size=17, line_size=15)

    c.arrow([(cl.x1, cl.cy), (api.x0, cl.cy)])
    c.arrow([(api.x1, 260), (pay.x0, 260)], "pid, seq", at=(640, 230), label_size=15)
    c.arrow([(pay.x1, 260), (pr.x0, 260)])
    c.arrow([(pr.cx, pr.y1), (pr.cx, 365), (1150, 365), (1150, 435), (ent.x1, 435)])
    c.arrow([(pr.x0 + 40, pr.y1), (pr.x0 + 40, 380), (1200, 380), (1200, 780), (co.x1, 780)], dash=True)
    c.arrow([(co.cx, co.y0), (co.cx, 640)], dash=True)
    c.text(co.cx + 12, 660, "markers", 15, color=QUIET)
    c.arrow([(ent.x1, 470), (1190, 470), (1190, 560), (1235, 560), (1235, s0.cy), (s0.x0, s0.cy)])
    c.arrow([(s0.cx, s0.y1), (s0.cx, db.y0)])
    c.arrow([(s1.cx, s1.y1), (s1.cx, db.y0)])
    c.arrow([(1280, db.y1), (1280, 880), (640, 880), (640, card.cy), (card.x1, card.cy)])
    _para(c, 300, 420, "The HTTP service runs API -> payments -> ledger sink -> card in one process (port "
                       "18128). The simulation adds the transactional processor and the entries topic.", 320, 15)
    legend(c, [("blue", "API"), ("teal", "broker"), ("purple", "transactions"), ("green", "consumer + state"),
               ("amber", "side effect"), ("arrow", "data"), ("dash", "control")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _impossibility_panel(c: Canvas) -> None:
    g = _g("impossibility")
    zone(c, 20, 140, 890, 700, "1. Exactly-once delivery is impossible (impossibility.json)", "red")
    _para(c, 40, 176, "Every sender strategy (send or wait, chosen from what it has seen) against every network "
                      "behaviour with up to f lost copies or acks:", 830)
    y = 236
    cols = [(40, "rounds", "l"), (190, "f", "r"), (330, "strategies", "r"), (470, "can lose", "r"),
            (610, "can dup", "r"), (740, "exactly once", "r"), (870, "with dedupe", "r")]
    for x, h, a in cols:
        c.text(x, y, h, 14, bold=True, anchor=a)
    for r in g["exhaustive_check"]:
        y += 25
        vals = [r["rounds"], r["max_failures"], f"{r['strategies']:,}", f"{r['can_lose']:,}",
                f"{r['can_duplicate']:,}", r["exactly_once_delivery"], f"{r['exactly_once_processing_with_dedupe']:,}"]
        for (x, _, a), v in zip(cols, vals):
            col = QUIET
            if (x, a) == (740, "r"):
                col = PAL["red" if r["max_failures"] else "green"][0]
            c.text(x if a == "l" else x, y, str(v), 14, anchor=a, color=col)
    y += 40
    once = g["send_once"]
    c.text(40, y, "Why: send once, then the copy is lost or only its ack is lost.", 15, bold=True)
    y += 30
    for w in once:
        chip(c, 40, y, " + ".join(w["network"]), "red" if w["deliveries"] == 0 else "amber", size=14, h=28)
        c.text(260, y + 5, f"sender saw: {', '.join(w['sender_saw'])}", 14, color=QUIET)
        c.text(870, y + 5, f"delivered {w['deliveries']}x", 14, anchor="r")
        y += 36
    y = _para(c, 40, y + 2, "The sender sees the same thing both times, so it must decide the same way: resend "
                            "(and duplicate after a lost ack) or not (and lose after a lost copy).", 830, 14, step=20)
    retry = g["retry_until_ack"][1]
    _para(c, 40, y + 6, f"Retry until acked, receiver dedupes by id: {' + '.join(retry['network'])} delivers "
                        f"{retry['deliveries']}x, processes {retry['processed_with_dedupe']}x.", 830, 14, step=20)


def _producer_panel(c: Canvas) -> None:
    g = _g("idempotent_producer")
    zone(c, 910, 140, 1780, 700, "2. Idempotent producer and fencing (idempotent_producer.json)", "teal")
    w = g["without_producer_id"]
    _para(c, 930, 176, f"No producer id: a retry after a lost ack is a second record: log {', '.join(w['log'])}.", 830)
    y = 214
    c.text(930, y, f"pid {g['with_producer_id']['pid']}, epoch 0:", 15, bold=True)
    for s in g["with_producer_id"]["steps"]:
        y += 30
        res = s["result"]
        kind = "green" if res.startswith("written") else ("amber" if res.startswith("duplicate") else "red")
        short = res.split(" (")[0].replace("refused: sequence older than the 5 batches remembered", "refused: too old")
        c.text(930, y + 4, f"seq {s['seq']}", 14, mono=True)
        c.text(1010, y + 4, s["step"].replace(" (older than the last 5 batches)", "").replace(
            " (p-3 still in flight)", ""), 14)
        chip(c, 1440, y, short, kind, size=13, h=26, pad=7)
    y += 46
    f = g["failover"]
    c.text(930, y, "Retry lands on a new leader after failover:", 15, bold=True)
    y += 28
    chip(c, 930, y, f"producer table rebuilt: {f['new_leader_rebuilds_producer_table']}", "green", size=13, h=26, pad=7)
    y += 32
    chip(c, 930, y, f"table forgotten (the bug): {f['new_leader_forgets_sequences']}", "red", size=13, h=26, pad=7)
    y += 42
    z = g["zombie"]
    c.text(930, y, "Zombie: old instance (epoch 0) wakes after the new one (epoch 1) started:", 15, bold=True)
    y += 28
    chip(c, 930, y, z["old_instance_after_pause"], "red", size=13, h=26, pad=7)
    c.text(1400, y + 4, f"read_committed: {', '.join(z['read_committed'])}", 14, color=QUIET)
    y += 36
    a = g["acks_1_failover"]
    _para(c, 930, y, f"acks=1 instead: {a['acked_records']} acked, {a['replicated']} replicated, "
                     f"{a['lost_on_failover']} lost on failover. No dedupe can bring that back.", 830, 14, step=20)


def _cell(c: Canvas, x, y, s, kind, w=86):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + w, y + 30, 6, fill, stroke, 1.8)
    c.text(x + w / 2, y + 6, s, 13, anchor="m", mono=True)


def _transactions_panel(c: Canvas) -> None:
    g = _g("transactions")
    zone(c, 20, 720, 890, 1300, "3. Read-process-write in one transaction (transactions.json)", "purple")
    _para(c, 40, 756, "The processor reads p-1..p-5, writes one entry each to entries-0/1 and its input offset. "
                      "Txn 1 commits p-1..p-3; it crashes in txn 2 (p-4, p-5); the new instance aborts txn 2 and "
                      "redoes it as txn 3.", 830)
    # Which data records were aborted?
    ru = g["txn_2_processor_crashed"]["read_uncommitted"]
    rc = g["txn_2_processor_crashed"]["read_committed"]
    aborted_by_p = [set(a) - set(b) for a, b in zip(ru, rc)]
    aborted = sorted(set().union(*aborted_by_p))
    y = 830
    for p, log in enumerate(g["full_log_with_markers"]):
        c.text(40, y + 6, f"entries-{p}", 14, bold=True)
        x = 140
        for item in log:
            off, key = item.split(":")
            kind = "green" if key == "COMMIT" else ("red" if key == "ABORT" else "blue")
            if f"{off}:{key}" in aborted_by_p[p]:
                kind = "gray"
            _cell(c, x, y, f"{off} {key[:6]}", kind, w=100)
            x += 106
        y += 44
    y += 6
    c.text(40, y, f"After the crash: read_uncommitted also returns {', '.join(aborted)} (aborted); read_committed "
                  f"never does.", 14, color=QUIET)
    y += 26
    o = g["txn_1_open"]
    hl = ", ".join(f"HW {h} LSO {l}" for h, l in o["high_watermark_and_lso"])
    c.text(40, y, f"While txn 1 is open: {hl}: read_committed sees nothing yet.", 14, color=QUIET)
    y += 34
    c.text(40, y, "Coordinator log:", 14, bold=True)
    for line in g["coordinator_log"]:
        y += 22
        c.text(60, y, line.replace("processor: ", ""), 13, mono=True)
    t3 = g["txn_3_coordinator_crashed_after_prepare"]
    y += 30
    _para(c, 40, y, f"The coordinator crashed after PrepareCommit of txn 3: recovery finished "
                    f"{t3['transactions_finished_by_recovery']} transaction, committed input offset "
                    f"{t3['committed_input_offset']}, {g['entries_visible_to_read_committed']} entries visible.",
          830, 14, step=20)


def _inbox_panel(c: Canvas) -> None:
    g = _g("inbox")
    s = _g("side_effects")
    zone(c, 910, 720, 1780, 1300, "4. Inbox and idempotency keys (inbox.json, side_effects.json)", "green")
    _para(c, 930, 756, "The sink applies p-1..p-3 (600 cents), commits the ledger and crashes before committing "
                       "the offset; all three come again. Ledger total:", 830)
    y = 812
    for r in g["crash_between_ledger_commit_and_offset_commit"]:
        tot = r["ledger_total_cents"]
        kind = "green" if tot == r["expected_total_cents"] else "red"
        c.text(930, y + 3, r["dedupe"].replace("_", " "), 14)
        _bar(c, 1120, y, tot * 0.35, 24, kind, f"{tot} cents", 14)
        y += 32
    sep = g["inbox_in_separate_transaction"]
    b = g["bounded_inbox_3_rows"]
    y += 4
    y = _para(c, 930, y, f"Inbox row in a second transaction, crash between: p-1 applied again "
                         f"({sep['acct_1_cents']} cents instead of 100). Bounded inbox of 3 rows: late p-1 applied "
                         f"again ({b['acct_1_cents']} instead of {b['expected_cents']}).", 830, 14, step=20)
    y += 12
    c.text(930, y, "Card charge, response lost, retried:", 15, bold=True)
    y += 28
    nk = s["card_without_key"]
    chip(c, 930, y, f"no key: {nk['charges']} charges, {nk['charged_cents']} cents", "red", size=13, h=26, pad=7)
    y += 32
    for st in s["card_with_key"]["steps"]:
        res = st["result"]
        kind = "green" if "replayed" in res else ("red" if "409" in res or "ch_2" in res else "blue")
        c.text(930, y + 4, st["call"], 14)
        chip(c, 1300, y, res.replace(", no new charge", ""), kind, size=13, h=26, pad=7)
        y += 32
    y += 6
    c.text(930, y, "The service's layers, one fault each:", 15, bold=True)
    for r in s["service_layers"][3:]:
        y += 26
        c.text(930, y, r["request"].replace("pay ", ""), 13)
        c.text(1760, y, ", ".join(r["caught_by"]) or "-", 13, anchor="r", color=PAL["green"][0])


def algorithms() -> Canvas:
    c = Canvas(1400, "Exactly-once: why delivery cannot be, and how processing is made exact",
               "Every number is read from messaging/exactly-once/tests/regression/golden/ (exhaustive checks and "
               "scripted steps, no randomness).")
    _impossibility_panel(c)
    _producer_panel(c)
    _transactions_panel(c)
    _inbox_panel(c)
    legend(c, [("green", "written once / committed"), ("amber", "deduplicated"), ("red", "lost, duplicated, aborted"),
               ("blue", "data record"), ("gray", "aborted data"), ("purple", "transactions")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _results_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    rows = lt["strategies"]
    zone(c, 20, 140, 1780, 650, f"1. Nine strategies, one fault schedule, {rows[0]['payments']:,} payments "
                                "(loadtest.json)", "blue")
    _para(c, 40, 176, f"{w['rate_per_s']:.0f} payments/s for {w['duration_s']} s on {w['partitions']} partitions; "
                      f"{w['request_loss_pct']:.0f}% of requests and {w['ack_loss_pct']:.0f}% of acks lost, "
                      f"{w['card_response_loss_pct']:.0f}% of card responses lost, {w['client_resubmit_pct']:.1f}% "
                      "resubmitted; a zombie producer, a broker failover, a processor crash, a sink crash and a "
                      "rebalance.", 1720)
    y = 240
    heads = [(40, "strategy", "l"), (560, "lost", "r"), (690, "duplicates", "r"), (830, "2x charged", "r"),
             (950, "p50 ms", "r"), (1060, "p99 ms", "r"), (1170, "ops/pay", "r")]
    for x, h, a in heads:
        c.text(x, y, h, 14, bold=True, anchor=a)
    c.text(1200, y, "ledger duplicates (bar, max 1,430)", 14, bold=True)
    mx = max(r["duplicates"] for r in rows)
    for r in rows:
        y += 40
        bad = r["losses"] or r["duplicates"] or r["double_charges"]
        kind = "red" if r["losses"] else ("amber" if bad else "green")
        chip(c, 40, y - 4, r["name"], kind, size=14, h=28, pad=8)
        vals = [r["losses"], r["duplicates"], r["double_charges"], f"{r['p50_us'] / 1000:.1f}",
                f"{r['p99_us'] / 1000:.0f}", f"{r['ops_per_payment']:.2f}"]
        for (x, _, a), v in zip(heads[1:], vals):
            c.text(x, y, f"{v:,}" if isinstance(v, int) else v, 14, anchor=a)
        _bar(c, 1200, y - 2, 520 * r["duplicates"] / mx, 22, "red" if r["duplicates"] else "green")


def _window_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 20, 670, 890, 1010, "2. Dedupe window: duplicates against memory", "amber")
    y = 710
    c.text(40, y, "rows kept per partition", 14, bold=True)
    c.text(520, y, "duplicates", 14, bold=True, anchor="r")
    c.text(560, y, "peak inbox (64 B a row)", 14, bold=True)
    mx = max(r["duplicates"] for r in lt["window_sweep"])
    for r in lt["window_sweep"]:
        y += 34
        win = r["window_per_partition"]
        c.text(40, y + 3, "unbounded" if win is None else f"{win:,}", 14)
        _bar(c, 200, y, 250 * r["duplicates"] / mx, 22, "red" if r["duplicates"] else "green")
        c.text(520, y + 3, f"{r['duplicates']:,}", 14, anchor="r")
        c.text(560, y + 3, f"{r['inbox_peak_rows']:,} rows, {r['inbox_bytes'] / 1024:,.0f} KiB", 14, color=QUIET)
    _para(c, 40, y + 40, "A duplicate older than the window gets through: the window must cover the longest "
                         "redelivery gap (crash, rebalance, client retry), not the average.", 830, 14, step=20)


def _txn_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 910, 670, 1780, 1010, "3. Transaction interval: latency against overhead", "purple")
    y = 710
    for x, h, a in [(930, "commit every", "l"), (1180, "p50 ms", "r"), (1300, "p99 ms", "r"),
                    (1440, "ops/payment", "r"), (1580, "markers", "r")]:
        c.text(x, y, h, 14, bold=True, anchor=a)
    for r in lt["txn_interval_sweep"]:
        y += 34
        c.text(930, y, f"{r['txn_ms']:,} ms", 14)
        c.text(1180, y, f"{r['p50_us'] / 1000:,.0f}", 14, anchor="r")
        c.text(1300, y, f"{r['p99_us'] / 1000:,.0f}", 14, anchor="r")
        c.text(1440, y, f"{r['ops_per_payment']:.2f}", 14, anchor="r")
        c.text(1580, y, f"{r['markers']:,}", 14, anchor="r")
    _para(c, 930, y + 44, "A consumer reading read_committed sees nothing before the commit, so end-to-end latency "
                          "is about half the interval plus the commit. Shorter intervals cost markers and "
                          "coordinator round trips.", 830, 14, step=20)


def _partition_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    rb = _g("rebalance")["simulation_same_faults"]
    zone(c, 20, 1030, 1780, 1340, "4. Partitions, hot keys and moving dedupe state", "teal")
    y = 1070
    for x, h, a in [(40, "partitions at 4,000/s, 400 us per apply", "l"), (560, "hottest load", "r"),
                    (690, "p50 ms", "r"), (810, "p99 ms", "r"), (1000, "not applied", "r")]:
        c.text(x, y, h, 14, bold=True, anchor=a)
    for r in lt["partition_sweep"]:
        y += 34
        name = f"{r['partitions']} partition{'s' if r['partitions'] > 1 else ''}"
        if r["hot_share"]:
            name += f", {r['hot_share'] * 100:.0f}% on one key"
        kind = "red" if r["hottest_partition_load_pct"] > 100 else "green"
        chip(c, 40, y - 4, name, kind, size=14, h=28, pad=8)
        c.text(560, y, f"{r['hottest_partition_load_pct']:.0f}%", 14, anchor="r")
        c.text(690, y, f"{r['p50_us'] / 1000:,.0f}", 14, anchor="r")
        c.text(810, y, f"{r['p99_us'] / 1000:,.0f}", 14, anchor="r")
        c.text(1000, y, f"{r['not_applied_by_end']:,}", 14, anchor="r")
    one, hot = lt["partition_sweep"][0], lt["partition_sweep"][3]
    _para(c, 40, y + 40, f"One partition is offered {one['hottest_partition_load_pct']:.0f}% of what one consumer "
                         f"can apply: {one['not_applied_by_end']:,} payments still queued at the end. With half the "
                         f"traffic on one account, that account's partition is at {hot['hottest_partition_load_pct']:.0f}% "
                         "whatever the partition count, because one key is ordered on one partition.", 960, 14, step=20)
    wp, cl = rb["with_partition"], rb["consumer_local"]
    y2 = 1070
    c.text(1060, y2, "Same faults, inbox kept with the partition or on the consumer:", 14, bold=True)
    y2 += 36
    chip(c, 1060, y2, f"moves with its partition: {wp['duplicates']} duplicates", "green", size=14, h=28, pad=8)
    y2 += 40
    chip(c, 1060, y2, f"stays on the old consumer: {cl['duplicates']} duplicates", "red", size=14, h=28, pad=8)
    cap = lt["capacity"]
    y2 += 52
    c.text(1060, y2, "Inbox size = rate x window x 64 B:", 14, bold=True)
    for r in cap[1:4]:
        y2 += 26
        c.text(1080, y2, f"{r['rate_per_s']:,}/s for 24 h: {r['rows']:,} rows = {r['gib']:,} GiB", 14, color=QUIET)


def scaling() -> Canvas:
    lt = _g("loadtest")
    c = Canvas(1420, "Exactly-once at scale: what each strategy costs under the same faults",
               f"Virtual clock, seed {lt['workload']['seed']}, every strategy sees the same payments and faults. "
               "Numbers from messaging/exactly-once/tests/regression/golden/.")
    _results_panel(c)
    _window_panel(c)
    _txn_panel(c)
    _partition_panel(c)
    legend(c, [("green", "exact / within capacity"), ("amber", "duplicates or double charges"),
               ("red", "losses / overloaded"), ("purple", "transactions"), ("teal", "partitions")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
