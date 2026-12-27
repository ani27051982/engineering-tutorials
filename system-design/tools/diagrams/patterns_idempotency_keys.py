"""Diagrams of system-design/patterns/idempotency-keys (Python 3.12).

architecture: a client with retries, the HTTP API, the slot router, a shard holding the key row
              next to the account and transfer rows, the external rail with its own downstream
              key, the recovery worker, /metrics, the claim outcomes and the four phases.
algorithms:   (1) one key from first use to expiry; (2) a crash before every step and who
              finishes it; (3) concurrent duplicates (reject vs wait) and the replica race;
              (4) consumer-side dedupe windows against a conditional update.
scaling:      (1) where the key lives (colocated, separate, two-phase) against crashes;
              (2) a rebalance from 4 to 5 shards with and without the keys; (3) the
              virtual-clock load test with and without keys; (4) partitioning, a hot client
              and a retry storm.

The measured numbers in algorithms and scaling are read from
patterns/idempotency-keys/tests/regression/golden/; settings (lease, slots, port) are typed here.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "patterns/idempotency-keys"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _status_kind(status: int, replayed: bool = False) -> str:
    if status == 201:
        return "teal" if replayed else "green"
    if status in (409, 503):
        return "amber"
    if status == 402 or status == 404:
        return "purple"
    return "red"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1240, "Idempotency keys: one transfer, one key row, four phases",
               "patterns/idempotency-keys/ (Python 3.12, standard library). POST /transfers with an "
               "Idempotency-Key; the key row lives on the same shard as the account it protects.")
    cl = box(c, 30, 130, 290, 290, "Client", ["Idempotency-Key: k1", "X-Client-Id: acme", "timeout 800 ms, retry",
                                              "with jittered backoff"], "gray", title_size=20, line_size=16)
    api = box(c, 30, 372, 290, 510, "HTTP API", ["http_api.py: headers,", "X-Request-ID, JSON logs,", "port 18106"],
              "blue", title_size=20, line_size=16)
    c.arrow([(110, cl.y1), (110, api.y0)])
    c.text(98, 320, "POST", 17, color=QUIET, anchor="r")
    c.arrow([(210, api.y0), (210, cl.y1)])
    c.text(222, 320, "answer", 17, color=QUIET)
    _lines(c, 390, 138, [
        ("A crash between two steps leaves the key in progress at its last recovery point.", PAL["red"][0], True),
        "A transient rail failure releases the lease and answers 503 (not stored). The retry or the worker "
        "resumes at transfer_created, and the rail's own key makes the second call a no-op.",
    ], size=16, step=24, width=440)

    rail = box(c, 880, 130, 1240, 254, "External payment rail", ["moves money: cannot be rolled back",
                                                                "dedupes by transfer id (its own key)",
                                                                "may be slow, refuse (503) or decline"],
               "gray", title_size=20, line_size=16)
    met = box(c, 1280, 130, 1500, 254, "GET /metrics", ["replays, conflicts,", "keys stored, bytes,",
                                                        "recovered, fenced"], "purple", title_size=20, line_size=16)
    wk = box(c, 1540, 130, 1770, 254, "Recovery worker", ["every 1 s: take over", "keys whose lease",
                                                          "expired; purge TTL"], "amber", title_size=20, line_size=16)

    # The service: four transactions around one external call ---------------------------
    zone(c, 370, 336, 1770, 536, "TransferService (service.py): four phases, one rail call", "blue")
    steps = [("tx 1: claim", ["fingerprint the body,", "key row, point started"]),
             ("tx 2: local work", ["debit, insert transfer,", "point transfer_created"]),
             ("rail call", ["send(transfer id),", "no transaction open"]),
             ("tx 3: record", ["rail answer on transfer,", "point rail_sent"]),
             ("tx 4: finish", ["succeeded or refund,", "store status + bytes"])]
    w, gap, st = 222, 60, []
    for i, (title, sub) in enumerate(steps):
        x = 390 + i * (w + gap)
        st.append(box(c, x, 394, x + w, 488, title, sub, "gray" if title == "rail call" else "blue", title_size=19,
                      line_size=16))
        if i:
            c.arrow([(st[i - 1].x1, 441), (x, 441)])
            c.text_c(x - gap / 2, 462, "crash", 16, color=PAL["red"][0])
    c.arrow([(api.x1, 441), (st[0].x0, 441)])
    c.arrow([(1035, 394), (1035, rail.y1)])
    c.text(1023, 290, "send", 17, color=QUIET, anchor="r")
    c.arrow([(1095, rail.y1), (1095, 394)])
    c.text(1107, 290, "accepted or declined", 17, color=QUIET)
    c.arrow([(met.cx, 336), (met.cx, met.y1)], dash=True)
    c.text(met.cx + 12, 290, "counts", 17, color=QUIET)
    c.arrow([(wk.cx, wk.y1), (wk.cx, 336)], dash=True)
    c.text(wk.cx + 12, 274, "recover():", 17, color=QUIET)
    c.text(wk.cx + 12, 298, "resume", 17, color=QUIET)

    # What the claim can find --------------------------------------------------------
    zone(c, 30, 620, 640, 1124, "Claim outcomes (one compare-and-set)", "blue")
    outs = [("key absent or past its TTL", "green", "insert it in_progress, lease 30 s, token 1, then go on to tx 2"),
            ("finished, same fingerprint", "teal", "replay the stored status and exact bytes, run nothing"),
            ("other fingerprint", "red", "422, run nothing"),
            ("in progress, leased", "amber", "409 with Retry-After: 1, or wait for the first answer"),
            ("in progress, lease expired", "amber", "take over: token + 1, resume at its recovery point")]
    for i, (state, kind, answer) in enumerate(outs):
        chip(c, 50, 666 + i * 90, state, kind, size=17, h=34, pad=10)
        c.text(60, 706 + i * 90, answer, 16, color=QUIET)
    c.arrow([(520, 620), (520, st[0].y1)], color=PAL["blue"][0], dash=True)

    # The data ------------------------------------------------------------------------
    rt = box(c, 700, 620, 1770, 692, "Slot router (cluster.py)",
             ["CRC-32 of the client id, 64 slots, slot table: every row of one client is on one shard"], "blue",
             title_size=20, line_size=16)
    c.line([(580, st[0].y1), (580, 576), (st[4].cx, 576), (st[4].cx, st[4].y1)])
    for b in (st[1], st[3]):
        c.line([(b.cx, b.y1), (b.cx, 576)])
    c.arrow([(rt.cx, 576), (rt.cx, rt.y0)])
    c.text(rt.cx + 14, 586, "every transaction", 17, color=QUIET)
    zone(c, 700, 750, 1770, 1124, "One shard (one lock, atomic transactions)", "green")
    c.arrow([(rt.cx, rt.y1), (rt.cx, 750)])
    c.text(rt.cx + 14, 710, "route by client", 17, color=QUIET)
    box(c, 720, 796, 1220, 986, "keys  (client, key)", ["fingerprint (SHA-256 of the request)",
                                                      "status: in_progress, completed, failed",
                                                      "recovery point, transfer id",
                                                      "response: status + exact bytes",
                                                      "lease token, locked_until, expires_at"],
        "green", title_size=19, line_size=16)
    box(c, 1250, 796, 1750, 881, "accounts  (client, account)", ["balance in cents, version"], "green",
        title_size=19, line_size=16)
    box(c, 1250, 901, 1750, 986, "transfers  (transfer id)", ["pending, sent, succeeded, failed"], "green",
        title_size=19, line_size=16)
    _lines(c, 720, 1002, [
        ("Debit, transfer row and recovery point commit together, so a crash can only fall between whole commits.",
         INK, True),
        "Keys, accounts and transfers of a client move together when a shard is added. Other shards: same tables "
        "for other clients. A partial index lists the keys still in progress.",
    ], size=16, step=24, width=1030)
    legend(c, [("blue", "service code"), ("green", "stored rows, new key"), ("teal", "replay"),
               ("amber", "in progress, recovery"), ("red", "refused"), ("purple", "metrics"),
               ("gray", "outside the db"), ("arrow", "call"), ("dash", "background"),
               ("dash-blue", "detail of tx 1")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _lifecycle(c, kl):
    zone(c, 20, 140, 1040, 720, "1. One key from first use to expiry (key_lifecycle.json)", "blue")
    for x, h in ((40, "request"), (440, "client"), (530, "key"), (590, "answer"), (800, "payouts"),
                 (900, "balance")):
        c.text(x, 180, h, 15, bold=True, color=PAL["blue"][0])
    for i, s in enumerate(kl["steps"]):
        y = 212 + i * 40
        c.text(40, y + 5, s["step"], 15)
        c.text(440, y + 5, s["client"], 15, color=QUIET)
        c.text(530, y + 5, s["key"], 15, color=QUIET, mono=True)
        label = f"{s['status']} " + ("replay" if s["replayed"] else s["error"].replace("idempotency_", "").replace("_", " ") if s["error"]
                                     else s["transfer"])
        chip(c, 590, y, label if len(label) < 25 else label[:22] + "...", _status_kind(s["status"], s["replayed"]),
             size=13, h=28, pad=8)
        c.text(820, y + 5, str(s["payouts"]), 15, bold=True)
        c.text(900, y + 5, f"{s['balance']:,}", 15)
    _lines(c, 40, 620, [
        (f"Replays are byte-identical, even after the transfer became \"{kl['transfer_now']}\". A key row "
         f"takes about {kl['key_bytes']} bytes. After the 24 h TTL the key is gone and the same request pays "
         "again: the TTL must outlast every retry.", QUIET, False),
    ], size=15, step=22, width=980)


def _crashes(c, cr):
    zone(c, 1060, 140, 1780, 720, "2. A crash before every step (crash_recovery.json)", "amber")
    for x, h in ((1080, "crash before"), (1300, "key left at"), (1480, "then"), (1640, "payouts")):
        c.text(x, 180, h, 15, bold=True, color=PAL["amber"][0])
    rows = cr["rows"]
    for i, r in enumerate(rows):
        y = 212 + i * 34
        if r["finisher"] == "client retry":
            c.text(1080, y + 4, r["crash"].replace("before_", ""), 15, bold=True)
            c.text(1300, y + 4, r["left_at"], 15, color=QUIET)
        who = "retry" if r["finisher"] == "client retry" else "worker"
        chip(c, 1480, y, f"{who}: {r['final_status']}" + (" replay" if r["final_replayed"] else ""),
             "teal" if r["final_replayed"] else "green", size=13, h=28, pad=8)
        c.text(1660, y + 4, str(r["payouts"]), 15, bold=True, color=PAL["green"][0])
    t, f, nd = cr["transient_rail_failure"], cr["fencing"], cr["rail_without_downstream_key"]
    _lines(c, 1080, 500, [
        ("Within the lease every retry gets 409; after it, the retry or the worker resumes.", QUIET, False),
        (f"Rail down once: {t['first']}, key left at {t['left_at']}, retry {t['retry']}, {t['payouts']} payout.",
         QUIET, False),
        (f"Stalled holder woke after a takeover: {f['stalled_request_on_wake']}.", QUIET, False),
        (f"Rail without a downstream key, crash before recording: {nd['payouts']} payouts.", PAL["red"][0], True),
    ], size=15, step=22, width=680)


def _duplicates(c, cd):
    zone(c, 20, 740, 1040, 1160, "3. Five requests, one key, the first inside the rail call", "purple")
    for j, policy in enumerate(("reject", "wait")):
        d = cd[policy]
        y = 790 + j * 70
        c.text(40, y + 6, f"conflict_policy=\"{policy}\"", 16, bold=True)
        x = 330
        for i, st in enumerate(d["statuses"]):
            replay = policy == "wait" and i > 0
            b = chip(c, x, y, f"{st}" + (" replay" if replay else ""), _status_kind(st, replay), size=14, h=30,
                     pad=8)
            x = b.x1 + 10
        c.text(x + 10, y + 6, f"{d['payouts']} payout", 15, color=QUIET)
    race = cd["replica_race"]
    ran = race["requests_that_ran"]
    _lines(c, 40, 950, [
        ("Reject answers at once with Retry-After; wait holds the connection and returns the first answer.",
         QUIET, False),
        (f"Claim checked on a replica {race['lag_ms']:g} ms behind, duplicates {race['gap_ms']:g} ms apart: "
         f"{ran['check_then_insert_on_replica']} ran.", PAL["red"][0], True),
        (f"Compare-and-set on the primary: {ran['compare_and_set_on_primary']} ran.", PAL["green"][0], True),
        "The claim must be linearizable per key: one leader, insert-if-absent in one transaction.",
    ], size=15, step=22, width=980)


def _consumers(c, cc):
    zone(c, 1060, 740, 1780, 1160, "4. Consumer side: one stream, five consumers", "teal")
    c.text(1080, 780, f"{cc['messages']:,} messages, {cc['deliveries']:,} deliveries ({cc['duplicates']} "
                      "duplicates, some 10 to 30 min late)", 15, color=QUIET)
    c.text(1080, 812, "double effects", 15, bold=True, color=PAL["teal"][0])
    c.text(1560, 812, "rows kept", 15, bold=True, color=PAL["teal"][0])
    short = {"naive (no dedupe)": "naive", "dedupe table, window 10 s": "dedupe 10 s",
             "dedupe table, window 5 min": "dedupe 5 min", "dedupe table, window 1 h": "dedupe 1 h",
             "conditional update on the account's sequence": "conditional update"}
    peak = max(r["double_effects"] for r in cc["consumers"]) or 1
    rows_peak = max(r["max_rows"] for r in cc["consumers"]) or 1
    for i, r in enumerate(cc["consumers"]):
        y = 846 + i * 46
        c.text(1080, y + 4, short[r["consumer"]], 15, bold=True)
        n = r["double_effects"]
        kind = "red" if n else "green"
        w = max(3, 170 * n / peak)
        c.rect(1250, y, 1250 + w, y + 26, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(1250 + w + 8, y + 4, str(n), 15, bold=True, color=PAL[kind][0])
        rw = max(3, 110 * math.log10(r["max_rows"] + 1) / math.log10(rows_peak + 1))
        c.rect(1560, y, 1560 + rw, y + 26, 5, PAL["gray"][1], PAL["gray"][0], 1.6)
        c.text(1560 + rw + 8, y + 4, f"{r['max_rows']:,}", 15, color=QUIET)
    c.text(1080, 1084, "Window shorter than the latest redelivery: duplicates get through. The conditional", 14,
           color=QUIET)
    c.text(1080, 1106, "update (apply seq n only if the row is at n - 1) keeps one integer per account.", 14,
           color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1250, "Idempotency keys: replay, conflicts, crashes, consumers",
               "Every row is a worked example from patterns/idempotency-keys/tests/regression/golden/ "
               "(make golden).")
    _lifecycle(c, golden(PATTERN, "key_lifecycle.json"))
    _crashes(c, golden(PATTERN, "crash_recovery.json"))
    _duplicates(c, golden(PATTERN, "concurrent_duplicates.json"))
    _consumers(c, golden(PATTERN, "consumer_dedupe.json"))
    legend(c, [("green", "made once"), ("teal", "replayed bytes"), ("amber", "409 or 503: retry"),
               ("purple", "stored failure (402, 404)"), ("red", "refused or double effect"),
               ("gray", "storage")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _placement(c, sh):
    zone(c, 20, 140, 880, 600, "1. Where the key lives, against a crash at each point", "blue")
    names = {"colocated": "same shard as the account", "separate_naive": "own shard, two commits",
             "separate_two_phase": "own shard, two-phase intent"}
    points = ["none", "after_claim", "after_debit", "after_mark"]
    c.text(40, 180, "debits after the retry", 15, bold=True, color=PAL["blue"][0])
    for j, p in enumerate(points):
        c.text_c(400 + j * 110, 190, p.replace("_", " "), 14, bold=True, color=PAL["blue"][0])
    c.text_c(820, 190, "tx", 14, bold=True, color=PAL["blue"][0])
    rows = {}
    for r in sh["placement"]:
        rows.setdefault(r["strategy"], {})[r["crash_at"]] = r
    for i, (strategy, label) in enumerate(names.items()):
        y = 230 + i * 60
        c.text(40, y + 6, label, 15, bold=True)
        for j, p in enumerate(points):
            d = rows[strategy][p]["debits"]
            kind = "green" if d == 1 else "red"
            c.circle(400 + j * 110, y + 16, 17, PAL[kind][1], PAL[kind][0], 2)
            c.text_c(400 + j * 110, y + 16, str(d), 16, bold=True, color=PAL[kind][0])
        c.text_c(820, y + 16, str(rows[strategy]["none"]["transactions"]), 15, color=QUIET)
    _lines(c, 40, 420, [
        ("Same shard: debit, transfer row and recovery point commit in one transaction, so the retry resumes "
         "from the truth.", QUIET, False),
        ("Own shard: the debit commits on one database and the recovery point on another; a crash between "
         "them debits twice.", PAL["red"][0], True),
        ("Two-phase: store the transfer id with the claim, apply it with a uniqueness check: one more round "
         "trip, no double debit.", QUIET, False),
    ], size=15, step=22, width=820)


def _rebalance(c, sh):
    zone(c, 900, 140, 1780, 600, "2. Adding a fifth shard: slots move, keys move with them", "green")
    good = sh["rebalance"]["keys moved with accounts"]
    bad = sh["rebalance"]["accounts moved, keys left behind"]
    for j, (title, counts) in enumerate((("before", good["slots_per_shard_before"]),
                                         ("after", good["slots_per_shard_after"]))):
        y = 186 + j * 70
        c.text(920, y + 8, title, 15, bold=True)
        x = 1000
        for s, n in enumerate(counts):
            w = n * 8
            kind = "green" if s == 4 else "blue"
            c.rect(x, y, x + w, y + 34, 6, PAL[kind][1], PAL[kind][0], 1.6)
            c.text_c(x + w / 2, y + 17, f"s{s}: {n}", 13, color=INK)
            x += w + 10
    c.text(920, 336, f"{good['slots_moved']} of 64 slots and {good['clients_moved']} of 200 clients moved; then "
                     f"every client retried both keys ({good['retries']} retries).", 15, color=QUIET)
    for j, (label, r, kind) in enumerate((("keys moved with accounts", good, "green"),
                                          ("accounts moved, keys left behind", bad, "red"))):
        y = 386 + j * 90
        c.text(920, y, label, 16, bold=True, color=PAL[kind][0])
        chip(c, 920, y + 30, f"{r['replayed']} replayed", "teal", size=14, h=30, pad=8)
        chip(c, 1090, y + 30, f"{r['ran_again']} ran again", kind if r["ran_again"] else "green", size=14, h=30,
             pad=8)
        chip(c, 1260, y + 30, f"{r['extra_payouts']} extra payouts", kind if r["extra_payouts"] else "green",
             size=14, h=30, pad=8)


def _load(c, sim):
    rows = sim["correctness"]
    cfg = rows[1]["config"]
    zone(c, 20, 620, 1780, 1010,
         f"3. Load test on a virtual clock: {rows[1]['intents']:,} transfers at {cfg['rate_per_s']:.0f}/s, "
         f"{cfg['drop_response']:.0%} responses lost, {cfg['crash_prob']:.1%} crash per step, "
         f"{cfg['rail_slow_prob']:.0%} slow rail calls", "teal")
    cols = [(40, "configuration"), (560, "double"), (650, "stuck"), (740, "replays"), (840, "409s"),
            (920, "p50"), (1000, "p95"), (1090, "p99"), (1190, "keys GB/day")]
    for x, h in cols:
        c.text(x, 664, h, 15, bold=True, color=PAL["teal"][0])
    c.text(1350, 664, "client latency, log scale", 15, bold=True, color=PAL["teal"][0])
    lo, hi = math.log10(10), math.log10(10_000)

    def px(ms):
        return 1350 + (math.log10(min(max(ms, 10), 10_000)) - lo) / (hi - lo) * 400

    for i, r in enumerate(rows):
        y = 700 + i * 46
        lat = r["latency_ms"]
        cells = [r["config"]["name"], str(r["double_effects"]), str(r["stuck_unfinished"]), f"{r['replays']:,}",
                 f"{r['conflicts_409']:,}", f"{lat['p50']:,.0f}", f"{lat['p95']:,.0f}", f"{lat['p99']:,.0f}",
                 f"{r['key_storage_gb_per_day']:.1f}"]
        bad = {560: r["double_effects"] > 0, 650: r["stuck_unfinished"] > 0}
        for (x, _), v in zip(cols, cells):
            kw = {"color": PAL["red"][0]} if bad.get(x) else {}
            c.text(x, y, v, 15, bold=(x == 40 or bad.get(x, False)), **kw)
        c.line([(1350, y + 10), (1750, y + 10)], LIGHT, 2)
        for ms, kind in zip((lat["p50"], lat["p95"], lat["p99"]), ("green", "amber", "red")):
            c.circle(px(ms), y + 10, 7, PAL[kind][0])
    for ms, label in ((10, "10 ms"), (100, "100 ms"), (1_000, "1 s"), (10_000, "10 s")):
        c.text_c(px(ms), 896, label, 13, color=QUIET)
    no, keys = rows[0], rows[1]
    retries = no["attempts"] - no["intents"]
    _lines(c, 40, 922, [
        (f"Without keys most retries after a lost response or a timeout paid again: {no['double_effects']} double "
         f"payouts from {retries} retries. With keys: 0, at the price of a longer tail (a crashed request waits for its "
         f"{cfg['lease_ms'] / 1000:g} s lease) and {keys['key_bytes_avg']:.0f} bytes per key. Markers: green p50, "
         "amber p95, red p99.", QUIET, False),
    ], size=15, step=22, width=1700)


def _partitions(c, sim):
    rows = sim["partitioning"]
    zone(c, 20, 1030, 1780, 1400, "4. Partitioning at 1,000 transfers/s, one client sends 15%: busiest shard "
                                  "(work per second) and what the clients saw", "purple")
    c.text(40, 1074, "configuration", 15, bold=True, color=PAL["purple"][0])
    c.text(560, 1074, "busiest shard (1.0 = full)", 15, bold=True, color=PAL["purple"][0])
    c.text(1190, 1074, "gave up", 15, bold=True, color=PAL["purple"][0])
    c.text(1300, 1074, "tries", 15, bold=True, color=PAL["purple"][0])
    c.text(1390, 1074, "fenced", 15, bold=True, color=PAL["purple"][0])
    c.text(1500, 1074, "p99", 15, bold=True, color=PAL["purple"][0])
    full = 130
    for i, r in enumerate(rows):
        y = 1110 + i * 44
        u = r["busiest_shard_utilisation"]
        kind = "red" if u > 1 else "amber" if u > 0.7 else "green"
        c.text(40, y + 4, r["config"]["name"], 15, bold=True)
        w = min(u, 4.0) * full
        c.rect(560, y, 560 + max(w, 3), y + 26, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(560 + max(w, 3) + 8, y + 4, f"{u:.2f}", 15, bold=True, color=PAL[kind][0])
        gave = r["gave_up"]
        c.text(1190, y + 4, f"{gave:,}", 15, bold=gave > 100, color=PAL["red"][0] if gave > 100 else INK)
        c.text(1300, y + 4, f"{r['attempts_per_intent']:.2f}", 15)
        c.text(1390, y + 4, f"{r['fenced_steps']:,}", 15)
        c.text(1500, y + 4, f"{r['latency_ms']['p99']:,.0f} ms", 15)
    c.line([(560 + full, 1100), (560 + full, 1330)], LIGHT, 2)
    storm, shed = rows[0], rows[1]
    c.text(40, 1340, f"One shard is over capacity: timeouts turn into {storm['attempts_per_intent']:.1f} tries per "
                     f"transfer and leases expire in the queue ({storm['fenced_steps']:,} fenced steps). Shedding at "
                     f"100 ms of queue keeps {shed['throughput_per_s']:,.0f}/s served.", 14, color=QUIET)
    c.text(40, 1364, "More shards stop at the hot client's share; splitting it by account (keys scoped client + "
                     "account) removes that floor.", 14, color=QUIET)


def scaling() -> Canvas:
    sh = golden(PATTERN, "sharding.json")
    sim = golden(PATTERN, "load_simulation.json")
    c = Canvas(1490, "Idempotency keys at scale: placement, rebalancing, load and partitions",
               "patterns/idempotency-keys/ (Python 3.12). Numbers from sharding.json and load_simulation.json "
               "(virtual clock, deterministic).")
    _placement(c, sh)
    _rebalance(c, sh)
    _load(c, sim)
    _partitions(c, sim)
    legend(c, [("green", "correct, or new shard"), ("teal", "replayed"), ("amber", "busy"),
               ("red", "double effect, stuck or overloaded"), ("blue", "shard"), ("purple", "partitioning")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
