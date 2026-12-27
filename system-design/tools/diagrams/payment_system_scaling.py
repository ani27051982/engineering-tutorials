"""Third diagram for system-design/payment-system (Java 21): running it at scale.

scaling: (1) the ledger sharded by account id through 256 slots, a hot merchant spread
         over sub-accounts and rolled up, and the accounts moved when a shard is added;
         (2) the checkout saga across services with transactional outboxes, inboxes and
         compensations; (3) provider routing: every unknown-outcome case and a circuit
         breaker's timeline; (4) a day's streaming reconciliation by partition; (5) the
         load-test table with a log-scale latency strip.

Every balance, count, trail and number is read from
payment-system/tests/regression/golden/ (sharding.json, saga.json, psp_routing.json,
reconciliation_at_scale.json and load_test.json).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "payment-system"

LIGHT = (203, 208, 216)


def money(minor):
    """Minor units as a decimal amount, the way the README writes them."""
    return f"{minor / 100:,.2f}"


def lines(c, x, y, texts, size=16, step=25, color=QUIET, width=800):
    """Wrapped text lines; ``texts`` holds strings or (string, color, bold) tuples. Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


# ---------------------------------------------------------------------------
# 1. Sharded ledger
# ---------------------------------------------------------------------------
def ledger(c, sh):
    zone(c, 20, 130, 890, 670, "1. Ledger sharded by account id, and a hot merchant", "blue")
    hot = sh["hotMerchant"]
    c.text(50, 170, "account id, FNV-1a hash, one of 256 slots, slot table: 4 shards. Platform accounts "
                    "(receivable, fees,", 15, color=QUIET)
    c.text(50, 192, "clearing) have a copy on every shard, so a capture is one local transaction.", 15,
           color=QUIET)
    by_shard = {s: [] for s in range(4)}
    for sub in hot["subAccountBalances"]:
        by_shard[sub["shard"]].append(sub)
    tops = []
    for s in range(4):
        x0 = 50 + s * 207
        rows = [f"m_hot#{r['account'].split('#')[1]}: {money(r['balanceMinor'])}"
                for r in by_shard[s]]
        rows.append(f"{hot['postingsPerShard'][s]} postings")
        tops.append(box(c, x0, 226, x0 + 195, 356, f"shard {s}", rows, "blue", title_size=18, line_size=15))
    main = box(c, 50, 402, 866, 438, f"merchant_payable:m_hot:USD  {money(hot['mainAfterRollUp'])} after roll-up", [],
               "green", title_size=16)
    for b in tops:
        c.arrow([(b.cx, b.y1), (b.cx, main.y0)], dash=True)
    c.text(162, 369, "periodic roll-up", 15, bold=True, color=PAL["green"][0])
    y = lines(c, 50, 456, [
        (f"{hot['captures']:,} captures for m_hot go to {hot['subAccounts']} sub-accounts picked by payment id; "
         f"the main row reads {money(hot['mainBeforeRollUp'])} until the roll-up moves "
         f"{money(hot['rolledUpMinor'])} (main plus subs was {money(hot['exactBeforeRollUp'])} all along).",
         QUIET, False),
    ], size=15, step=22, width=820)
    crash = sh["crashBetweenLegs"]
    y = lines(c, 50, y + 4, [
        (f"Cross-shard move: two balanced legs through inter_shard_clearing. A crash between legs left "
         f"{money(crash['clearingWhileInFlight'])} in clearing (books still balanced); recovery posted "
         f"{crash['recovered']} second leg.", QUIET, False),
    ], size=15, step=22, width=820)
    g = sh["growth"]
    x0, full = 330, 300
    for j, (key, kind, label) in enumerate((("accountsMovedBySlots4to5", "green", "slots"),
                                            ("accountsMovedByModulo4to5", "red", "hash mod N"))):
        yy = y + 8 + j * 36
        if j == 0:
            c.text(50, yy + 4, f"4 to 5 shards ({g['slotsMoved4to5']} of 256 slots):", 15, bold=True)
        moved = g[key]
        w = max(4, full * moved / g["accounts"])
        stroke, fill = PAL[kind]
        c.rect(x0, yy, x0 + w, yy + 26, 6, fill, stroke, 2)
        c.text(x0 + w + 10, yy + 4, f"{moved:,} of {g['accounts']:,} ({label})", 15, bold=True, color=stroke)


