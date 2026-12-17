"""Third diagram of system-design/notification-service (Python): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the notification-service lesson, next
to the architecture and algorithms images drawn by ``notification-service.py``.
Every number is read from notification-service/tests/regression/golden/*.json:
the load-test configurations, the SMS provider outage timeline, the
exactly-once ablations, the fan-out scaling runs and the rebalance moves.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, PAL, QUIET, Canvas, chip, golden, legend, line_height, zone

PATTERN = "notification-service"

GRID = (226, 232, 240)

#: Two short lines per load-test configuration (the golden rows keep the long names).
CONFIG_LABELS = (("1. one FIFO, shared workers", "1 provider per channel"),
                 ("2. priority lanes, a pool", "per channel, 1 provider"),
                 ("3. + 2 providers, failover", "no circuit breakers"),
                 ("4. + circuit breakers", "(the full design)"))


def _latency_panel(c: Canvas) -> None:
    sim = golden(PATTERN, "load_simulation.json")["main"]
    rows, wl = sim["rows"], sim["workload"]
    zone(c, 20, 140, 890, 650, "1. OTPs during a 1M-user campaign and an SMS outage (load_simulation.json)", "blue")
    out = wl["outage"]
    c.text(40, 176, f"{wl['otp_per_s']:.0f} OTP/s + {wl['order_per_s']:.0f} order updates/s for "
                    f"{wl['duration_s']} s; campaign from {wl['campaign_start_s']:.0f} s; sms-a down "
                    f"{out[0] / 1000:.0f} to {out[1] / 1000:.0f} s", 16, color=QUIET)
    c.text(40, 202, "OTP p99, accept to provider acceptance (log scale). Virtual clock, seeded.", 16, color=QUIET)
    x0, x1 = 330, 860
    lo, hi = 100, 100_000
    X = lambda ms: x0 + (x1 - x0) * math.log10(max(ms, lo) / lo) / math.log10(hi / lo)  # noqa: E731
    top, step = 262, 82
    bottom = top + step * len(rows) - 30
    for v, label in ((100, "100 ms"), (1_000, "1 s"), (10_000, "10 s"), (100_000, "100 s")):
        c.line([(X(v), top - 14), (X(v), bottom)], GRID if v > lo else EDGE, 1.5)
        c.text_c(X(v), bottom + 16, label, 14, color=QUIET)
    for i, r in enumerate(rows):
        y = top + i * step
        first, second = CONFIG_LABELS[i]
        c.text(40, y - 2, first, 15, bold=True)
        c.text(62, y + 20, second, 15, color=QUIET)
        p99 = r["otp_ms"]["p99"]
        good = p99 < 1_000
        stroke, fill = PAL["green" if good else "red"]
        c.rect(x0, y, X(p99), y + 26, 4, fill, stroke, 2)
        label = f"{p99 / 1000:.1f} s" if p99 >= 1_000 else f"{p99:.0f} ms"
        if X(p99) + 90 < x1:
            c.text(X(p99) + 8, y + 3, label, 15, bold=True)
        else:
            c.text(X(p99) - 8, y + 3, label, 15, bold=True, anchor="r")
        c.text(x0 + 8, y + 32, f"campaign {r['campaign_s']:.1f} s, prov. err {r['provider_error_rate'] * 100:.1f}%, "
                           f"dups {r['duplicates']}, order viol. {r['ordering_violations']}", 14, color=QUIET)
    full = rows[-1]
    c.text(40, 596, f"Full design: {full['campaign_recipients']:,} campaign pushes at "
                    f"{full['campaign_sends_per_s']:,}/s (target 20,000/s), OTP p99 {full['otp_ms']['p99']:.0f} ms,",
           15, color=QUIET)
    c.text(40, 620, "zero duplicates and zero ordering violations. One FIFO puts OTPs behind campaign batches.",
           15, color=QUIET)


def _timeline_chart(c: Canvas, x0: float, x1: float, axis_y: float, windows: list, title: str, unit: float) -> None:
    c.text(x0, axis_y - 132, title, 15, bold=True)
    step = (x1 - x0) / len(windows)
    for w in windows:
        i = int(w["start_s"] / 2)
        bx = x0 + i * step + 1
        ok_a, ok_b, failed = w["sms_a_ok"], w["sms_b_ok"], w["sms_a_failed"]
        ya = axis_y - ok_a * unit
        yb = ya - ok_b * unit
        if ok_a:
            c.rect(bx, ya, bx + step - 2, axis_y, 1, PAL["blue"][0])
        if ok_b:
            c.rect(bx, yb, bx + step - 2, ya, 1, PAL["green"][0])
        if failed:
            c.rect(bx, axis_y, bx + step - 2, axis_y + failed * unit, 1, PAL["red"][0])
    c.line([(x0, axis_y), (x1, axis_y)], EDGE, 2)


def _outage_panel(c: Canvas) -> None:
    sim = golden(PATTERN, "load_simulation.json")["main"]
    tl = sim["timelines"]
    names = sorted(tl)
    rows = {r["config"]: r for r in sim["rows"]}
    out = sim["workload"]["outage"]
    zone(c, 910, 140, 1780, 650, "2. SMS calls per 2 s window while sms-a is down (load_simulation.json)", "red")
    c.text(930, 176, "Up: accepted by sms-a (blue) and sms-b (green). Down: failed calls to sms-a, each", 16,
           color=QUIET)
    c.text(930, 200, "one a 500 ms connect timeout some OTP waited out before failing over.", 16, color=QUIET)
    x0, x1 = 960, 1750
    unit = 0.75
    for k, name in enumerate(names):
        axis_y = 365 + k * 200
        failed = sum(w["sms_a_failed"] for w in tl[name] if out[0] / 1000 <= w["start_s"] < out[1] / 1000)
        p99 = rows[name]["otp_ms"]["p99"]
        label = "without breakers" if "no breakers" in name else "with circuit breakers"
        _timeline_chart(c, x0, x1, axis_y, tl[name],
                        f"{label}: {failed} failed calls to sms-a during the outage, OTP p99 {p99:.0f} ms", unit)
        sx0 = x0 + (x1 - x0) * out[0] / 1000 / 120
        sx1 = x0 + (x1 - x0) * out[1] / 1000 / 120
        c.line([(sx0, axis_y - 104), (sx0, axis_y + 36)], PAL["amber"][0], 2, dash=True)
        c.line([(sx1, axis_y - 104), (sx1, axis_y + 36)], PAL["amber"][0], 2, dash=True)
    for s in range(0, 121, 20):
        c.text_c(x0 + (x1 - x0) * s / 120, 604, f"{s} s", 14, color=QUIET)
    c.text(1330, 620, "dashed: sms-a outage start and end", 14, color=PAL["amber"][0])


def _consistency_panel(c: Canvas) -> None:
    ex = golden(PATTERN, "load_simulation.json")["exactly_once"]
    receipts = golden(PATTERN, "receipts_and_breakers.json")["receipts"]
    zone(c, 20, 680, 890, 1190, "3. Exactly-once effect: remove one piece at a time (load_simulation.json)",
         "purple")
    first = ex["rows"][0]
    c.text(40, 716, f"{first['messages']:,} messages in 30 s with {first['crashes']} worker crashes after the "
                    f"provider accepted and {first['ambiguous']} read timeouts", 16, color=QUIET)
    hx = (40, 350, 480, 600)
    y = 760
    for x, h in zip(hx, ("design", "duplicates", "order viol.", "final status")):
        c.text(x, y, h, 15, bold=True)
    for i, r in enumerate(ex["rows"]):
        yy = y + 36 + i * 38
        c.text(hx[0], yy, r["config"], 15)
        dup_bad, ord_bad = r["duplicates"] > 0, r["ordering_violations"] > 0
        c.text(hx[1], yy, f"{r['duplicates']:,}", 15, bold=dup_bad, mono=True,
               color=PAL["red"][0] if dup_bad else PAL["green"][0])
        c.text(hx[2], yy, f"{r['ordering_violations']:,}", 15, bold=ord_bad, mono=True,
               color=PAL["red"][0] if ord_bad else PAL["green"][0])
        status = ", ".join(f"{k} {v:,}" for k, v in sorted(r["final_status"].items()))
        stale = "sent" in r["final_status"]
        c.text(hx[3], yy, status, 15, color=PAL["red"][0] if stale else QUIET, bold=stale)
    c.text(40, 960, "Late callbacks: a \"sent\" arriving after \"delivered\" for the same message.", 15, bold=True)
    y2 = 996
    for merge, label in (("max", "merge by rank (kept)"), ("last", "last writer wins")):
        final = receipts[merge]["final"]
        c.text(40, y2 + 4, label, 15)
        x = 270
        for key in sorted(final):
            kind = "green" if final[key] in ("delivered", "read") else "red"
            x = chip(c, x, y2, f"{key.split(':')[0]}: {final[key]}", kind, size=15, h=30, pad=10).x1 + 10
        y2 += 44
    c.text(40, 1094, "Every attempt carries the dedup key \"<notification>:<channel>\" (campaigns: \"<campaign>:"
                     "<batch>\"),", 15, color=QUIET)
    c.text(40, 1118, "written to the attempt log before the call; a retry after a crash or timeout reconciles", 15,
           color=QUIET)
    c.text(40, 1142, "with receipts first and reuses the key, so the provider drops the repeat.", 15, color=QUIET)


def _scaling_panel(c: Canvas) -> None:
    sc = golden(PATTERN, "load_simulation.json")["scaling"]["rows"]
    part = golden(PATTERN, "partitioning.json")
    zone(c, 910, 680, 1780, 1190, "4. Fan-out scales with partitions and workers (load_simulation.json)", "teal")
    c.text(930, 716, "The 1M-user campaign alone, provider rate limits off: completion time per pool size", 16,
           color=QUIET)
    x0, x1 = 1230, 1650
    peak = max(r["campaign_s"] for r in sc)
    for i, r in enumerate(sc):
        y = 756 + i * 52
        workers = f"{r['workers']} worker" + ("s" if r["workers"] > 1 else "")
        c.text(930, y + 4, f"{r['partitions']} partitions, {workers}", 15, bold=True)
        end = x0 + (x1 - x0) * r["campaign_s"] / peak
        stroke, fill = PAL["teal"]
        c.rect(x0, y, end, y + 30, 4, fill, stroke, 2)
        c.text(end + 8, y + 5, f"{r['campaign_s']:.1f} s ({r['sends_per_s'] / 1000:.0f}k/s)", 15)
    c.text(930, 918, f"Each run: {sc[0]['provider_calls']:,} provider calls (500 recipients a batch), "
                     f"{sc[0]['duplicates']} duplicates.", 15, color=QUIET)
    moves = part["rebalance_64_partitions"]
    c.text(930, 960, "Rebalancing 64 partitions: partitions that change owner", 15, bold=True)
    hx = (930, 1180, 1330, 1480)
    c.text(hx[0], 990, "workers", 15, color=QUIET)
    for x, h in zip(hx[1:], ("4 to 5", "5 to 8", "8 to 7")):
        c.text(x, 990, h, 15, color=QUIET)
    for i, strategy in enumerate(("sticky", "range")):
        yy = 1018 + i * 30
        c.text(hx[0], yy, f"{strategy} assignment", 15)
        for x, step in zip(hx[1:], moves[strategy]):
            c.text(x, yy, f"{step['moved']} moved", 15, mono=True,
                   color=PAL["green" if strategy == "sticky" else "amber"][0], bold=True)
    hot, uni = part["one_hot_key_16"], part["uniform_16"]
    c.text(930, 1092, f"Skew over 16 partitions: 100,000 distinct users give max/mean {uni['max_over_mean']:.2f};",
           15, color=QUIET)
    c.text(930, 1116, f"one key with half the traffic gives {hot['max_over_mean']:.1f}. A hot user blocks only "
                      "itself", 15, color=QUIET)
    c.text(930, 1140, "(per-key queues), but its partition's worker carries the load.", 15, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1290, "Notification service at scale: lanes, failover, exactly-once, fan-out",
               "Numbers read from notification-service/tests/regression/golden/: the virtual-clock load test "
               "(make load-test), seeded, the same on every machine.")
    _latency_panel(c)
    _outage_panel(c)
    _consistency_panel(c)
    _scaling_panel(c)
    legend(c, [("blue", "sms-a accepted"), ("green", "sms-b accepted / good"), ("red", "failed / bad"),
               ("purple", "consistency"), ("teal", "fan-out"), ("amber", "outage / range moves")])
    return c


DIAGRAMS = {"scaling": scaling}
