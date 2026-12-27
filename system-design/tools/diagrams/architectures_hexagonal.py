"""Diagrams of system-design/architectures/hexagonal (Python 3.12).

architecture: the hexagon: two driving adapters (HTTP, CLI batch) on one set of use cases, the core
              with its driven ports, the adapters behind each port (memory or sqlite3 store with
              shards, the anti-corruption layer in front of the legacy switch, two notifiers), the
              composition root that picks them by config, the import-boundary check and the
              per-port metrics; plus example 1: one script on five adapter sets.
algorithms:   (1) optimistic concurrency: a lost update and the cost of a hot account;
              (2) idempotent commands; (3) unit of work, outbox and the cross-shard commit;
              (4) the anti-corruption layer: translation, timeout plus status query, and a
              30 s outage with and without the circuit breaker.
scaling:      (1) routing by account id and a rebalance from 4 to 5 shards; (2) the virtual-clock
              load test over repository adapters and partitioning; (3) the payment port through
              the ACL during an outage; (4) the same scenario at three test layers.

Every number drawn is read from architectures/hexagonal/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "architectures/hexagonal"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _hexagon(cx, cy, rx, ry):
    """Flat-topped hexagon points (wider than tall)."""
    return [(cx - rx, cy), (cx - rx / 2, cy - ry), (cx + rx / 2, cy - ry), (cx + rx, cy), (cx + rx / 2, cy + ry),
            (cx - rx / 2, cy + ry)]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    pa = golden(PATTERN, "ports_and_adapters.json")
    c = Canvas(1446, "Hexagonal architecture: one bank core, ports on its edge, adapters outside",
               "architectures/hexagonal/ (Python 3.12, standard library). The core imports no adapter; "
               "the composition root plugs adapters into ports at startup.")
    purple = PAL["purple"][0]

    # driving side
    zone(c, 20, 130, 380, 770, "Driving adapters (call the core)", "teal", size=18)
    cl = box(c, 40, 180, 360, 270, "Apps, curl, other services", ["JSON over HTTP, Idempotency-Key"], "gray",
             title_size=19, line_size=16)
    http = box(c, 40, 320, 360, 460, "HTTP adapter", ["http_api.py on port 18123", "JSON in, status code out",
                                                      "X-Request-ID, JSON logs"], "teal", title_size=19, line_size=16)
    batch = box(c, 40, 515, 360, 595, "Partner batch file", ["examples/batch.csv"], "gray", title_size=19,
                line_size=16)
    cli = box(c, 40, 645, 360, 755, "CLI / batch adapter", ["cli.py: one JSON line per", "CSV line, same commands"],
              "teal", title_size=19, line_size=16)
    c.arrow([(cl.cx, cl.y1), (cl.cx, http.y0)])
    c.arrow([(batch.cx, batch.y1), (batch.cx, cli.y0)])

    # the hexagon, with a port on its edge for every way in and out
    cx, cy, rx, ry = 800, 450, 370, 310
    c.poly(_hexagon(cx, cy, rx, ry), PAL["blue"][1], PAL["blue"][0])
    c.text_c(cx, 180, "Core: bank/domain", 24, bold=True, color=PAL["blue"][0])
    c.text_c(cx, 212, "pure Python, no I/O, no clock, no threads", 16, color=QUIET)
    uc = box(c, 604, 248, 948, 420, "Use cases (BankService)", ["open_account, transfer, payout",
                                                                "resume_payouts, dispatch_notifications",
                                                                "retry on version conflict (8 tries)",
                                                                "replay by idempotency key"],
             "blue", title_size=19, line_size=16)
    mdl = box(c, 604, 462, 948, 586, "Model", ["Account(balance, version), Entry", "Payout, CommandRecord, Event",
                                               "commands with SHA-256 fingerprints"], "blue", title_size=19,
              line_size=16)
    imp = [i for i in pa["boundary"]["imports"] if i != "__future__"]
    c.text(680, 598, f"imports only: {imp[0]},", 16, color=QUIET)
    c.text(680, 621, ", ".join(imp[1:]), 16, color=QUIET)
    c.text(680, 644, f"AST check: {pa['boundary']['files']} files, {pa['boundary']['violations']} violations", 16,
           bold=True, color=PAL["green"][0])
    drv = chip(c, 432, 345, "driving port", "blue", size=16, h=34, pad=9)
    c.arrow([(http.x1, 362), (drv.x0, 362)])
    c.arrow([(cli.x1, 700), (402, 700), (402, 362), (drv.x0, 362)])
    c.arrow([(drv.x1, 362), (uc.x0, 362)])
    c.arrow([(uc.cx, uc.y1), (uc.cx, mdl.y0)])

    # driven side
    zone(c, 1250, 130, 1780, 770, "Driven adapters (called through ports)", "green")
    rows = [
        ("UnitOfWork port", "Store: memory or sqlite3", ["1 or N shards, CRC-32", "slot router, version checks,",
                                                         "2PC across shards"], 190, 962),
        ("PaymentGateway port", "Anti-corruption layer", ["translate, 1 s timeout,", "breaker, STAT before a",
                                                          "resumed PAY; or a fake"], 340, 1036),
        ("Notifier port", "Notifiers", ["in-memory inbox or", "JSON lines,", "dedupe by event id"], 490, 1062),
        ("Clock, IdGenerator", "System or fake clock", ["run-prefixed ids (no", "reuse after a restart)"], 630, 962),
    ]
    ports = []
    for port, title, lines, y, x in rows:
        b = box(c, 1275, y, 1570, y + 120, title, lines, "green", title_size=19, line_size=16)
        p = chip(c, x, b.cy - 17, port, "blue", size=16, h=34, pad=9)
        c.arrow([(p.x1, b.cy), (b.x0, b.cy)])
        ports.append(p)
        if title == "Anti-corruption layer":
            lg = box(c, 1630, y - 12, 1765, y + 132, "Legacy", ["switch:", "pipe text,", "major units,", "no dedupe"],
                     "gray", title_size=18, line_size=16)
            c.arrow([(b.x1, b.cy), (lg.x0, b.cy)])
    bus = 984
    c.arrow([(uc.x1, 400), (ports[1].x0, 400)])
    c.arrow([(bus, 400), (bus, ports[0].y1)])
    c.arrow([(bus, 400), (bus, 550), (ports[2].x0, 550)])
    c.arrow([(bus, 550), (bus, ports[3].y0)])

    # composition root and observability
    zone(c, 20, 840, 1780, 1040, "Outside the core", "purple")
    chk = box(c, 40, 885, 460, 1025, "python -m bank.boundary", ["parses bank/domain with ast,", "allowlist, not denylist;",
                                                                 "a violation fails the unit tests"],
              "purple", title_size=19, line_size=16)
    root = box(c, 580, 885, 1060, 1025, "Composition root: bootstrap.build(Config)", ["Config.from_env: BANK_STORE, BANK_SHARDS,",
                                                                    "BANK_PAYMENTS, BANK_NOTIFIER ...;",
                                                                    "imports every driven adapter, the core none"],
               "purple", title_size=19, line_size=16)
    obs = box(c, 1180, 885, 1760, 1025, "PortObserver wraps store, payments and notifier",
              ["port_call_duration_seconds{port, adapter}", "p50 / p95 / p99 on GET /metrics",
               "slow_port_call log line with request id"], "purple", title_size=19, line_size=16)
    c.arrow([(250, chk.y0), (250, 805), (648, 805), (648, mdl.y1)], "parses every file of the core",
            at=(449, 805),
            color=purple, label_size=17)
    c.arrow([(900, root.y0), (900, 805), (1330, 805), (1330, 770)], "creates and plugs in", at=(1115, 805),
            color=purple, dash=True, label_size=17)
    c.arrow([(root.x1, obs.cy), (obs.x0, obs.cy)], color=purple, dash=True)
    c.arrow([(1600, obs.y0), (1600, 770)], "times each call", at=(1600, 822), color=purple, label_size=17)

    # example 1
    zone(c, 20, 1130, 1780, 1332, "Example 1: one 13-command script through the CLI adapter on five adapter sets "
                                  "(chosen at startup)", "gray")
    c.arrow([(820, 1130), (820, root.y1)], "five configs", dash=True, label_size=17)
    xs = [40, 560, 860, 1100, 1300, 1500]
    for x, h in zip(xs, ["adapters", "answers", "balances alice / bob", "port calls", "SQL statements",
                         "notifications"]):
        c.text(x, 1170, h, 16, bold=True, color=QUIET)
    for i, r in enumerate(pa["runs"]):
        y = 1198 + i * 25
        same = r["same_outcomes_as_first"] and r["same_balances_as_first"]
        calls = r["port_calls"]
        cells = [r["adapters"], "same as the first" if same else "DIFFERENT",
                 f"{r['balances']['alice']:,} / {r['balances']['bob']:,}",
                 f"{calls['repository']} + {calls['payments']} + {calls['notifier']}", str(r["sql_statements"]),
                 str(r["notifications"])]
        for x, v in zip(xs, cells):
            c.text(x, y, v, 16, color=PAL["green"][0] if v == "same as the first" else INK)
    legend(c, [("blue", "core and its ports"), ("teal", "driving adapter"), ("green", "driven adapter"),
               ("gray", "outside, example run"), ("purple", "wiring, checks, metrics"), ("arrow", "call"),
               ("arrow-purple", "parses or times"), ("dash-purple", "wires at startup"), ("dash", "runs on")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _concurrency(c, con):
    zone(c, 20, 130, 880, 620, "1. Optimistic concurrency: two tellers debit 3,000 and 2,000 from 10,000", "blue")
    for i, r in enumerate(con["lost_update"]):
        y = 180 + i * 150
        bad = r["lost_update"]
        kind = "red" if bad else "green"
        c.text(40, y, r["store"], 16, bold=True, color=PAL[kind][0])
        for j, (n, ref, amount, after) in enumerate(r["ledger"]):
            chip(c, 40 + j * 270, y + 32, f"n={n} {ref} {amount:+,} = {after:,}", "gray", size=13, h=28, pad=6)
        c.text(40, y + 76, f"second commit: {r['second_commit']}; final {r['final_balance']:,} "
                           f"(expected {r['expected_balance']:,})", 15, bold=bad,
               color=PAL["red"][0] if bad else QUIET)
    c.text(40, 480, "A hot account: n debits at once, each retries on the fresh version", 16, bold=True)
    for i, r in enumerate(con["hot_account"]):
        y = 512 + i * 32
        w = r["commits_tried"] * 6
        c.text(40, y + 4, f"{r['concurrent_debits']:>2} at once", 14)
        c.rect(150, y, 150 + w, y + 24, 5, PAL["amber"][1], PAL["amber"][0], 1.6)
        c.text(160 + w, y + 4, f"commits tried {r['commits_tried']}, conflicts {r['conflicts']}, "
                               f"{r['work_per_debit']} per debit", 14, color=QUIET)


def _idempotency(c, con):
    zone(c, 900, 130, 1780, 620, "2. Idempotent commands: the key is scoped to the debited account", "teal")
    kinds = {"completed": "green", "rejected": "purple", "error": "red"}
    for i, s in enumerate(con["idempotency"]):
        y = 180 + i * 50
        kind = "teal" if s["replayed"] else kinds[s["result"]]
        c.text(920, y + 6, s["step"], 15, bold=True)
        label = s["result"] + (f" ({s['code']})" if s["code"] else "") + (", replayed" if s["replayed"] else "")
        chip(c, 1250, y, label, kind, size=14, h=32, pad=8)
    d = con["concurrent_duplicates"]
    _lines(c, 920, 440, [
        ("Same key + same body: the stored answer is replayed, money does not move again.", INK, True),
        "Same key + other body: 422, the key was reused by mistake. A rejection is stored too, so a "
        "retry gets the same answer after the balance changes.",
        (f"Two copies at the same moment: one commits, the other fails the version check of the debited account, "
         f"retries, finds the record and replays it: debits applied {d['debits_applied']}.", PAL["teal"][0], False),
    ], size=15, step=22, width=840)


def _transactions(c, tr):
    zone(c, 20, 640, 880, 1100, "3. Unit of work across ports: outbox and cross-shard commit", "green")
    for i, r in enumerate(tr["notify"]):
        y = 690 + i * 64
        bad = r["about_transfers_that_never_happened"] > 0
        kind = "red" if bad else "green"
        c.text(40, y + 6, r["mode"], 15, bold=True)
        chip(c, 400, y, f"{r['notifications']} notifications", "gray", size=14, h=32, pad=8)
        chip(c, 590, y, f"{r['about_transfers_that_never_happened']} about rolled-back work", kind, size=14, h=32,
             pad=8)
    c.text(40, 828, "The first attempt lost a version race and was rolled back; its texts had already gone out.", 14,
           color=QUIET)
    c.text(40, 870, "A transfer whose accounts live on two shards", 16, bold=True)
    for i, r in enumerate(tr["cross_shard"]):
        y = 900 + i * 40
        bad = r["money_lost"] > 0
        c.text(40, y + 6, f"{r['backend']}, {r['commit']}", 14)
        chip(c, 560, y, f"money {r['money_before']:,} -> {r['money_after']:,}", "red" if bad else "green", size=14,
             h=30, pad=8)
    c.text(40, 1056, "Shard by shard: the debit stays, the credit is refused. In-process 2PC: prepare all, then "
                     "commit all.", 14, color=QUIET)
    c.text(40, 1076, "A crash between the two commits: the first shard also holds a redo record, and the next start "
                     "finishes the transfer.", 14, color=QUIET)


def _acl(c, ac):
    zone(c, 900, 640, 1780, 1100, "4. Anti-corruption layer in front of the legacy switch", "amber")
    for i, r in enumerate(ac["translations"][:4]):
        y = 684 + i * 30
        c.text(920, y, r["domain"], 13)
        c.text(1150, y, r["legacy_request"], 13, mono=True)
        c.text(1490, y, r["domain_outcome"].split("(")[0], 13, color=QUIET)
    for i, r in enumerate(ac["timeout_then_resume"]):
        y = 812 + i * 30
        bad = r["double_payout"]
        c.text(920, y, f"slow PAY timed out, then resumed {'with' if r['status_query_before_retry'] else 'without'} "
                       f"STAT: paid out {r['paid_out']:,} for a debit of {r['debited']:,}", 14, bold=bad,
               color=PAL["red"][0] if bad else INK)
    # breaker timeline: payouts every 0.5 s for 60 s, switch hangs from 10 s to 40 s
    x0, x1, t1 = 1050, 1750, 60.0

    def px(t):
        return x0 + t / t1 * (x1 - x0)

    c.rect(px(10), 880, px(40), 1010, 4, PAL["red"][1])
    c.text_c(px(25), 884, "switch hangs (30 s)", 13, color=PAL["red"][0])
    for i, r in enumerate(ac["breaker"]):
        y = 920 + i * 50
        c.text(920, y - 8, f"breaker {'on' if r['breaker'] else 'off'}", 14, bold=True)
        c.line([(x0, y), (x1, y)], LIGHT, 2)
        for t, kind, reason, _ms in r["timeline"]:
            col = PAL["green"][0] if kind == "completed" else (PAL["amber"][0] if reason == "circuit_open"
                                                                else PAL["red"][0])
            c.circle(px(t), y, 3.5, col)
        c.text(920, y + 12, f"{r['seconds_waited_during_outage']:.0f} s waited", 13, color=QUIET)
    for t in (0, 10, 20, 30, 40, 50, 60):
        c.text_c(px(t), 1030, f"{t} s", 12, color=QUIET)
    on = ac["breaker"][1]
    c.text(920, 1060, f"Breaker on: {on['rejected_by_breaker']} rejected at once (amber), "
                      f"{on['switch_calls_during_outage']} calls waited the timeout (red); all resumed, "
                      f"{on['double_payouts']} double payouts.", 14, color=QUIET)


def algorithms() -> Canvas:
    con = golden(PATTERN, "concurrency.json")
    tr = golden(PATTERN, "transactions.json")
    ac = golden(PATTERN, "anti_corruption.json")
    c = Canvas(1190, "How the core stays correct: versions, keys, outbox, 2PC and the ACL",
               "architectures/hexagonal/ (Python 3.12). Numbers from concurrency.json, transactions.json and "
               "anti_corruption.json.")
    _concurrency(c, con)
    _idempotency(c, con)
    _transactions(c, tr)
    _acl(c, ac)
    legend(c, [("green", "correct or completed"), ("teal", "replayed"), ("amber", "retried or rejected at once"),
               ("red", "lost money, phantom text or double payout"), ("purple", "rejected"),
               ("gray", "ledger row or count")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _routing(c, sh):
    r = sh["runs"][1]
    zone(c, 20, 130, 880, 560, "1. Shard by account id: CRC-32 to 64 slots, slot table to shards", "blue")
    for j, (label, counts) in enumerate((("4 shards", r["accounts_per_shard_4"]),
                                         ("after add_shard", r["add_shard"]["accounts_per_shard"]))):
        y = 180 + j * 60
        c.text(40, y + 6, label, 15, bold=True)
        x = 200
        for s, n in enumerate(counts):
            w = n * 2.6
            kind = "green" if s == 4 else "blue"
            c.rect(x, y, x + w, y + 32, 6, PAL[kind][1], PAL[kind][0], 1.6)
            c.text_c(x + w / 2, y + 16, f"s{s}: {n}", 13)
            x += w + 8
    a = r["add_shard"]
    rr = r["retries_after_rebalance"]
    _lines(c, 40, 310, [
        (f"Adding a shard moved {a['slots_moved']} slots: {a['accounts_moved']} of {r['accounts']} accounts with "
         f"all their rows ({a['rows_moved']} ledger entries, keys, payouts, outbox events).", INK, False),
        (f"Then {rr['retried']} earlier transfers were retried: {rr['replayed']} replayed, {rr['ran_again']} ran "
         f"again. The service object was the same before and after.", PAL["teal"][0], True),
        (f"{r['cross_shard_transfers']} of {r['transfers']} random transfers crossed shards: each one is a "
         f"two-shard commit.", QUIET, False),
    ], size=15, step=22, width=830)
    h = r["hot_account"]
    c.text(40, 428, f"Hot account {h['account']} ({h['share_of_transfers']:.0%} of transfers): commits per shard",
           15, bold=True)
    for j, (label, counts, share) in enumerate((("before", h["commits_per_shard_before"], h["busiest_share_before"]),
                                                ("own shard", h["commits_per_shard_after"],
                                                 h["busiest_share_after"]))):
        y = 460 + j * 46
        c.text(40, y + 6, label, 14)
        x = 160
        for s, n in enumerate(counts):
            w = n * 0.72
            kind = "red" if n == max(counts) and share > 0.5 else ("green" if s == 5 else "blue")
            c.rect(x, y, x + w, y + 30, 5, PAL[kind][1], PAL[kind][0], 1.4)
            c.text_c(x + w / 2, y + 15, str(n), 12)
            x += w + 6
        c.text(x + 10, y + 6, f"busiest share {share}", 14, color=QUIET)


def _partitioning(c, sim):
    rows = sim["partitioning"]
    cfg = rows[0]["config"]
    zone(c, 900, 130, 1780, 560, f"2. Load on a virtual clock: {cfg['rate_per_s']:,.0f} req/s, "
                                 f"{cfg['hot_share']:.0%} of debits on {cfg['hot_accounts']} accounts", "teal")
    heads = [(920, "repository adapter"), (1250, "done/s"), (1340, "p99"), (1440, "busiest shard load")]
    for x, t in heads:
        c.text(x, 172, t, 14, bold=True, color=PAL["teal"][0])
    full = 150
    for i, r in enumerate(rows):
        y = 206 + i * 44
        load = r["busiest_shard_load"]
        kind = "red" if load > 1 else "amber" if load > 0.6 else "green"
        c.text(920, y + 4, r["config"]["name"].replace(", add a 5th at 2.5 s", " + 1 at 2.5 s"), 14, bold=True)
        c.text(1250, y + 4, f"{r['throughput_per_s']:,.0f}", 14)
        p99 = r["latency_ms"]["p99"]
        c.text(1340, y + 4, f"{p99:,.0f} ms", 14, bold=p99 > 500, color=PAL["red"][0] if p99 > 500 else INK)
        w = min(load, 1.4) * full
        c.rect(1440, y, 1440 + max(w, 3), y + 26, 5, PAL[kind][1], PAL[kind][0], 1.4)
        c.text(1440 + max(w, 3) + 8, y + 4, f"{load:.2f}", 14, bold=True, color=PAL[kind][0])
    c.line([(1440 + full, 196), (1440 + full, 420)], LIGHT, 2)
    one, four = rows[1], rows[2]
    _lines(c, 920, 440, [
        (f"One sqlite shard needs {one['busiest_shard_load']:.2f}x its time: requests queue for workers "
         f"(p99 {one['queued_for_worker_ms']['p99']:,.0f} ms queued). Four shards fix it, but "
         f"{four['cross_shard_share']:.0%} of transfers then pay a two-shard commit.", QUIET, False),
        ("Same core, same use cases in every row: only the repository adapter and its shard count change.",
         INK, True),
    ], size=14, step=21, width=840)


def _payments(c, sim):
    rows = sim["anti_corruption"]
    cfg = rows[0]["config"]
    zone(c, 20, 580, 1780, 900, f"3. Payment port through the ACL at {cfg['rate_per_s']:,.0f} req/s: the switch "
                                f"hangs from {cfg['outage'][0]:.0f} s to {cfg['outage'][1]:.0f} s, "
                                f"{cfg['legacy_slow_prob']:.0%} of calls are slow but processed", "amber")
    heads = [(40, "configuration"), (560, "done/s"), (660, "transfer p99"), (800, "payments p99"),
             (950, "rejected at once"), (1110, "drained"), (1210, "double payouts"),
             (1360, "transfer p99, log scale (1 ms to 100 s)")]
    for x, t in heads:
        c.text(x, 622, t, 14, bold=True, color=PAL["amber"][0])
    lo, hi = 0.0, 5.0

    def px(ms):
        return 1360 + (math.log10(min(max(ms, 1), 100_000)) - lo) / (hi - lo) * 400

    for i, r in enumerate(rows):
        y = 656 + i * 40
        tp = r["transfer_latency_ms"]["p99"]
        drained = r["payouts_drained_after_s"]
        cells = [(40, r["config"]["name"], True, INK), (560, f"{r['throughput_per_s']:,.0f}", False, INK),
                 (660, f"{tp:,.0f} ms", tp > 500, PAL["red"][0] if tp > 500 else INK),
                 (800, f"{r['ports']['payments']['p99_ms']:,.0f} ms", False, INK),
                 (950, f"{r['breaker_rejected']:,}", False, INK),
                 (1110, "never" if drained is None else f"{drained:.1f} s", False, INK),
                 (1210, str(r["double_payouts"]), r["double_payouts"] > 0,
                  PAL["red"][0] if r["double_payouts"] else INK)]
        for x, s, bold, col in cells:
            c.text(x, y, s, 14, bold=bold, color=col)
        c.line([(1360, y + 9), (1760, y + 9)], LIGHT, 2)
        kind = "red" if tp > 500 else "amber" if tp > 100 else "green"
        c.circle(px(tp), y + 9, 7, PAL[kind][0])
    for ms, label in ((1, "1 ms"), (100, "100 ms"), (10_000, "10 s")):
        c.text_c(px(ms), 818, label, 12, color=QUIET)
    nt, br = rows[0], rows[2]
    opened = br["breaker_transitions"][0][0]
    c.text(40, 852, f"Without a timeout every worker ends up waiting on the switch, so transfers (which never call it) "
                    f"wait too: {nt['transfer_latency_ms']['p99']:,.0f} ms.", 14, color=QUIET)
    c.text(40, 874, f"The breaker opens at {opened:.2f} s, after the first 1 s timeouts: transfers stall once, for "
                    f"less than one timeout (p99 {br['transfer_latency_ms']['p99']:,.0f} ms). A worker pool of their "
                    f"own for payouts would remove that too.", 14, color=QUIET)


def _pyramid(c, tp, sim):
    zone(c, 20, 920, 1780, 1250, "4. One scenario at three test layers, and the cost per port in the load test",
         "purple")
    layers = tp["layers"]
    base_y, h = 1200, 80
    for i, r in enumerate(layers):
        y1 = base_y - i * h
        half = 330 - i * 100
        cxp = 380
        c.poly([(cxp - half, y1), (cxp + half, y1), (cxp + half - 100, y1 - h + 6), (cxp - half + 100, y1 - h + 6)],
               PAL["purple"][1], PAL["purple"][0])
        c.text_c(cxp, y1 - h / 2 - 8, r["layer"], 15, bold=True)
        c.text_c(cxp, y1 - h / 2 + 14, f"SQL {r['sql_statements']}, HTTP {r['http_round_trips']}", 13, color=QUIET)
    _lines(c, 760, 966, [
        (f"Same {layers[0]['port_calls']} port calls at every layer; what changes is what runs behind the ports.",
         INK, True),
        "Unit: core + in-memory adapters, no threads. Contract: the same calls on sqlite3, and every adapter of a "
        "port passes one shared suite. End to end: real HTTP on a free port. make load-test times each layer on "
        "your machine (README).",
    ], size=14, step=21, width=1000)
    row = sim["partitioning"][2]
    c.text(760, 1080, f"p99 per port, {row['config']['name']} (virtual clock):", 15, bold=True)
    for i, (port, p) in enumerate(sorted(row["ports"].items())):
        chip(c, 760 + i * 330, 1112, f"{port} ({p['adapter']}): {p['p99_ms']:,.2f} ms", "purple", size=14, h=32,
             pad=8)
    c.text(760, 1170, "The repository tail is the shard queue; payments is the legacy switch's latency.", 14,
           color=QUIET)


def scaling() -> Canvas:
    sh = golden(PATTERN, "sharding.json")
    sim = golden(PATTERN, "load_simulation.json")
    tp = golden(PATTERN, "testing_pyramid.json")
    c = Canvas(1340, "Hexagonal at scale: shards behind the port, a guarded payment port, cheap tests",
               "architectures/hexagonal/ (Python 3.12). Numbers from sharding.json, load_simulation.json "
               "(virtual clock, deterministic) and testing_pyramid.json.")
    _routing(c, sh)
    _partitioning(c, sim)
    _payments(c, sim)
    _pyramid(c, tp, sim)
    legend(c, [("blue", "shard"), ("green", "new shard or healthy"), ("amber", "busy"),
               ("red", "overloaded, hot or unsafe"), ("teal", "replayed"), ("purple", "test layer or port")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
_ = (WHITE,)
