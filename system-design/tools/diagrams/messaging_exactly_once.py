"""Diagrams of system-design/messaging/exactly-once (Rust): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
messaging/exactly-once/tests/regression/golden/*.json, so the images show
what the lesson code produced (the exhaustive impossibility check, the
producer's sequence and epoch checks, a transaction's markers, the inbox,
idempotency keys and the virtual-clock load test).

Author: Animesh Kumar Dubey
"""

from render_diagrams import (PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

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
    red, blue, teal = (PAL[k][0] for k in ("red", "blue", "teal"))
    c = Canvas(1190, "Exactly-once processing: a payment's path and the four places a duplicate is stopped",
               "messaging/exactly-once/ (Rust, standard library). Delivery is at least once everywhere; each "
               "numbered check turns a redelivery into a no-op.")
    cl = box(c, 30, 190, 260, 330, "Clients", ["retry on timeout,", "resubmit from", "another device"], "gray",
             title_size=20, line_size=17)
    api = box(c, 350, 190, 640, 390, "HTTP API", ["server.rs, pipeline.rs", "(1) Idempotency-Key:", "same key: stored answer,",
                                                  "other body: 409"], "blue", title_size=20, line_size=17)
    mt = box(c, 350, 480, 640, 620, "/metrics, JSON logs", ["duplicates caught per layer,", "ledger minus card = 0, lag,",
                                                            "request_id on each line"], "gray", title_size=19, line_size=17)
    c.rect(30, 440, 260, 1040, 14, PAL["red"][1], red, 2.5)
    c.text_c(145, 470, "A NEW message", 19, bold=True)
    for y, texts in ((504, ("No broker feature", "covers a client that", "resubmits a payment", "as a new message:",
                            "it gets a new", "sequence number.")),
                     (714, ("(1) stops it if the", "Idempotency-Key", "is the same.")),
                     (892, ("(3) stops it under", "any key: its inbox", "row is the payment", "id itself."))):
        for i, t in enumerate(texts):
            c.text_c(145, y + i * 26, t, 17)
    zone(c, 750, 140, 1190, 640, "Log broker (broker.rs), acks=all", "teal")
    pay = box(c, 775, 184, 1165, 384, "topic payments, 4 partitions",
              ["(2) per partition: pid to epoch,", "next sequence, last 5 batches:", "dup = no-op, gap = refused.",
               "Failover: the new leader rebuilds", "this table from its log"],
              "teal", title_size=19, line_size=17)
    ent = box(c, 860, 464, 1165, 616, "topic entries",
              ["commit / abort markers,", "last stable offset (LSO),", "aborted-transaction index"], "teal",
              title_size=19, line_size=17)
    pr = box(c, 1330, 184, 1770, 344, "Processor (read-process-write)",
             ["reads payments (read_committed), writes", "entries and its input offset in ONE", "transaction (the simulation, sim.rs)"],
             "purple", title_size=19, line_size=17)
    co = box(c, 1330, 464, 1770, 616, "Transaction coordinator (txn.rs)",
             ["InitProducerId: epoch + 1 fences a zombie", "PrepareCommit (decision logged),", "then markers, then CompleteCommit"],
             "purple", title_size=19, line_size=17)
    zone(c, 750, 720, 1190, 1070, "Ledger sink group (group.rs, ledger.rs)", "green", size=18)
    s0 = box(c, 775, 770, 955, 860, "sink-0", ["partitions 0, 1"], "green", title_size=19, line_size=17)
    s1 = box(c, 985, 770, 1165, 860, "sink-1", ["partitions 2, 3"], "green", title_size=19, line_size=17)
    db = box(c, 775, 920, 1165, 1045, "Ledger DB, a shard per partition",
             ["(3) inbox row + ledger entry in one", "local transaction; the shard moves", "with its partition"],
             "green", title_size=19, line_size=17)
    card = box(c, 350, 730, 640, 890, "Card API (external.rs)",
               ["(4) idempotency key =", "payment id: a retried", "charge is replayed"], "amber", title_size=19, line_size=17)

    c.arrow([(cl.x1, 260), (api.x0, 260)])
    c.text_c(305, 242, "pay", 17, color=QUIET)
    c.arrow([(api.x1, 260), (pay.x0, 260)])
    c.text_c(695, 242, "pid, seq", 17, color=QUIET)
    c.arrow([(api.cx, api.y1), (api.cx, mt.y0)], color=teal, dash=True)
    c.text(api.cx + 12, 425, "exposes, logs", 17, color=teal)
    c.arrow([(pay.x1, 240), (pr.x0, 240)])
    c.text_c(1260, 222, "read", 17, color=QUIET)
    c.arrow([(pr.x0, 310), (1240, 310), (1240, 490), (ent.x1, 490)])
    c.text(1252, 384, "entries + input offset, one txn", 17, color=QUIET)
    c.arrow([(1660, pr.y1), (1660, co.y0)], dash=True)
    c.text(1672, 394, "begin, end", 17, color=QUIET)
    c.arrow([(co.x0, 560), (ent.x1, 560)], dash=True)
    c.text_c(1260, 542, "markers", 17, color=QUIET)
    c.arrow([(1012, ent.y1), (1012, 720)])
    c.text(1024, 670, "read_committed", 17, color=QUIET)
    c.arrow([(815, pay.y1), (815, 720)], color=blue)
    c.arrow([(s0.cx, s0.y1), (s0.cx, db.y0)])
    c.arrow([(s1.cx, s1.y1), (s1.cx, db.y0)])
    c.text_c(970, 890, "apply once", 17, color=QUIET)
    c.arrow([(750, 815), (card.x1, 815)])
    c.text_c(695, 797, "charge", 17, color=QUIET)
    c.arrow([(cl.cx, cl.y1), (cl.cx, 440)], color=red, dash=True)
    c.text(cl.cx + 12, 376, "resubmit", 17, color=red)
    c.arrow([(260, 740), (305, 740), (305, 350), (api.x0, 350)], color=red, dash=True)
    c.arrow([(260, 980), (db.x0, 980)], color=red, dash=True)
    c.text_c(500, 962, "same payment id: skipped", 17, color=red)

    y = 726
    for title, text in (("The HTTP service (blue line)", "runs API, payments, ledger sink and card in one process on port 18128. The "
                         "sink reads payments directly."),
                        ("The simulation (sim.rs)", "adds the transactional processor and the entries topic between payments and the "
                         "sink."),
                        ("The sink", "reads with read_committed in the service and in the end-to-end strategy, so aborted data is never "
                         "applied. It charges the card, then commits the inbox row and the ledger entry, then its "
                         "offset.")):
        c.text(1250, y, title, 18, bold=True)
        y = _para(c, 1250, y + 28, text, 510, 17) + 18
    legend(c, [("gray", "client, metrics"), ("blue", "API"), ("teal", "broker"), ("purple", "transactions"), ("green", "consumer + state"),
               ("amber", "side effect"), ("red", "what no broker stops"), ("arrow", "data"), ("arrow-blue", "HTTP service: no processor"), ("dash", "control"),
               ("dash-teal", "metrics and logs"), ("dash-red", "resubmitted payment")])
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
    zone(c, 20, 140, 1780, 656, f"1. Nine strategies, one fault schedule, {rows[0]['payments']:,} payments "
                                "(loadtest.json)", "blue")
    _para(c, 40, 176, f"{w['rate_per_s']:.0f} payments/s for {w['duration_s']} s on {w['partitions']} partitions; "
                      f"{w['request_loss_pct']:.0f}% of requests and {w['ack_loss_pct']:.0f}% of acks lost, "
                      f"{w['card_response_loss_pct']:.0f}% of card responses lost, {w['client_resubmit_pct']:.1f}% "
                      "resubmitted; a zombie producer, a broker failover, a processor crash, a sink crash and a "
                      "rebalance.", 1720)
    y = 240
    heads = [(40, "strategy", "l"), (560, "lost", "r"), (690, "duplicates", "r"), (830, "extra charges", "r"),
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
    # The split is checked by losses_and_duplicates_come_from_the_side_the_guide_names.
    c.text(40, y + 32, "At-most-once loses 941 because its producer never resends and 16 by committing first. Left with the "
                       "idempotent producer: 627 from the zombie's replacement, 336 redelivered to consumers, 41 resubmits.",
           14, color=QUIET)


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
    for x, h, a in [(40, "4,000/s, each 400 us + 50 us for the inbox", "l"), (560, "hottest load", "r"),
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
                         f"on {hot['partitions']} partitions. More partitions take the other accounts off it, but never the hot "
                         "account's own 90%: one key is ordered on one partition.", 960, 14, step=20)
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
