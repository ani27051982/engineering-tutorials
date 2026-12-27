"""Diagrams for system-design/payment-system (Java 21).

architecture: the merchant's call through idempotency, the payment state machine and the
              retry loop to the provider; the ledger; webhooks and reconciliation coming back.
algorithms:   an idempotency key's life, the ledger of one payment, every retry script on
              the clock, one day of reconciliation and the webhook checks.

Every number in the algorithms image is read from
payment-system/tests/regression/golden/*.json; nothing is typed by hand.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "payment-system"

SHORT = {
    "OK": "ok",
    "DECLINE": "decline",
    "UNAVAILABLE": "503",
    "TIMEOUT_BEFORE_PROCESSING": "request lost",
    "TIMEOUT_AFTER_PROCESSING": "answer lost",
}

STATUS_KIND = {
    "SUCCEEDED": "green",
    "FAILED": "red",
    "UNKNOWN": "amber",
    "PARTIALLY_REFUNDED": "purple",
    "REFUNDED": "purple",
}


def money(minor):
    """Minor units as a decimal amount, the way the README writes them."""
    return f"{minor / 100:,.2f}"


def architecture() -> Canvas:
    c = Canvas(1160, "Payment system: idempotency, ledger, retries, webhooks and reconciliation",
               "payment-system/ (Java 21). A retried request replays its first answer; every money movement is a "
               "balanced ledger transaction.")

    merchant = box(c, 20, 210, 215, 690, "Merchant", ["POST /payments", "Idempotency-Key", "", "timed out?",
                                                      "send it again with", "the same key:", "same answer,",
                                                      "one charge"], "gray", line_size=16)
    http = box(c, 275, 210, 480, 690, "HTTP server", ["(PaymentHttpServer)", "", "POST /payments", "",
                                                      "POST /webhooks/psp:", "raw body and", "Psp-Signature"], "blue",
               line_size=16)
    c.arrow([(merchant.x1, 270), (http.x0, 270)])

    zone(c, 540, 165, 1450, 720, "PaymentService (composition root)", "blue")
    idem = box(c, 570, 210, 940, 330, "IdempotencyStore", ["claim key, then run; replay result;",
                                                            "422 other body, 409 in progress"], "purple",
               line_size=16)
    retry = box(c, 1050, 210, 1420, 330, "Charge with retries", ["provider key = payment id",
                                                                  "back-off 200 ms x 2^(n-1), 3 tries",
                                                                  "no answer after a timeout: UNKNOWN"], "amber",
                line_size=16)
    hook = box(c, 570, 390, 940, 510, "WebhookVerifier", ["HMAC-SHA256(t.body), |now - t| <= 300 s",
                                                           "then dedupe the event id"], "purple", line_size=16)
    ledger = box(c, 1050, 390, 1420, 510, "Ledger (double-entry)", ["debits = credits, in minor units",
                                                                     "CAPTURE once, on the move to",
                                                                     "SUCCEEDED; REFUND, SETTLEMENT"], "green",
                 line_size=16)
    pay = box(c, 570, 570, 940, 690, "Payment", ["state machine + history", "of every move with its reason"],
              "blue", line_size=16)
    rec = box(c, 1050, 570, 1420, 690, "Reconciler", ["join on provider id: matched, pending,",
                                                       "missing, mismatched, unexpected, twice"], "teal", line_size=16)
    psp = box(c, 1540, 210, 1780, 690, "Payment provider", ["(fake PSP, scripted)", "", "dedupes charges",
                                                             "on the key", "", "ok, decline, 503,",
                                                             "request lost,", "answer lost"], "gray",
              title_size=21, line_size=16)
    c.arrow([(http.x1, 270), (idem.x0, 270)])
    c.arrow([(idem.x1, 255), (retry.x0, 255)])
    c.text_c(995, 236, "first time", 16, color=QUIET)
    c.arrow([(retry.x0, 305), (995, 305), (995, 630), (pay.x1, 630)], "new state", at=(995, 450),
            label_size=16)
    c.arrow([(1235, retry.y1), (1235, ledger.y0)])
    c.text(1248, 350, "capture", 16, color=QUIET)
    c.arrow([(1135, ledger.y1), (1135, rec.y0)])
    c.text(1122, 530, "journal", 16, color=QUIET, anchor="r")
    c.arrow([(1235, rec.y0), (1235, ledger.y1)])
    c.text(1248, 530, "settle what matched", 16, color=QUIET)
    c.arrow([(http.x1, 450), (hook.x0, 450)])
    c.arrow([(755, hook.y1), (755, pay.y0)])
    c.text(768, 530, "apply outcome", 16, color=QUIET)
    c.arrow([(retry.x1, 270), (psp.x0, 270)])
    c.text_c(1495, 250, "charge", 16, color=QUIET)
    c.arrow([(psp.x0, 630), (rec.x1, 630)])
    c.text_c(1495, 610, "report", 16, color=QUIET)
    c.arrow([(1660, psp.y0), (1660, 138), (377, 138), (377, http.y0)], "signed webhook (POST /webhooks/psp)",
            at=(995, 138), dash=True, label_size=17)

    zone(c, 20, 780, 1780, 1040, "Payment state machine (one table; FAILED and REFUNDED are final)", "blue")
    c.arrow([(860, pay.y1), (860, 780)], dash=True, color=PAL["purple"][0])
    c.text(874, 739, "its states and moves", 16, color=QUIET)
    move = PAL["blue"][0]
    top, low, h = 850, 966, 46

    def state(x, y, name, kind):
        return chip(c, x, y, name, kind, size=18, h=h, pad=16, bold=True)

    created = state(50, top, "CREATED", "blue")
    proc = state(created.x1 + 80, top, "PROCESSING", "blue")
    ok = state(proc.x1 + 430, top, "SUCCEEDED", "green")
    part = state(ok.x1 + 100, top, "PARTIALLY_REFUNDED", "green")
    full = state(part.x1 + 160, top, "REFUNDED", "green")
    failed = state(proc.x0 - 20, low, "FAILED", "red")
    unknown = state(proc.x1 + 120, low, "UNKNOWN", "amber")
    row, base, lane = top + h / 2, low + h / 2, 932
    for a, b in ((created, proc), (ok, part), (part, full)):
        c.arrow([(a.x1, row), (b.x0, row)], color=move)
    c.arrow([(proc.x1, row), (ok.x0, row)], color=move)
    c.text_c((proc.x1 + ok.x0) / 2, row - 20, "charge succeeded", 16, color=QUIET)
    c.arrow([(failed.cx, proc.y1), (failed.cx, failed.y0)], color=move)
    c.text(failed.cx - 12, 922, "decline, 503 x 3", 16, color=QUIET, anchor="r")
    c.arrow([(proc.x1 - 30, proc.y1), (proc.x1 - 30, lane), (unknown.cx, lane), (unknown.cx, unknown.y0)], color=move)
    c.text_c((proc.x1 + unknown.cx) / 2 + 4, lane - 18, "no answer, a timeout", 16, color=QUIET)
    c.arrow([(unknown.x0, base), (failed.x1, base)], color=move)
    c.text_c((unknown.x0 + failed.x1) / 2, base + 20, "none found", 16, color=QUIET)
    c.arrow([(unknown.x1, base), (ok.x0 + 30, base), (ok.x0 + 30, ok.y1)], color=move)
    c.text(unknown.x1 + 14, base + 11, "lookup or webhook found it", 16, color=QUIET)
    c.arrow([(ok.x1 - 40, ok.y1), (ok.x1 - 40, lane), (full.cx, lane), (full.cx, full.y1)], "full refund",
            at=((ok.x1 - 40 + full.cx) / 2, lane), label_size=16, color=move)
    c.arrow([(part.cx - 50, part.y0), (part.cx - 50, 822), (part.cx + 50, 822), (part.cx + 50, part.y0)], color=move)
    c.text(part.cx + 64, 814, "another partial refund", 16, color=QUIET)
    c.text(1090, 966, "A webhook that contradicts FAILED is reported as", 17, color=QUIET)
    c.text(1090, 992, "CONFLICT and never applied.", 17, color=QUIET)

    legend(c, [("gray", "outside"), ("blue", "API / payment"), ("purple", "checks: key, signature"),
               ("amber", "retries, then unknown"), ("green", "money in the ledger"), ("teal", "reconcile"),
               ("red", "failed"), ("arrow", "call or data"), ("dash", "provider calls us"),
               ("arrow-blue", "state change"), ("dash-purple", "detail of")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1696, "Payment system: keys, ledger, retries, reconciliation and webhooks",
               "Every number is read from payment-system/tests/regression/golden/*.json.")
    idem = golden(PATTERN, "idempotency.json")
    led = golden(PATTERN, "ledger.json")
    rt = golden(PATTERN, "payment_retries.json")
    rec = golden(PATTERN, "reconciliation.json")
    wh = golden(PATTERN, "webhooks.json")

    # 1. Idempotency.
    zone(c, 20, 135, 890, 572, "1. One key, three POSTs: one provider call", "purple")
    c.text(50, 180, "request", 16, bold=True, color=QUIET)
    c.text(560, 180, "answer", 16, bold=True, color=QUIET)
    c.text(860, 180, "PSP calls", 16, bold=True, color=QUIET, anchor="r")
    for i, s in enumerate(idem["steps"]):
        yy = 214 + i * 40
        c.text(50, yy, s["step"], 16)
        if s["result"] == "ok":
            label = ("replayed " if s["replayed"] else "new ") + s["paymentId"] + " " + s["status"].lower()
            kind = "gray" if s["replayed"] else "green"
        else:
            label = "refused: " + ("key reused" if "Reused" in s["result"] else "over the amount left")
            kind = "red"
        chip(c, 560, yy - 5, label, kind, size=14, h=30, pad=8)
        c.text(860, yy, str(s["providerCallsSoFar"]), 16, mono=True, anchor="r")
    c.text(50, 214 + len(idem["steps"]) * 40 + 4,
           f"{idem['providerCalls']} provider calls, {idem['chargesCreated']} charges, "
           f"{idem['refundsInLedger']} refund in the ledger.", 16, color=QUIET)

    # 2. Ledger of one payment.
    zone(c, 910, 135, 1780, 572, "2. One 20.00 payment, a 5.00 refund, settlement", "green")
    yy = 178
    for tx in led["journal"]:
        c.text(940, yy, f"{tx['id']}  {tx['kind']}  {tx['externalId']}", 16, bold=True)
        yy += 24
        for e in tx["entries"]:
            dr = e["direction"] == "DEBIT"
            c.text(970 if dr else 1010, yy, ("Dr " if dr else "Cr ") + e["account"].split(":")[0], 15, mono=True)
            c.text(1400, yy, str(e["amountMinor"]), 15, mono=True, anchor="r")
            yy += 21
        yy += 6
    bx = 1440
    c.text(bx, 178, "Balances", 16, bold=True, color=PAL["green"][0])
    for i, (acct, bal) in enumerate(led["balances"].items()):
        c.text(bx, 208 + i * 26, acct.split(":")[0], 15, mono=True)
        c.text(1760, 208 + i * 26, str(bal), 15, mono=True, anchor="r")
    c.text(bx, 352, f"debits {led['totalDebits']}", 15, mono=True)
    c.text(bx, 376, f"credits {led['totalCredits']}", 15, mono=True)
    c.text(bx, 410, f"our fee {led['ourFeeOn2000']},", 15, color=QUIET)
    c.text(bx, 432, f"PSP fee {led['providerFeeOn2000']}", 15, color=QUIET)
    c.text(bx, 466, "2000 vs 1999:", 15, color=QUIET)
    c.text(bx, 488, "rejected, nothing", 15, color=PAL["red"][0])
    c.text(bx, 510, "posted", 15, color=PAL["red"][0])

    # 3. Retries on the clock.
    zone(c, 20, 590, 1780, 1040, f"3. Retry scripts on the clock (client timeout "
                                  f"{rt['clientTimeoutMillis'] // 1000} s, back-off "
                                  f"{rt['retryPolicy']['initialBackoffMillis']} ms x "
                                  f"{rt['retryPolicy']['multiplier']}^(n-1), "
                                  f"{rt['retryPolicy']['maxAttempts']} tries)", "amber")
    cases = rt["cases"]
    key = "attempts [n, atMillis, outcome, backoffMillis]"
    t_max = max(cc["elapsedMillis"] for cc in cases)
    tx0, tx1 = 460, 1380
    scale = (tx1 - tx0) / t_max

    def tx(ms):
        return tx0 + ms * scale

    axis_y = 1000
    c.line([(tx0, axis_y), (tx1, axis_y)], QUIET, 2)
    for s in range(0, t_max // 1000 + 1, 5):
        c.line([(tx(s * 1000), axis_y - 5), (tx(s * 1000), axis_y + 5)], QUIET, 2)
        c.text_c(tx(s * 1000), axis_y + 18, f"{s} s", 14, color=QUIET)
    c.text(50, 634, "provider script", 16, bold=True, color=QUIET)
    c.text(1420, 634, "result", 16, bold=True, color=QUIET)
    for i, cc in enumerate(cases):
        yy = 680 + i * 44
        c.text(50, yy - 11, ", ".join(SHORT[b] for b in cc["script"]), 16)
        for n, at, outcome, backoff in cc[key]:
            x = tx(at)
            if outcome == "timeout":
                c.rect(x, yy - 7, tx(at + rt["clientTimeoutMillis"]), yy + 7, 4, PAL["amber"][1], PAL["amber"][0], 2)
                end = at + rt["clientTimeoutMillis"]
            else:
                kind = {"succeeded": "green", "declined": "red", "unavailable": "gray"}[outcome]
                c.circle(x, yy, 8, PAL[kind][0])
                end = at
            if backoff:
                c.line([(tx(end), yy), (tx(end + backoff), yy)], PAL["blue"][0], 4)
        if cc["elapsedMillis"] < 1000 and len(cc[key]) > 1:
            # Too close together to see on this scale: spell the times out.
            times = ", ".join(str(a[1]) for a in cc[key])
            c.text(tx(cc["elapsedMillis"]) + 24, yy - 10, f"attempts at {times} ms", 15, color=QUIET)
        status = cc["status"]
        label = status if "afterResolve" not in cc else f"{status} -> {cc['afterResolve']}"
        final = cc.get("afterResolve", status)
        chip(c, 1420, yy - 15, label, STATUS_KIND[final], size=14, h=30, pad=8)
        charges = cc["successfulCharges"]  # a declined card was not charged
        c.text(1770, yy - 10, f"{charges} charge" + ("" if charges == 1 else "s"), 15,
               color=QUIET, anchor="r")

    # 4. Reconciliation.
    zone(c, 20, 1070, 890, 1614, "4. Reconciliation: ledger vs settlement report", "teal")
    ours = {r[0]: r for r in rec["ourLedger [id, ref, kind, amount, postedAt]"]}
    theirs = {r[0]: r for r in rec["providerReport [id, ref, type, gross, fee]"]}
    result = rec["result"]
    bucket = {i: ("MATCHED", "green") for i in result["matched"]}
    bucket.update({i: ("PENDING", "gray") for i in result["pending"]})
    kinds = {"MISSING_FROM_PROVIDER": ("MISSING", "red"), "MISMATCHED": ("MISMATCHED", "amber"),
             "UNEXPECTED_IN_REPORT": ("UNEXPECTED", "purple")}
    for d in result["discrepancies"]:
        bucket[d["externalId"]] = kinds[d["kind"]]
    heads = [("id", 50), ("payment", 160), ("our ledger", 400), ("PSP report", 560), ("result", 620)]
    for h, x in heads:
        c.text(x, 1116, h, 16, bold=True, color=QUIET, anchor="r" if h in ("our ledger", "PSP report") else "l")
    for i, ident in enumerate(sorted(bucket)):
        yy = 1152 + i * 44
        ref = (ours.get(ident) or theirs.get(ident))[1]
        c.text(50, yy, ident, 16, mono=True)
        c.text(160, yy, ref, 16, mono=True)
        c.text(400, yy, money(ours[ident][3]) if ident in ours else "-", 16, mono=True, anchor="r")
        c.text(560, yy, money(theirs[ident][3]) if ident in theirs else "-", 16, mono=True, anchor="r")
        name, kind = bucket[ident]
        chip(c, 620, yy - 5, name, kind, size=14, h=30, pad=8, bold=True)
    c.text(50, 1152 + len(bucket) * 44 + 6, f"Cutoff {rec['cutoff'][11:21]}; settlement rows: "
                                             f"{rec['settlementsBookedFirstRun']} after the first run, "
                                             f"{rec['settlementsBookedAfterSecondRun']} after the second.", 15,
           color=QUIET)
    notes = [("MISSING", "red", "we booked it, the report does not have it"),
             ("MISMATCHED", "amber", "both have it, amount, currency or type differ"),
             ("UNEXPECTED", "purple", "the report has it, we never booked it"),
             ("PENDING", "gray", "booked after the cutoff: expect it tomorrow")]
    ny = 1152 + len(bucket) * 44 + 46
    for i, (name, kind, text) in enumerate(notes):
        chip(c, 50, ny + i * 38 - 5, name, kind, size=13, h=28, pad=7, bold=True)
        c.text(200, ny + i * 38, text, 15, color=QUIET)

    # 5. Webhooks.
    zone(c, 910, 1070, 1780, 1614, f"5. Webhook deliveries (tolerance {wh['toleranceSeconds']} s)", "red")
    for i, d in enumerate(wh["deliveries"]):
        yy = 1116 + i * 38
        c.text(940, yy, d["delivery"], 15)
        o = d["outcome"]
        kind = {"APPLIED": "green", "DUPLICATE_EVENT": "gray", "ALREADY_KNOWN": "gray", "CONFLICT": "amber"}.get(
            o, "red")
        chip(c, 1450, yy - 5, f"{d['http']} {o}", kind, size=13, h=28, pad=7)

    legend(c, [("green", "new / ok"), ("gray", "replay / no-op / 503"), ("amber", "timeout / unknown"),
               ("line-blue", "back-off"), ("red", "refused / failed"), ("purple", "unexpected"),
               ("teal", "reconciliation")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}