# ---------------------------------------------------------------------------
# 2. Saga
# ---------------------------------------------------------------------------
def saga(c, sg):
    zone(c, 910, 130, 1780, 670, "2. Checkout saga: outbox, at-least-once relay, inbox", "purple")
    c.rect(940, 176, 1140, 336, 14, PAL["blue"][1], PAL["blue"][0], 2.5)
    c.text_c(1040, 200, "orders", 17, bold=True)
    chip(c, 953, 294, "failed: release stock", "amber", size=15)
    pay = box(c, 1446, 176, 1760, 218, "payments: risk, router, ledger", [], "blue", title_size=17)
    late = chip(c, 1200, 242, "captured after expiry: RefundRequested, refund", "amber", size=15)
    note = chip(c, 1450, 294, "notifications", "blue", size=17, bold=True)
    c.arrow([(1140, 190), (pay.x0, 190)])
    c.text_c(1290, 176, "ChargeRequested", 14, color=QUIET)
    c.arrow([(pay.x0, 206), (1140, 206)])
    c.text_c(1294, 221, "PaymentCaptured, Failed, Held, Refunded", 14, color=QUIET)
    amber = PAL["amber"][0]
    c.arrow([(1140, late.cy), (late.x0, late.cy)], color=amber, dash=True)
    c.arrow([(late.x1, late.cy), (1620, late.cy), (1620, pay.y1)], color=amber, dash=True)
    c.text(1634, 250, "compensation", 14, bold=True, color=amber)
    c.arrow([(1140, note.cy), (note.x0, note.cy)], "SendNotification", label_size=14)
    y = 354
    kinds = {"CONFIRMED": "green", "CANCELLED": "amber", "CANCELLED_REFUNDED": "amber", "IN_REVIEW": "purple",
             "PAYMENT_PENDING": "gray"}
    for st in sg["steps"]:
        status = st["orderStatus"]
        c.text(940, y + 4, st["order"], 15, bold=True)
        label = st["step"]
        c.text(992, y + 4, label if len(label) < 52 else label[:49] + "...", 15)
        chip(c, 1440, y, status.replace("_", " ").lower(), kinds.get(status, "gray"), size=14, h=26, pad=8)
        mails = len(st["emails"])
        c.text(1750, y + 4, f"{mails} email" + ("" if mails == 1 else "s"), 14, color=QUIET, anchor="r")
        y += 28
    lines(c, 940, y + 6, [
        (f"Relay crashed after publishing each capture: {sg['relayPublished']} publishes, "
         f"{sg['relayRepublished']} again; the bus duplicated every third message. Inboxes skipped "
         f"{sg['duplicatesSkipped']} copies, so {sg['emailsSent']} emails: one per order change.",
         PAL["green"][0], True),
    ], size=15, step=22, width=820)


# ---------------------------------------------------------------------------
# 3. Routing
# ---------------------------------------------------------------------------
SHORT_CASE = {
    0: "psp_a refuses (503)",
    1: "psp_a processed, answer lost",
    2: "request never reached psp_a",
    3: "status API down as well",
    4: "status API back on 3rd query",
    5: "blind retry after a timeout",
    6: "both refuse",
}


