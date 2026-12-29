"""Third diagram of system-design/load-balancing (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the load-balancing lesson, next to
the architecture and algorithms images drawn in ``render_diagrams.py``. Every
number is read from load-balancing/tests/regression/golden/*.json: the
virtual-clock load test, the retry-storm comparison, the outlier-detection
timeline and the zone-aware spill-over.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, golden, legend, line_height, wrap, zone

PATTERN = "load-balancing"

# round robin, least connections, P2C, P2C + ejection, the same with the success-rate check
ROW_KIND = ["gray", "amber", "blue", "green", "purple"]


def _bar(c: Canvas, x, y, w, h, kind, label, size=16):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _strategy_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows = data["results"]
    zone(c, 20, 140, 890, 660, "1. Same workload, five setups (load_test_simulation.json)", "blue")
    y = 176
    for line in wrap("700 req/s for 30 s over 6 backends: 4 normal, 1 slow (10x service time), 1 flapping "
                     "(4 s of every 10 answering 503 in 2 ms). Virtual clock, so the numbers never change.", 17, 830):
        c.text(40, y, line, 17, color=QUIET)
        y += 24
    max_err = max(r["error_rate_pct"] for r in rows)
    max_p99 = max(r["p99_ms"] for r in rows)
    c.text(40, 236, "error rate", 18, bold=True)
    c.text(470, 236, "p99 latency (1 s timeout)", 18, bold=True)
    for i, r in enumerate(rows):
        yy = 276 + i * 62
        c.text(40, yy, r["name"], 17, bold=True)
        kind = ROW_KIND[i]
        _bar(c, 40, yy + 26, 300 * r["error_rate_pct"] / max_err, 24, kind, f"{r['error_rate_pct']:.2f}%")
        _bar(c, 470, yy + 26, 300 * r["p99_ms"] / max_p99, 24, kind, f"{r['p99_ms']:.0f} ms")
    lc = rows[1]["attempts_by_backend"]
    false_ejections = sum(n for name, n in rows[4]["ejections_by_backend"].items() if name.startswith("n"))
    note = (f"Least connections sent {lc['flaky']:,} tries to the flapping backend, {lc['n1']:,} to n1: failing in "
            f"2 ms looks idle. Ejection fixes that; the success-rate check also ejected normal backends "
            f"{false_ejections} times.")
    lines = wrap(note, 16, 830)
    y = 650 - 24 * len(lines) - 6
    for line in lines:
        c.text(40, y, line, 16, color=QUIET)
        y += 24


def _retry_panel(c: Canvas) -> None:
    data = golden(PATTERN, "retry_storm_simulation.json")
    rows = data["results"]
    zone(c, 910, 140, 1780, 660, "2. Retries: when they help, when they hurt (retry_storm_simulation.json)", "amber")
    c.text(930, 176, "Round robin, 3 attempts per request at most. Bars: upstream tries per request.", 17, color=QUIET)
    groups = [("One of 5 backends dead: retries fix the errors", rows[:3], 216),
              ("1.4x overload: retries only add load", rows[3:], 436)]
    labels = ["no retries", "no budget", "20% budget"]
    kinds = ["gray", "red", "green"]
    for title, group, y0 in groups:
        c.text(930, y0, title, 18, bold=True)
        for i, r in enumerate(group):
            yy = y0 + 36 + i * 54
            c.text(930, yy + 6, labels[i], 17)
            w = 160 * r["attempts_per_request"]
            _bar(c, 1080, yy, w, 30, kinds[i],
                 f"{r['attempts_per_request']:.2f} tries/req, {r['error_rate_pct']:.1f}% errors")
    c.text(930, 626, "The budget caps retries at 20% of requests, plus a floor of 5 per second here.", 16,
           color=QUIET)


def _outlier_panel(c: Canvas) -> None:
    data = golden(PATTERN, "outlier_detection.json")
    tl = data["timeline"]
    cfg = data["config"]
    zone(c, 20, 680, 890, 1210, "3. Outlier ejection over 100 s (outlier_detection.json)", "red")
    y = 716
    for line in wrap(f"Six backends, 20 req/s each. a fails completely at 0 to 5 s and 30 to 40 s; b fails 3 of "
                     f"every 10 requests. Envoy defaults: {cfg['consecutive_5xx']} in a row, "
                     f"{cfg['interval_s']:.0f} s intervals, {cfg['base_ejection_s']:.0f} s x times ejected.", 17, 830):
        c.text(40, y, line, 17, color=QUIET)
        y += 24
    x0, x1 = 110, 860
    sx = lambda s: x0 + (x1 - x0) * min(s, 100) / 100  # noqa: E731
    axis_y = 1060
    c.line([(x0, axis_y), (x1, axis_y)], (156, 163, 175), 2)
    for s in range(0, 101, 20):
        c.line([(sx(s), axis_y - 6), (sx(s), axis_y + 6)], (156, 163, 175), 2)
        c.text_c(sx(s), axis_y + 22, f"{s} s", 15, color=QUIET)
    lanes = {"a": 820, "b": 930}
    for name, ly in lanes.items():
        c.text(40, ly + 8, name, 22, bold=True)
        c.rect(x0, ly, x1, ly + 40, 6, PAL["green"][1], PAL["green"][0], 1.5)
    for e in tl:
        ly = lanes[e["backend"]]
        stroke, fill = PAL["red"]
        c.rect(sx(e["at_s"]), ly, sx(e["until_s"]), ly + 40, 6, fill, stroke, 2.5)
        reason = "5 x 5xx" if e["reason"] == "consecutive_5xx" else "success rate"
        dur = round(e["until_s"] - e["at_s"])
        c.text_c((sx(e["at_s"]) + sx(e["until_s"])) / 2, ly + 20, f"{reason}, #{e['times_ejected']}: {dur} s", 15,
                 bold=True, color=stroke)
    y = 1110
    for line in wrap("The second ejection lasts twice as long: a backend that keeps failing stays out longer. "
                     "b never fails 5 times in a row; only the success-rate check (mean - 1.9 stdev) catches it.",
                     16, 830):
        c.text(40, y, line, 16, color=QUIET)
        y += 24


def _zone_panel(c: Canvas) -> None:
    data = golden(PATTERN, "zone_aware.json")
    rows = data["rows"]
    zone(c, 910, 680, 1780, 1210, "4. Zone-aware routing with spill-over (zone_aware.json)", "teal")
    y = 716
    for line in wrap(f"A proxy in zone A, 3 backends in A and 3 in B, 3,000 requests. Local share = "
                     f"min(1, healthy fraction x {data['overprovisioning_factor']}): small losses stay local, "
                     "big ones spill to B.", 17, 830):
        c.text(930, y, line, 17, color=QUIET)
        y += 24
    bx0, bw = 1150, 560
    for i, r in enumerate(rows):
        yy = 806 + i * 82
        c.text(930, yy + 6, f"{r['healthy_backends_in_A']} of 3 healthy in A", 17, bold=True)
        a = r["requests_by_zone"].get("A", 0)
        b = r["requests_by_zone"].get("B", 0)
        wa = bw * a / 3000
        if a:
            stroke, fill = PAL["blue"]
            c.rect(bx0, yy, bx0 + wa, yy + 34, 6, fill, stroke, 2)
        if b:
            stroke, fill = PAL["amber"]
            c.rect(bx0 + wa, yy, bx0 + bw, yy + 34, 6, fill, stroke, 2)
        c.text(bx0, yy + 42, f"A {a:,}  /  B {b:,}   (local share {r['local_share']:.3f})", 15, color=QUIET)
    y = 1146
    c.text(930, y, "Cross-zone hops cost money and about 1 ms; overloading the", 16, color=QUIET)
    c.text(930, y + 24, "surviving local backends costs much more.", 16, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1300, "Load balancing at scale: strategies, retries, ejection, zones",
               "Numbers read from load-balancing/tests/regression/golden/: the virtual-clock load test, the retry "
               "comparison, the outlier timeline and zone spill-over.")
    _strategy_panel(c)
    _retry_panel(c)
    _outlier_panel(c)
    _zone_panel(c)
    legend(c, [("gray", "round robin / no retries"), ("amber", "least conn / zone B"), ("blue", "P2C / zone A"),
               ("green", "P2C + ejection / budget / in rotation"), ("purple", "with success rate"),
               ("red", "no budget / ejected")])
    return c


DIAGRAMS = {"scaling": scaling}
