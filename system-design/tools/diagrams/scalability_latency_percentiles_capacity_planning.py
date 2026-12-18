"""Diagrams of system-design/scalability/latency-percentiles-capacity-planning (Python 3.12).

architecture: agents posting latency batches; the service (validation, batch-id dedupe, the
              shard map, 8 shards of per-host windowed log-linear histograms); the query
              path that merges histograms; the SLO, capacity-plan and queueing endpoints.
algorithms:   (1) the log-linear histogram against exact, DDSketch and Prometheus buckets;
              (2) merge histograms, never average percentiles, and why windows matter;
              (3) coordinated omission: the same 2 s stall measured five ways;
              (4) the tail at scale (1 - 0.99^N) and hedged or tied requests.
scaling:      (1) the virtual-clock load test with a stall; (2) the queueing knee and the
              USL fit; (3) the capacity plan chain to instances; (4) the hottest shard
              before and after rebalancing; (5) burn-rate alerts.

Every number drawn is read from
scalability/latency-percentiles-capacity-planning/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "scalability/latency-percentiles-capacity-planning"

LIGHT = (203, 208, 216)


def _g(name):
    return golden(PATTERN, f"{name}.json")


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _ms(v):
    """Short latency label."""
    if v >= 100:
        return f"{v:,.0f} ms"
    if v >= 10:
        return f"{v:.1f} ms"
    return f"{v:.2f} ms"


def _logx(x0, width, lo, hi):
    """Map a value to x on a log axis from ``lo`` to ``hi``."""
    a, b = math.log10(lo), math.log10(hi)
    return lambda v: x0 + (math.log10(min(max(v, lo), hi)) - a) / (b - a) * width


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    agg = _g("aggregation")
    co = _g("coordinated_omission")
    cap = _g("capacity_plan")["plan"]
    meas = _g("measuring")
    h2 = next(s for s in meas["structures"] if s["structure"].startswith("log-linear histogram, 2"))
    c = Canvas(1110, "Latency percentiles: a service that measures, merges and sizes",
               "scalability/latency-percentiles-capacity-planning/ (Python 3.12, standard library). "
               "Histograms are merged, never averaged; capacity comes from a queueing model.")

    agents = box(c, 30, 160, 330, 330, "Agents on each host", ["POST /samples: a batch", "of latencies (ms), batch_id,",
                                                                "timestamp, interval"], "gray", title_size=19,
                 line_size=16)
    users = box(c, 30, 370, 330, 500, "Dashboards, alerts", ["GET /percentiles, /slo", "per_host=1 to compare"],
                "gray", title_size=19, line_size=16)
    planners = box(c, 30, 540, 330, 670, "Capacity planners", ["POST /plan (forecast)", "GET /queueing (M/M/c)"],
                   "gray", title_size=19, line_size=16)

    zone(c, 360, 130, 1440, 860, "Latency service on :18137 (ThreadingHTTPServer, TCP_NODELAY)", "blue")
    api = box(c, 390, 175, 640, 300, "HTTP API", ["X-Request-ID echoed,", "one JSON log line"], "blue",
              title_size=19, line_size=15)
    val = box(c, 670, 175, 960, 300, "Validate", ["5 s future limit, 10,000", "samples, series and host caps"],
              "red", title_size=19, line_size=15)
    dedupe = box(c, 990, 175, 1240, 300, "Batch-id dedupe", ["10 min TTL, retry = no-op,", "other samples = 409"],
                 "amber", title_size=19, line_size=15)
    smap = box(c, 1270, 175, 1420, 300, "Shard map", ["BLAKE2b", "+ overrides"], "purple", title_size=18,
               line_size=15)
    c.arrow([(agents.x1, 220), (api.x0, 220)])
    c.arrow([(api.x1, 237), (val.x0, 237)])
    c.arrow([(val.x1, 237), (dedupe.x0, 237)])
    c.arrow([(dedupe.x1, 237), (smap.x0, 237)])

    c.text(390, 330, "8 shards, one lock each; a series lives on one shard", 17, bold=True, color=PAL["green"][0])
    xs = [390 + i * 130 for i in range(8)]
    for i, x in enumerate(xs):
        box(c, x, 365, x + 120, 450, f"shard {i}", ["series"], "green", title_size=16, line_size=14)
    c.arrow([(smap.cx, smap.y1), (smap.cx, 345), (xs[7] + 60, 345), (xs[7] + 60, 365)])
    one = box(c, 390, 480, 1420, 600, "One series = one histogram per host, each a ring of 60 aligned 10 s slots",
              [f"log-linear, 2 significant digits: {meas['layout']['buckets_by_digits']['2']:,} counters, "
               f"{h2['memory_bytes']:,} bytes, error at most {meas['layout']['relative_error_bound']:.2%}, "
               "same size for 1 sample or 1 billion",
               "late samples (older than the ring) count since start only; slots cut on event time, "
               "so hosts merge"], "teal", title_size=18, line_size=15)
    q = box(c, 390, 640, 880, 830, "Query path", ["merge histograms across hosts", "and slots in the window,",
                                                  "then read the nearest rank", "(per_host=1 adds the wrong",
                                                  "average, as a warning)"], "teal", title_size=19, line_size=15)
    ends = box(c, 910, 640, 1420, 830, "Model endpoints", ["/slo: good / total from the histogram,",
                                                           "burn rate against the budget",
                                                           "/plan: growth, safety, regions, N+1",
                                                           "/queueing: Erlang C, p99 of M/M/c",
                                                           "/rebalance: move series off hot shards"],
               "purple", title_size=19, line_size=15)
    c.arrow([(users.x1, 430), (360, 430), (360, 735), (q.x0, 735)])
    c.arrow([(planners.x1, 640), (345, 640), (345, 860), (1165, 860), (1165, ends.y1)], "POST /plan",
            at=(700, 860), label_size=14)
    c.arrow([(q.cx, one.y1), (q.cx, q.y0)], dash=True)

    met = box(c, 1480, 160, 1770, 330, "GET /metrics", ["Prometheus text 0.0.4,", "per series histogram",
                                                         "buckets (le, seconds)"], "purple", title_size=19,
              line_size=16)
    box(c, 1480, 370, 1770, 520, "Counters", ["samples accepted, late,", "clamped, duplicate,",
                                               "batches by result"], "purple", title_size=19, line_size=16)
    box(c, 1480, 560, 1770, 700, "Scrapers", ["merge buckets, never", "average quantiles"], "gray",
        title_size=19, line_size=16)
    c.arrow([(1440, 245), (met.x0, 245)])
    c.arrow([(1625, 520), (1625, 560)], dash=True)

    zone(c, 30, 890, 1770, 1030, "What the worked examples show (golden files)", "gray")
    hosts = agg["hosts"][0]
    stall = {r["name"]: r for r in co["stall"]}
    naive = stall["closed loop, waits then continues, measured from send"]
    honest = stall["closed loop keeping its schedule, measured from intended start"]
    facts = [
        (f"p99 of 4 hosts: average {hosts['average_of_host_p99_ms']:.0f} ms, merged "
         f"{hosts['merged_histogram_p99_ms']:.0f} ms, exact {hosts['exact_pooled_p99_ms']:.0f} ms", "red"),
        (f"2 s stall: naive p99 {naive['p99_ms']:.1f} ms, from intended start {honest['p99_ms']:,.0f} ms", "amber"),
        (f"Plan: {cap['instances_total']} instances at {cap['normal_peak']['utilisation']:.0%}; naive "
         f"{cap['naive_plan']['instances_total']} gives p99 {cap['naive_plan']['p_latency_ms'] / 1000:.0f} s",
         "purple"),
        (f"Hottest shard: {agg['shards']['before']['hottest_share_of_slowest_1_percent']:.0%} of the global tail; "
         f"after rebalancing global p99 {agg['shards']['before']['global_p99_ms']:.1f} to "
         f"{agg['shards']['after']['global_p99_ms']:.1f} ms", "green"),
    ]
    for i, (s, kind) in enumerate(facts):
        chip(c, 50 + (i % 2) * 860, 925 + (i // 2) * 50, s, kind, size=16, h=40, pad=12)
    legend(c, [("blue", "request path"), ("red", "refuse"), ("amber", "idempotency"), ("green", "shard"),
               ("teal", "histograms"), ("purple", "models and metrics"), ("gray", "outside"),
               ("arrow", "request"), ("dash", "read")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _structures(c, m):
    zone(c, 20, 140, 890, 600, "1. One histogram, bounded error, constant memory", "teal")
    lay = m["layout"]
    c.text(40, 180, f"{m['dataset']['samples']:,} samples: {m['dataset']['mix']}", 14, color=QUIET)
    for x, h in ((40, "structure"), (420, "memory"), (560, "max error"), (700, "p99")):
        c.text(x, 210, h, 15, bold=True, color=PAL["teal"][0])
    for i, s in enumerate(m["structures"]):
        y = 240 + i * 30
        bad = s["max_relative_error"] > 0.05
        c.text(40, y, s["structure"].replace(" (sort every sample)", ""), 15, bold=True)
        c.text(420, y, f"{s['memory_bytes']:,} B", 15)
        c.text(560, y, f"{s['max_relative_error']:.2%}", 15, bold=bad, color=PAL["red"][0] if bad else INK)
        c.text(700, y, _ms(s["values_ms"]["p99"]), 15, bold=bad, color=PAL["red"][0] if bad else INK)
    y = 410
    c.text(40, y, "Bucket layout (2 digits = 7 bits: exact below 128, then 64 slices per power of 2):", 15, bold=True)
    for i, e in enumerate(lay["examples"][:8]):
        x = 40 + (i % 4) * 212
        yy = y + 32 + (i // 4) * 34
        label = (f"{e['value_us']:,} us: [{e['bucket_low_us']:,}, {e['bucket_high_us']:,}]"
                 if e["bucket_high_us"] < 100_000 else f"{e['value_us'] / 1e6:g} s: width "
                                                       f"{e['width_over_low']:.2%}")
        chip(c, x, yy, label, "teal", size=12, h=26, pad=6)
    _lines(c, 40, 520, [
        f"A value v at or above 128 us goes to bucket (shift, top 7 bits): a bucket is at most 1/64 of its low "
        f"edge wide, so its midpoint is within {lay['relative_error_bound']:.2%}. {lay['buckets_by_digits']['2']:,} counters "
        f"cover 1 us to 1 hour; merging is adding counts.",
        "Prometheus' default buckets have one bucket from 250 ms to 500 ms, so its p99 is a guess.",
    ], size=14, step=20, width=830)


def _merge(c, a):
    zone(c, 910, 140, 1780, 600, "2. Merge histograms; never average percentiles", "red")
    for j, h in enumerate(a["hosts"]):
        y0 = 184 + j * 150
        c.text(930, y0, h["case"], 15, bold=True)
        rows = [("average of host p99s", h["average_of_host_p99_ms"], "red"),
                ("merged histograms", h["merged_histogram_p99_ms"], "green"),
                ("exact (all samples)", h["exact_pooled_p99_ms"], "gray")]
        for i, (label, v, kind) in enumerate(rows):
            y = y0 + 30 + i * 30
            c.text(930, y, label, 14, color=QUIET)
            wbar = v / 800 * 430
            c.rect(1130, y, 1130 + wbar, y + 20, 4, PAL[kind][1], PAL[kind][0], 1.4)
            c.text(1130 + wbar + 8, y + 1, _ms(v), 14, bold=True, color=PAL[kind][0])
    w = a["windows"]
    _lines(c, 930, 490, [
        (f"Windows: after {w['normal_minutes']} calm minutes, {w['regression']}. Since start p99 "
         f"{w['p99_since_start_ms']:.1f} ms; last 60 s {w['p99_last_60s_ms']:.0f} ms.", INK, True),
        f"Counter reset: {w['counter_reset']['buckets_that_went_down']} buckets went down, so the delta is "
        f"the new histogram ({w['counter_reset']['delta_count_after_reset_handling']:,} samples).",
    ], size=14, step=20, width=830)


def _omission(c, co):
    zone(c, 20, 620, 890, 1060, "3. Coordinated omission: one 2 s stall, five measurements", "amber")
    s = co["server"]
    c.text(40, 660, f"{s['rate_per_s']:.0f} requests/s for {s['duration_s']:.0f} s, {s['stall']}; p99 on a log axis",
           14, color=QUIET)
    px = _logx(430, 400, 1, 3000)
    short = ["closed loop, waits (naive)", "same + record_corrected", "keeps schedule, from send",
             "keeps schedule, from intended", "open loop"]
    for i, r in enumerate(co["stall"]):
        y = 694 + i * 46
        bad = r["p99_ms"] < 100
        kind = "red" if bad else "green"
        c.text(40, y, short[i], 14, bold=True)
        c.text(250, y + 18, f"{r['count']:,} samples", 12, color=QUIET)
        c.line([(430, y + 10), (830, y + 10)], LIGHT, 2)
        c.circle(px(r["p99_ms"]), y + 10, 8, PAL[kind][0])
        c.text(px(r["p99_ms"]) + (14 if bad else -14), y + 1, _ms(r["p99_ms"]), 14, bold=True,
               color=PAL[kind][0], anchor="l" if bad else "r")
    for v, label in ((1, "1 ms"), (10, "10"), (100, "100"), (1000, "1 s")):
        c.text_c(px(v), 934, label, 12, color=QUIET)
    oc = co["open_vs_closed"]["rows"][-1]
    _lines(c, 40, 960, [
        f"The naive tool lost {co['missing_requests_naive']} requests that users would have sent during the "
        f"stall. Open vs closed at {oc['offered_per_s']:,}/s offered: open p99 {oc['open']['p99_ms']:,.0f} ms "
        f"with {oc['open']['max_in_system']:,} queued; closed loop throttles itself to "
        f"{oc['closed']['throughput_per_s']:.0f}/s and reports {oc['closed']['p99_ms']:.1f} ms.",
    ], size=14, step=20, width=830)


def _tail(c, t):
    zone(c, 910, 620, 1780, 1060, "4. The tail at scale: fan-out to N leaves, then hedge", "purple")
    x0, y0, wd, ht = 990, 900, 330, 210
    c.line([(x0, y0), (x0 + wd, y0)], LIGHT, 2)
    c.line([(x0, y0), (x0, y0 - ht)], LIGHT, 2)
    xs = lambda n: x0 + math.log10(n) / 3 * wd  # noqa: E731
    pts = [(xs(n), y0 - (1 - 0.99 ** n) * ht) for n in [1 + i * 0.5 for i in range(0, 1999)] if n <= 1000]
    c.line(pts, PAL["purple"][0], 3)
    for s in t["simulation"]:
        c.circle(xs(s["fanout"]), y0 - s["share_of_roots_slow"] * ht, 7, PAL["amber"][0])
    for n in (1, 10, 100, 1000):
        c.text_c(xs(n), y0 + 14, f"N={n:,}", 12, color=QUIET)
    for p in (0, 0.5, 1):
        c.text(x0 - 8, y0 - p * ht - 8, f"{p:.0%}", 12, color=QUIET, anchor="r")
    sim100 = next(s for s in t["simulation"] if s["fanout"] == 100)
    _lines(c, 930, 660, [
        (f"Share of requests slower than a leaf p99: line 1 - 0.99^N, dots simulated. N=100: "
         f"{sim100['share_of_roots_slow']:.1%} (predicted {sim100['predicted_share_of_roots_slow']:.1%}).", QUIET,
         False),
    ], size=14, step=20, width=830)
    c.text(1360, 730, "at 40% utilisation", 14, bold=True, color=PAL["purple"][0])
    for x, h in ((1360, "policy"), (1520, "p99"), (1640, "extra work")):
        c.text(x, 760, h, 14, bold=True, color=PAL["purple"][0])
    rows = [r for r in t["hedging"] if r["offered_utilisation"] == 0.4]
    for i, r in enumerate(rows):
        y = 790 + i * 28
        c.text(1360, y, r["name"], 14, bold=True)
        c.text(1520, y, _ms(r["p99_ms"]), 14)
        c.text(1640, y, f"{r['extra_work']:.1%}", 14, bold=r["extra_work"] > 0.1,
               color=PAL["red"][0] if r["extra_work"] > 0.1 else INK)
    _lines(c, 930, 950, [
        "Hedge: send a second copy after the p95 (or p90) and cancel the loser. Tied: queue on two servers, "
        "cancel the twin when one starts; it cuts the tail most but the cancel race costs work.",
    ], size=14, step=20, width=830)


def algorithms() -> Canvas:
    c = Canvas(1140, "Latency percentiles: measure, merge, correct, fan out",
               "Every number is a worked example from scalability/latency-percentiles-capacity-planning/tests/"
               "regression/golden/ (make golden).")
    _structures(c, _g("measuring"))
    _merge(c, _g("aggregation"))
    _omission(c, _g("coordinated_omission"))
    _tail(c, _g("tail_at_scale"))
    legend(c, [("green", "right answer"), ("red", "wrong or costly"), ("gray", "exact"), ("teal", "histogram"),
               ("amber", "simulation"), ("purple", "model")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _loadtest(c, sim):
    w = sim["workload"]
    zone(c, 20, 140, 1780, 460, f"1. Load test on a virtual clock: {w['rate_per_s']:,.0f}/s for "
                                f"{w['duration_s']:.0f} s, {w['backend']}, {w['stall']}", "teal")
    for x, h in ((40, "how latency was measured"), (520, "p99 whole run"), (680, "stall window"),
                 (830, "calm window"), (980, "errors (over 1 s)")):
        c.text(x, 186, h, 15, bold=True, color=PAL["teal"][0])
    c.text(1180, 186, "p99 whole run, log scale", 15, bold=True, color=PAL["teal"][0])
    px = _logx(1180, 560, 1, 3000)
    for i, r in enumerate(sim["runs"]):
        y = 222 + i * 46
        bad = r["latency_ms"]["p99"] < 100
        kind = "red" if bad else "green"
        c.text(40, y, r["name"], 15, bold=True)
        c.text(520, y, _ms(r["latency_ms"]["p99"]), 15, bold=True, color=PAL[kind][0])
        c.text(680, y, _ms(r["windows_p99_ms"]["stall window 10-20 s"]), 15)
        c.text(830, y, _ms(r["windows_p99_ms"]["calm window 20-30 s"]), 15)
        c.text(980, y, f"{r['errors']:,} ({r['error_rate']:.2%})", 15)
        c.line([(1180, y + 10), (1740, y + 10)], LIGHT, 2)
        c.circle(px(r["latency_ms"]["p99"]), y + 10, 8, PAL[kind][0])
    for v, label in ((1, "1 ms"), (10, "10 ms"), (100, "100 ms"), (1000, "1 s")):
        c.text_c(px(v), 412, label, 12, color=QUIET)
    views = sim["service_views"]
    _lines(c, 40, 410, [
        f"Service views of the honest run: merged {views[0]['p99_ms']:,.0f} ms, exact {views[1]['p99_ms']:,.0f} ms, "
        f"stall window {views[3]['p99_ms']:,.0f} ms, calm window {views[4]['p99_ms']:.1f} ms.",
    ], size=14, step=20, width=1100)


def _knee(c, q):
    zone(c, 20, 500, 890, 900, "2. The knee: p99 / service time against utilisation", "amber")
    x0, y0, wd, ht = 90, 830, 500, 260
    c.line([(x0, y0), (x0 + wd, y0)], LIGHT, 2)
    c.line([(x0, y0), (x0, y0 - ht)], LIGHT, 2)
    ux = lambda u: x0 + (u - 0.5) / 0.45 * wd  # noqa: E731
    vy = lambda v: y0 - min(v, 100) / 100 * ht  # noqa: E731
    knee = [k for k in q["knee"] if k["utilisation"] <= 0.95]
    c.line([(ux(k["utilisation"]), vy(k["mm1_p99_x_service"])) for k in knee], PAL["red"][0], 3)
    c.line([(ux(k["utilisation"]), vy(k["mm8_p99_x_service"])) for k in knee], PAL["green"][0], 3)
    for r in q["mmc"]:
        if r["utilisation"] <= 0.95:
            c.circle(ux(r["utilisation"]), vy(r["p99_response_simulated"]), 6, PAL["amber"][0])
    for u in (0.5, 0.6, 0.7, 0.8, 0.9):
        c.text_c(ux(u), y0 + 14, f"{u:.0%}", 12, color=QUIET)
    for v in (0, 50, 100):
        c.text(x0 - 8, vy(v) - 8, f"{v}x", 12, color=QUIET, anchor="r")
    c.text(ux(0.95) + 10, vy(92) - 10, "M/M/1", 14, bold=True, color=PAL["red"][0])
    c.text(ux(0.95) + 10, vy(12.4) - 10, "M/M/8", 14, bold=True, color=PAL["green"][0])
    k75 = next(k for k in q["knee"] if k["utilisation"] == 0.75)
    k90 = next(k for k in q["knee"] if k["utilisation"] == 0.9)
    _lines(c, 660, 560, [
        (f"M/M/1 p99: {k75['mm1_p99_x_service']:.0f}x service at 75%, {k90['mm1_p99_x_service']:.0f}x at 90%.",
         INK, True),
        "Dots: simulation of the same queue.",
        f"One more % of load at 90% adds {k90['mm1_extra_per_1_percent']:.1f}x the service time to the mean; "
        f"at 75% it adds {k75['mm1_extra_per_1_percent']:.2f}x.",
        "Pooling: with 8 workers the same p99 holds to "
        f"{next(p for p in q['pooling'] if p['workers'] == 8)['max_utilisation_for_p99_under_10x_service']:.0%}.",
    ], size=14, step=20, width=210)


def _usl(c, q):
    u = q["usl"]
    zone(c, 910, 500, 1780, 900, "3. USL fitted to a load test (throughput against concurrency)", "purple")
    x0, y0, wd, ht = 990, 830, 470, 260
    c.line([(x0, y0), (x0 + wd, y0)], LIGHT, 2)
    c.line([(x0, y0), (x0, y0 - ht)], LIGHT, 2)
    nx = lambda n: x0 + n / 64 * wd  # noqa: E731
    ty = lambda t: y0 - t / 2400 * ht  # noqa: E731
    c.line([(nx(p["concurrency"]), ty(p["usl_per_s"])) for p in u["points"]], PAL["purple"][0], 3)
    for p in u["points"]:
        kind = "amber" if p["used_for_fit"] else "red"
        c.circle(nx(p["concurrency"]), ty(p["measured_per_s"]), 7, PAL[kind][0])
    for n in (1, 16, 32, 48, 64):
        c.text_c(nx(n), y0 + 14, str(n), 12, color=QUIET)
    for t in (0, 1000, 2000):
        c.text(x0 - 8, ty(t) - 8, f"{t:,}/s", 12, color=QUIET, anchor="r")
    _lines(c, 1490, 560, [
        (f"Peak predicted at N={u['predicted_peak_concurrency']:.0f} ({u['predicted_peak_per_s']:,.0f}/s); "
         f"measured best N={u['measured_best_concurrency']} ({u['measured_best_per_s']:,.0f}/s).", INK, True),
        f"Fit error up to {u['fit_max_relative_error']:.0%} on the amber points (N up to 32). Red points "
        "were not fitted: extrapolating past the tested range is a guess.",
        "Beyond the peak, more threads lower throughput: cap concurrency there.",
    ], size=14, step=20, width=270)


def _plan(c, cp):
    p = cp["plan"]
    f = p["inputs"]
    zone(c, 20, 920, 1180, 1190, "4. Capacity plan: forecast to instances (M/M/c sized to the p99 SLO)", "green")
    steps = [("today", f"{f['current_peak_qps']:,}/s"),
             (f"+{f['monthly_growth']:.0%}/month x {f['months']}", f"{p['forecast_peak_qps']:,.0f}/s"),
             (f"x {f['safety_factor']} safety", f"{p['design_peak_qps']:,.0f}/s"),
             (f"{f['regions']} regions, one down", f"{p['per_region_qps_in_failover']:,.0f}/s"),
             (f"/ {p['per_instance']['capacity']:.0f} per instance", f"{p['instances_per_region'] - 1} + 1"),
             (f"x {f['regions']} regions", f"{p['instances_total']} total")]
    x = 40
    for i, (top, val) in enumerate(steps):
        b = box(c, x, 970, x + 172, 1060, val, [top], "green", title_size=17, line_size=13)
        if i:
            c.arrow([(x - 18, 1015), (x, 1015)])
        x = b.x1 + 22
    pi = p["per_instance"]
    _lines(c, 40, 1080, [
        (f"Per instance: {f['workers_per_instance']} workers x {f['mean_service_ms']:.0f} ms = "
         f"{pi['throughput_at_100_percent']:.0f}/s at 100%, but p99 under {f['slo_latency_ms']:.0f} ms only up to "
         f"{pi['max_utilisation_for_slo']:.0%} ({pi['capacity']:.0f}/s).", INK, False),
        (f"Normal peak: {p['normal_peak']['utilisation']:.0%} busy, p99 {p['normal_peak']['p_latency_ms']:.0f} ms. "
         f"Region and one instance down: {p['region_down_and_one_instance_down']['utilisation']:.0%}, p99 "
         f"{p['region_down_and_one_instance_down']['p_latency_ms']:.0f} ms.", PAL["green"][0], True),
        (f"Naive plan (peak / 100% throughput): {p['naive_plan']['instances_total']} instances, "
         f"{p['naive_plan']['utilisation']:.1%} busy, p99 {p['naive_plan']['p_latency_ms'] / 1000:.0f} s.",
         PAL["red"][0], True),
    ], size=15, step=24, width=1110)


def _shards_alerts(c, agg, cp):
    zone(c, 1200, 920, 1780, 1190, "5. Hottest shard and burn-rate alerts", "red")
    sh = agg["shards"]
    c.text(1220, 960, "shard utilisation, before / after rebalancing", 14, bold=True)
    base = 1090
    for i, (b, a) in enumerate(zip(sh["before"]["shards"], sh["after"]["shards"])):
        x = 1230 + i * 66
        for j, (row, kind) in enumerate(((b, "red" if b["utilisation"] > 0.8 else "amber"), (a, "green"))):
            hgt = row["utilisation"] * 100
            c.rect(x + j * 26, base - hgt, x + j * 26 + 22, base, 3, PAL[kind][1], PAL[kind][0], 1.3)
        c.text_c(x + 24, base + 12, str(i), 12, color=QUIET)
    c.line([(1225, base - 70), (1760, base - 70)], LIGHT, 1.5, dash=True)
    c.text(1762, base - 80, "70%", 11, color=QUIET, anchor="r")
    alerting = cp["alerting"]
    pol = {p["policy"]: p for p in alerting["policies"]}
    mw = pol["multi-window, multi-burn-rate"]
    naive = pol["error ratio above 0.1% over 5 min"]
    fast = mw["incidents"][0]
    slow = mw["incidents"][1]
    _lines(c, 1220, 1118, [
        f"Global p99 {sh['before']['global_p99_ms']:.1f} to {sh['after']['global_p99_ms']:.1f} ms after moving "
        f"{sh['rebalance']['moved_share_of_load']:.0%} of the load.",
        (f"SLO {alerting['slo']:.1%}: multi-window pages a fast burn after {fast['paged_after_min']} min, tickets "
         f"a slow burn after {slow['first_alert_after_min']} min; 0.1% over 5 min: {naive['noise_episodes']} "
         "noise alerts.", INK, False),
    ], size=13, step=19, width=545)


def scaling() -> Canvas:
    q = _g("queueing")
    cp = _g("capacity_plan")
    c = Canvas(1270, "Capacity planning: stall, knee, USL, plan, shards, alerts",
               "scalability/latency-percentiles-capacity-planning/ (Python 3.12). Numbers from load_simulation, "
               "queueing, capacity_plan and aggregation golden files.")
    _loadtest(c, _g("load_simulation"))
    _knee(c, q)
    _usl(c, q)
    _plan(c, cp)
    _shards_alerts(c, _g("aggregation"), cp)
    legend(c, [("green", "meets the SLO or fixed"), ("amber", "measured or simulated"), ("red", "wrong or overloaded"),
               ("purple", "model"), ("teal", "load test")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