def routing(c, pr):
    zone(c, 20, 690, 890, 1150, "3. Two providers: health, cost, breakers, unknown outcomes", "amber")
    for x, h in ((50, "case"), (330, "result"), (470, "queries"), (560, "card charged at")):
        c.text(x, 730, h, 15, bold=True, color=PAL["amber"][0])
    for i, cs in enumerate(pr["cases"]):
        y = 760 + i * 34
        charged = cs["cardChargedAt"]
        double = len(charged) > 1
        c.text(50, y + 4, SHORT_CASE[i], 15, bold=double, color=PAL["red"][0] if double else INK)
        kind = {"SUCCEEDED": "green", "UNKNOWN": "amber", "FAILED": "gray"}[cs["status"]]
        chip(c, 330, y, f"{cs['status'].lower()} {cs['psp'] or ''}".strip(), kind, size=14, h=28, pad=8)
        c.text(480, y + 4, str(cs["statusQueries"]), 15)
        c.text(560, y + 4, ", ".join(charged) if charged else "nowhere", 15, bold=double,
               color=PAL["red"][0] if double else QUIET)
    br = pr["breaker"]
    tl = br["timeline"]
    y0 = 1010
    c.text(50, y0, f"psp_a down for 10 s, one charge every 0.5 s ({br['callsToPspA']} calls reached psp_a):", 15,
           bold=True)
    span = tl[-1]["t"] or 1
    x0, x1 = 60, 860
    c.line([(x0, y0 + 46), (x1, y0 + 46)], LIGHT, 2)
    for t in tl:
        x = x0 + (x1 - x0) * t["t"] / span
        kind = "green" if t["psp"] == "psp_a" else "blue"
        c.circle(x, y0 + 46, 7, PAL[kind][0])
    for tr in br["transitions"]:
        ms = int(tr.split(" ms")[0])
        x = x0 + (x1 - x0) * ms / span
        c.line([(x, y0 + 30), (x, y0 + 62)], PAL["red"][0] if "-> OPEN" in tr else PAL["amber"][0], 2)
    first_open = int(br["transitions"][0].split(" ms")[0])
    c.text(x0 + (x1 - x0) * first_open / span + 6, y0 + 68, "opens", 14, color=PAL["red"][0])
    c.text(x1, y0 + 68, "probe ok", 14, color=PAL["green"][0], anchor="r")
    lines(c, 50, y0 + 96, ["Blue dots went to psp_b, green to psp_a; lines mark breaker changes."], size=14,
          step=20, width=820)


# ---------------------------------------------------------------------------
# 4. Reconciliation
# ---------------------------------------------------------------------------
def reconciliation(c, rc):
    zone(c, 910, 690, 1780, 1150, "4. Streaming reconciliation: spill by id, sort-merge per partition", "teal")
    lines(c, 940, 730, [
        f"{rc['ourLines']:,} ledger lines and {rc['reportLines']:,} settlement lines, {rc['partitions']} "
        f"partitions (largest {rc['largestPartition']:,} lines), matched in parallel; spilled to files, a "
        f"worker needs only one in memory.",
    ], size=15, step=22, width=820)
    total = rc["ourLines"]
    rows = [("matched", rc["matched"], "green"), ("pending (after the cutoff)", rc["pending"], "gray")]
    names = {"MISSING_FROM_PROVIDER": "missing from provider", "UNEXPECTED_IN_REPORT": "unexpected in report",
             "MISMATCHED": "amount or type differs", "DUPLICATE_IN_REPORT": "reported twice"}
    for k, label in names.items():
        rows.append((label, rc["breaks"][k], "red"))
    x0, full = 1180, 360
    for i, (label, n, kind) in enumerate(rows):
        y = 790 + i * 40
        c.text(940, y + 4, label, 15, bold=kind != "gray")
        # log scale so a break of 7 is still visible next to 197,993 matches
        w = max(4, full * math.log10(n + 1) / math.log10(total + 1))
        stroke, fill = PAL[kind]
        c.rect(x0, y, x0 + w, y + 26, 6, fill, stroke, 2)
        c.text(x0 + w + 10, y + 4, f"{n:,}", 15, bold=True, color=stroke)
    lines(c, 940, 1042, [
        (f"Daily break report: {rc['totalBreaks']} breaks to chase, each kind with its money per currency and "
         f"sample ids. Bars use a log scale.", QUIET, False),
        ("The same counts come out for 1 partition or 16, on 1 thread or 4.", PAL["green"][0], True),
    ], size=15, step=22, width=820)


# ---------------------------------------------------------------------------
# 5. Load test
# ---------------------------------------------------------------------------
def latency_strip(c, x0, x1, y, values):
    """Log-scale axis from 100 ms to 10 s with p50, p95 and p99 markers."""
    lo, hi = math.log10(100), math.log10(10_000)

    def px(ms):
        return x0 + (math.log10(min(max(ms, 100), 10_000)) - lo) / (hi - lo) * (x1 - x0)

    c.line([(x0, y), (x1, y)], LIGHT, 2)
    for ms in (100, 1_000, 10_000):
        c.line([(px(ms), y - 6), (px(ms), y + 6)], LIGHT, 2)
    for ms, kind in zip(values, ("green", "amber", "red")):
        c.circle(px(ms), y, 8, PAL[kind][0])
    return px


def load_test(c, load):
    w = load["workload"]
    zone(c, 20, 1170, 1780, 1560,
         f"5. Load test on a virtual clock: {w['checkoutsPerSec']:,.0f} checkouts/s for {w['seconds']} s, half for "
         f"one merchant; psp_a degraded {w['pspADegradedFromSec']} to {w['pspADegradedToSec']} s, risk slow "
         f"{w['riskSlowFromSec']} to {w['riskSlowToSec']} s", "teal")
    cols = [(50, "configuration"), (330, "auth/s"), (430, "success"), (540, "p50"), (640, "p95"), (750, "p99"),
            (860, "double"), (950, "imbalance"), (1070, "hot row p99")]
    for x, h in cols:
        c.text(x, 1216, h, 16, bold=True, color=PAL["teal"][0])
    c.text(1240, 1216, "checkout latency, log scale", 16, bold=True, color=PAL["teal"][0])
    px = None
    for i, r in enumerate(load["results"]):
        y = 1256 + i * 48
        cells = [r["config"], f"{r['authPerSec']:,.0f}", f"{r['successRate'] * 100:.1f}%", f"{r['p50Ms']:,.0f} ms",
                 f"{r['p95Ms']:,.0f} ms", f"{r['p99Ms']:,.0f} ms", f"{r['doubleCharges']}",
                 f"{r['ledgerImbalance']}", f"{r['hotLockWaitP99Ms']:,.1f} ms"]
        bad = {430: r["successRate"] < 0.95, 750: r["p99Ms"] > 1500, 860: r["doubleCharges"] > 0,
               950: r["ledgerImbalance"] != 0, 1070: r["hotLockWaitP99Ms"] > 100}
        for (x, _), v in zip(cols, cells):
            kw = {"color": PAL["red"][0]} if bad.get(x) else {}
            c.text(x, y, v, 15, bold=(x == 50 or bad.get(x, False)), **kw)
        px = latency_strip(c, 1250, 1740, y + 10, [r["p50Ms"], r["p95Ms"], r["p99Ms"]])
    for ms, label in ((100, "100 ms"), (1_000, "1 s"), (10_000, "10 s")):
        c.text_c(px(ms), 1458, label, 14, color=QUIET)
    one, two, nosub, blind = load["results"]
    lines(c, 50, 1482, [
        f"One provider: {(1 - one['successRate']) * 100:.0f}% of approved checkouts are not charged "
        f"({one['declined'] / one['authorizations'] * one['successRate'] * 100:.0f}% are card declines), "
        f"unanswered calls wait out the {w['pspTimeoutMs'] // 1000} s timeout. Two with health and breakers: "
        f"{two['successRate'] * 100:.1f}% succeed, p99 {two['p99Ms']:,.0f} ms, psp_a carries "
        f"{two['pspAShare'] * 100:.0f}% (it is cheaper).",
        f"Without sub-accounts the hot merchant's row queues ({nosub['hotLockWaitP99Ms']:,.0f} ms at p99). "
        f"Blind retry looks as fast but charged {blind['doubleCharges']} cards twice. Markers: green p50, "
        f"amber p95, red p99.",
    ], size=15, step=22, width=1700)


def scaling() -> Canvas:
    sh = golden(PATTERN, "sharding.json")
    sg = golden(PATTERN, "saga.json")
    pr = golden(PATTERN, "psp_routing.json")
    rc = golden(PATTERN, "reconciliation_at_scale.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1674, "Payments at scale: sharded ledger, saga, routing, reconciliation and load",
               "payment-system/ (Java 21). Balances, trails, counts and numbers are read from "
               "tests/regression/golden/.")
    ledger(c, sh)
    saga(c, sg)
    routing(c, pr)
    reconciliation(c, rc)
    load_test(c, load)
    legend(c, [("green", "booked, kept or correct"), ("amber", "compensated or unknown"),
               ("red", "double charge, break or over budget"), ("blue", "service or shard"),
               ("purple", "held for review"), ("gray", "pending or failed"),
               ("arrow", "event through an outbox"), ("dash", "periodic roll-up"), ("dash-amber", "compensation")])
    return c


DIAGRAMS = {"scaling": scaling}
