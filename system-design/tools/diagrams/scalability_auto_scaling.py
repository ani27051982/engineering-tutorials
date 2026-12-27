"""Diagrams of system-design/scalability/auto-scaling (Python 3.12).

architecture: the request path (load balancer queue, fleet, database) and the control loop
              (metrics pipeline, controller, desired with a generation, reconciler with a
              launch breaker), plus one instance's lifecycle with its delays.
algorithms:   (1) the target-tracking formula on worked cases; (2) what the stabilisation
              windows do to a series of recommendations; (3) the first three minutes of a
              flash crowd, scaling on CPU against scaling on requests per instance;
              (4) the scaling metric for an IO-bound service.
scaling:      the virtual-clock load test: (1) demand against ready capacity through the
              flash crowd; (2) cost against the SLO for every policy on every traffic shape;
              (3) three failures with and without their mitigation; (4) a partitioned
              consumer group.

Every number drawn is read from scalability/auto-scaling/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "scalability/auto-scaling"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _bar(c, x, y, w, h, kind, label=None, size=14):
    """A horizontal bar with an optional value label to its right; returns the label's right edge."""
    w = max(w, 3)
    c.rect(x, y, x + w, y + h, 5, PAL[kind][1], PAL[kind][0], 1.6)
    if label is None:
        return x + w
    return c.text(x + w + 8, y + (h - 17) / 2, label, size, bold=True, color=PAL[kind][0])[2]


def _step_line(c, pts, color, sw=3.0):
    """A staircase through ``pts`` (each value holds until the next point)."""
    out = []
    for (x0, y0), (x1, _) in zip(pts, pts[1:]):
        out += [(x0, y0), (x1, y0)]
    out.append(pts[-1])
    c.line(out, color, sw)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    s = sim["setup"]
    c = Canvas(1430, "Auto-scaling: a control loop around a fleet",
               "scalability/auto-scaling/ (Python 3.12, standard library). Delays and limits of the load test "
               "(load_simulation.json); make run serves the same loop on port 18134.")

    zone(c, 20, 130, 1780, 565, f"Control loop: scrape every {s['scrape_s']:g} s, decide every {s['interval_s']:g} s "
                                "on a window, write desired with compare-and-set", "purple")
    mp = box(c, 40, 180, 370, 420, "Metrics pipeline", [f"scrape every {s['scrape_s']:g} s", f"window {s['window_s']:g}"
                                                         " s, lag", "CPU, in flight, backlog,", "req/s, p95 latency",
                                                         "can go down (outage)"], "purple", title_size=20,
             line_size=16)
    ctl = box(c, 460, 180, 920, 420, "Controller", ["1. read the window; stale > 90 s: freeze",
                                                    "2. policy recommends a size", "3. stabilise: up and down windows",
                                                    "4. rate limit: max(4, 100%) a step", f"5. clamp to [min {s['min']},"
                                                    f" max {s['max']}]", "6. write desired if generation unchanged"],
              "purple", title_size=20, line_size=16)
    c.text_c(ctl.cx, 442, "policies: threshold, step, target tracking,", 16, color=QUIET)
    c.text_c(ctl.cx, 466, "predictive, scheduled", 16, color=QUIET)
    des = box(c, 1010, 200, 1250, 400, "desired", ["with a generation", "(compare-and-set:", "a stale writer gets",
                                                   "a conflict)"], "purple", title_size=20, line_size=16)
    rec = box(c, 1340, 180, 1760, 420, "Reconciler", ["launch until active = desired", "scale-in victims: not ready first,",
                                                      "then least busy, newest first", "drain, then terminate",
                                                      "breaker: 3 failed launches -> pause"], "purple", title_size=20,
              line_size=16)
    op = box(c, 980, 455, 1280, 545, "Operator", ["PUT /config: min and max"], "gray", title_size=20,
             line_size=16)
    c.arrow([(mp.x1, 300), (ctl.x0, 300)])
    c.arrow([(ctl.x1, 300), (des.x0, 300)])
    c.arrow([(des.x1, 300), (rec.x0, 300)])
    c.arrow([(op.cx, op.y0), (op.cx, des.y1)], dash=True)

    zone(c, 20, 655, 1780, 1065, "Request path: every request waits in one queue for a free slot on a ready instance",
         "blue")
    cl = box(c, 40, 735, 240, 895, "Clients", ["steady, daily,", "flash crowd,", "slow ramp"], "gray",
             title_size=20, line_size=16)
    lb = box(c, 360, 725, 690, 905, "Load balancer queue", ["FIFO, least outstanding", f"queue limit {s['queue_limit']:,}"
                                                             " -> shed", f"deadline {s['deadline_s']:g} s -> timed out",
                                                             "only READY instances"], "blue", title_size=20,
             line_size=16)
    c.arrow([(cl.x1, 815), (lb.x0, 815)])
    c.text_c(298, 793, "POST /work", 16, color=QUIET)
    fx0, fx1, fy0, fy1 = 800, 1370, 705, 1045
    c.rect(fx0, fy0, fx1, fy1, 16, PAL["green"][1], PAL["green"][0], 2.5)
    c.text(fx0 + 18, fy0 + 14, "Fleet (instances by state)", 19, bold=True, color=PAL["green"][0])
    states = [("ready", "green", "serving, all slots"), ("ready", "green", "serving, all slots"),
              ("ready, warming", "teal", "slow start, cold cache"), ("booting", "amber", "billed, not serving"),
              ("draining", "red", "finishing work, no new")]
    for i, (st, kind, note) in enumerate(states):
        y = fy0 + 58 + i * 54
        b = chip(c, fx0 + 24, y, f"i-{i + 1:04d}  {st}", kind, size=16, h=38, pad=12)
        c.text(b.x1 + 16, y + 10, note, 16, color=QUIET)
    c.arrow([(lb.x1, 815), (fx0, 815)])
    c.text_c(743, 793, "dispatch", 16, color=QUIET)
    db = box(c, 1480, 735, 1760, 895, "Database", ["cache misses from", "cold instances", "(a herd: failure 7)"],
             "gray", title_size=20, line_size=16)
    c.arrow([(fx1, 815), (db.x0, 815)])
    c.text_c(1423, 793, "IO", 16, color=QUIET)
    _lines(c, 40, 930, [
        ("Above max, demand queues and then is dropped:", PAL["red"][0], True),
        "shed when the queue is full (fast 503), timed out after the deadline (slow 503), lost when scale-in "
        "kills an instance with requests in flight (draining prevents it).",
    ], size=16, step=24, width=720)

    # The loop closes in the gap between the two layers.
    c.arrow([(1000, fy0), (1000, 610), (205, 610), (205, mp.y1)], "samples", at=(600, 610), label_size=17)
    c.arrow([(1550, rec.y1), (1550, 610), (1250, 610), (1250, fy0)], "launch / drain", at=(1400, 610), label_size=17)

    zone(c, 20, 1125, 1780, 1345, "One instance's life: billed from launch, useful from ready (load-test settings)",
         "green")
    c.arrow([(1200, fy1), (1200, 1125)], dash=True, color=PAL["green"][0])
    c.text(1214, 1085, "each instance goes through this", 16, color=QUIET)
    t_ready = s["time_to_ready_s"]
    t_warm = t_ready + s["warmup_s"]
    x0, scale, y0, y1 = 60, 6.4, 1180, 1220
    segs = [(0, 60, "booting", "amber"), (60, t_ready, "app", "amber"),
            (t_ready, t_warm, "ready, warming up", "teal"), (t_warm, t_warm + 50, "ready", "green")]
    for a, b, label, kind in segs:
        c.rect(x0 + a * scale, y0, x0 + b * scale, y1, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text_c(x0 + (a + b) / 2 * scale, (y0 + y1) / 2, label, 16)
    for t in (0, 60, t_ready, t_warm):
        c.text_c(x0 + t * scale, y1 + 16, f"{t:g} s", 16, color=QUIET)
    end, dx = x0 + (t_warm + 50) * scale, 1420
    c.rect(dx, y0, dx + 320, y1, 6, PAL["red"][1], PAL["red"][0], 2)
    c.text_c(dx + 160, (y0 + y1) / 2, "draining, up to 30 s", 16)
    c.arrow([(end, (y0 + y1) / 2), (dx, (y0 + y1) / 2)], "scale-in", label_size=16)
    _lines(c, 60, 1262, [
        (f"A decision made now is capacity {t_ready:g} s from now: scale on the signal that leads demand, and keep "
         "enough headroom to cover the delay.", INK, True),
        "Readiness: the probe passes only after boot and app start; not-ready instances get no traffic and count as "
        "using nothing in the formula, so the controller does not scale up twice for one spike.",
    ], size=16, step=25, width=1690)
    legend(c, [("purple", "control loop"), ("blue", "request path"), ("green", "fleet, ready"), ("teal", "warming up"),
               ("amber", "booting"), ("red", "draining"), ("gray", "outside"), ("arrow", "flow"),
               ("dash", "other writers"), ("dash-green", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _formula(c, d):
    zone(c, 20, 130, 890, 640, "1. Target tracking: desired = ceil(current x metric / target)", "blue")
    c.text(40, 176, "worked cases (decisions.json)", 15, bold=True, color=QUIET)
    y = 206
    for case in d["target_tracking"]:
        c.text(40, y, case["case"], 14)
        c.text(470, y, f"{case['desired_before']} -> {case['recommended']}", 14, bold=True,
               color=PAL["blue"][0] if case["recommended"] != case["desired_before"] else QUIET)
        c.text(560, y, case["reason"], 13, mono=True, color=QUIET)
        y += 30
    _lines(c, 40, y + 12, [
        ("Tolerance: inside 10% of the target, nothing changes (no churn on noise).", INK, True),
        "Not-ready instances count as using nothing, so 6 ready at 90% with 4 booting is on target.",
        "CPU stops at 100%: one CPU step can only multiply the fleet by 1/0.6 = 1.67, whatever the demand. "
        "Requests per instance has no ceiling, so it reaches the right size in one step.",
    ], size=14, step=21, width=830)


def _windows(c, d):
    zone(c, 910, 130, 1780, 640, "2. Stabilisation windows on the same recommendations", "purple")
    st = d["stabilisation"]
    recs = st["recommendations"]
    configs = ["no windows", "down window 60 s", "up window 30 s, down window 60 s"]
    x0, x1, y0, y1 = 1000, 1740, 200, 440
    top = max(recs) + 1

    def px(i):
        return x0 + i * (x1 - x0) / (len(recs) - 1)

    def py(v):
        return y1 - v / top * (y1 - y0)

    for v in range(0, top + 1, 2):
        c.line([(x0, py(v)), (x1, py(v))], (235, 238, 242), 1)
        c.text(x0 - 14, py(v) - 8, str(v), 12, anchor="r", color=QUIET)
    for i, r in enumerate(recs):
        c.circle(px(i), py(r), 6, PAL["gray"][0])
    kinds = ("red", "green", "amber")
    for k, kind in zip(configs, kinds):
        _step_line(c, [(px(i), py(x["desired"])) for i, x in enumerate(st[k])], PAL[kind][0], 3)
    c.text(x0, y1 + 10, "one decision every 15 s (12 decisions); grey dots: what the policy recommended", 13,
           color=QUIET)
    y = y1 + 40
    for k, kind in zip(configs, kinds):
        seq = [x["desired"] for x in st[k]]
        moves = sum(1 for a, b in zip(seq, seq[1:]) if a != b)
        c.line([(930, y + 9), (970, y + 9)], PAL[kind][0], 4)
        c.text(980, y, f"{k}: {moves} change{'s' if moves != 1 else ''}, ends at {seq[-1]}", 14, bold=True,
               color=PAL[kind][0])
        y += 28
    _lines(c, 930, y + 4, ["Down window: use the highest recommendation of the window (slow, safe scale-in). Up "
                           "window: the lowest (slow scale-up, rarely wanted)."], size=14, step=20, width=830)


def _flash(c, d):
    zone(c, 20, 660, 890, 1290, "3. Flash crowd at 600 s: the first three minutes", "amber")
    traces = d["flash_traces"]
    x0, x1, y0, y1 = 100, 860, 750, 1060
    names = ["target CPU 60%", "target 6 req/s per instance"]
    first = traces[names[0]]
    t0, t1 = int(first[0]["t"]), int(first[-1]["t"])
    top = max(max(x["to"] for x in tr) for tr in traces.values()) + 2

    def px(t):
        return x0 + (t - t0) / (t1 - t0) * (x1 - x0)

    def py(v):
        return y1 - v / top * (y1 - y0)

    for v in range(0, top + 1, 8):
        c.line([(x0, py(v)), (x1, py(v))], (235, 238, 242), 1)
        c.text(x0 - 12, py(v) - 8, str(v), 12, anchor="r", color=QUIET)
    for t in range(t0, t1 + 1, 60):
        c.text_c(px(t), y1 + 16, f"{t:g} s", 12, color=QUIET)
    kinds = ("red", "green")
    for name, kind in zip(names, kinds):
        _step_line(c, [(px(x["t"]), py(x["to"])) for x in traces[name]], PAL[kind][0], 3.5)
    c.text(x0, y0 - 30, "desired instances after each decision", 13, color=QUIET)
    y = y1 + 44
    for name, kind in zip(names, kinds):
        tr = traces[name]
        c.line([(40, y + 9), (80, y + 9)], PAL[kind][0], 4)
        peak = max(x["to"] for x in tr)
        t_peak = next(x["t"] for x in tr if x["to"] == peak)
        c.text(90, y, f"{name}: {tr[0]['from']} -> {peak} instances, {t_peak - tr[0]['t']:g} s after the spike "
                      f"(metric at {t1} s: {tr[-1]['value']:.2f})", 14, bold=True, color=PAL[kind][0])
        y += 28
    _lines(c, 40, y + 4, ["CPU saturates, so its fleet grows about 1.67x per step at best; requests per instance "
                          "measures demand, not what the busy fleet can do, so it asks for 32 instances within 75 s "
                          "(the metric is a 60 s average). Both wait 70 s for each launch to become ready."], size=14,
           step=20, width=830)


def _metric(c, m):
    zone(c, 910, 660, 1780, 1290, "4. Which metric, for an IO-bound service (metric_choice.json)", "teal")
    w = m["workload"]
    c.text(930, 702, f"{w['cpu_s']:g} s CPU and {w['io_s']:g} s waiting per request: full slots at "
                     f"{w['cpu_at_full_slots']:.0%} CPU", 14, bold=True)
    runs = m["runs"]
    worst_h = max(r["instance_hours"] for r in runs)
    y = 744
    c.text(1290, y, "instance-hours", 13, bold=True, color=QUIET)
    c.text(1590, y, "dropped", 13, bold=True, color=QUIET)
    y += 26
    for r in runs:
        bad = r["dropped"] > 0
        kind = "red" if r["drop_rate"] > 0.01 else ("amber" if bad or r["instance_hours"] > 2 * runs[2][
            "instance_hours"] else "green")
        label = r["policy"].replace(" (60% of 8 slots)", "").replace(" (below the floor)", ", below floor")
        c.text(930, y + 4, label, 14)
        _bar(c, 1290, y, 200 * r["instance_hours"] / worst_h, 24, kind, f"{r['instance_hours']:.1f}", 13)
        c.text(1590, y + 4, f"{r['dropped']:,} ({r['drop_rate']:.1%})", 13, bold=bad,
               color=PAL["red"][0] if bad else QUIET)
        y += 38
    _lines(c, 930, y + 8, [
        ("CPU never passes 10%, so CPU rules keep the minimum while half the requests time out.", PAL["red"][0], True),
        "In flight, backlog and requests per instance track the slots and meet the SLO at the same cost. A latency "
        "target just below the p95 of an idle fleet can never be met: it runs to max and stays there.",
    ], size=14, step=20, width=830)


def algorithms() -> Canvas:
    c = Canvas(1390, "Auto-scaling: formulas, windows, reaction and the scaling signal",
               "Every panel is a worked example from scalability/auto-scaling/tests/regression/golden/ (make golden).")
    d = golden(PATTERN, "decisions.json")
    _formula(c, d)
    _windows(c, d)
    _flash(c, d)
    _metric(c, golden(PATTERN, "metric_choice.json"))
    legend(c, [("green", "meets the SLO or settles"), ("amber", "slow or costly"), ("red", "drops or flaps"),
               ("blue", "scaled"), ("gray", "recommended")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _capacity_plot(c, sim):
    zone(c, 20, 130, 1780, 600, "1. Flash crowd (x10 in 30 s at 600 s): demand against what the ready fleet can "
                                "serve at 100% CPU", "blue")
    runs = {r["name"]: r for r in sim["shapes"]["flash"]["runs"]}
    per = sim["setup"]["rps_per_instance_at_100pct"]
    show = [("target CPU 60%", "red"), ("target 6 req/s per instance", "amber"), ("fixed for the peak", "green")]
    x0, x1, y0, y1 = 110, 1180, 210, 540
    horizon = sim["setup"]["horizon_s"]
    top = 400.0

    def px(t):
        return x0 + t / horizon * (x1 - x0)

    def py(v):
        return y1 - min(v, top) / top * (y1 - y0)

    for v in range(0, int(top) + 1, 100):
        c.line([(x0, py(v)), (x1, py(v))], (235, 238, 242), 1)
        c.text(x0 - 12, py(v) - 8, f"{v}", 12, anchor="r", color=QUIET)
    for t in range(0, int(horizon) + 1, 300):
        c.text_c(px(t), y1 + 16, f"{t} s", 12, color=QUIET)
    demand = runs["fixed for the peak"]["series"]
    c.line([(px(p[0]), py(p[1])) for p in demand], INK, 4)
    for name, kind in show:
        _step_line(c, [(px(p[0]), py(p[2] * per)) for p in runs[name]["series"]], PAL[kind][0], 3)
    c.text(x0, y0 - 34, "req/s: demand (black) and ready instances x 10 req/s (an instance serves half of it in its "
                         "first 60 s)", 13, color=QUIET)
    y = 200
    c.line([(1220, y + 9), (1260, y + 9)], INK, 4)
    c.text(1270, y, "demand", 14, bold=True)
    y += 34
    for name, kind in show:
        r = runs[name]
        c.line([(1220, y + 9), (1260, y + 9)], PAL[kind][0], 4)
        c.text(1270, y, name, 14, bold=True, color=PAL[kind][0])
        c.text(1270, y + 22, f"{r['instance_hours']:.1f} inst-h, {r['dropped']:,} dropped ({r['drop_rate']:.0%}), "
                             f"p99 {r['latency_ms']['p99']:,.0f} ms", 13, color=QUIET)
        y += 60
    _lines(c, 1220, y + 6, ["Reactive scaling cannot beat a 70 s boot when demand jumps 10x in 30 s: plan for it "
                            "(a scheduled floor, example 4) or keep headroom."], size=14, step=20, width=540)


def _cost_grid(c, sim):
    zone(c, 20, 620, 1780, 1060, "2. Cost against the SLO (p99 <= 1 s, <= 0.1% dropped): instance-hours and "
                                 "dropped share per 30-minute run", "green")
    shapes = sim["shapes"]
    keys = [k for k in ("steady", "daily", "flash", "ramp") if k in shapes]
    policies = [r["name"] for r in shapes[keys[0]]["runs"]]
    cx0, colw = 470, 320
    for j, k in enumerate(keys):
        c.text_c(cx0 + j * colw + colw / 2, 676, f"{k} (peak {shapes[k]['peak_rps']:g} req/s)", 15, bold=True)
    for i, name in enumerate(policies):
        y = 706 + i * 52
        c.text(40, y + 12, name, 15)
        for j, k in enumerate(keys):
            r = shapes[k]["runs"][i]
            kind = "green" if r["meets_slo"] else "red"
            x = cx0 + j * colw + 10
            c.rect(x, y, x + colw - 20, y + 42, 8, PAL[kind][1], PAL[kind][0], 1.6)
            c.text_c(x + (colw - 20) / 2, y + 21, f"{r['instance_hours']:.2f} h, {r['drop_rate']:.1%} dropped", 14,
                     bold=not r["meets_slo"])

    def share(shape):  # what target CPU 60% costs of the fixed fleet
        hours = {r["name"]: r["instance_hours"] for r in shapes[shape]["runs"]}
        return hours["target CPU 60%"] / hours["fixed for the peak"]

    c.text(40, 1024, "Green meets the SLO. Fixed-for-the-peak always does; target tracking meets it at "
                     f"{share('daily'):.0%} of that cost on the daily shape and {share('ramp'):.0%} on the ramp (steady: the same); nothing reactive "
                     "survives the flash crowd.", 14,
           color=QUIET)


def _failures(c, sim):
    zone(c, 20, 1080, 1180, 1500, "3. Failures, without and with the mitigation (dropped requests)", "red")
    titles = {"metrics_outage": "metrics pipeline down 600 to 1100 s", "bad_deploy": "bad deploy at 200 s",
              "cold_cache_herd": "cold caches hit the database"}
    worst = max(r["dropped"] for rows in sim["failures"].values() for r in rows) or 1
    y = 1124
    for key in ("metrics_outage", "bad_deploy", "cold_cache_herd"):
        rows = sim["failures"][key]
        c.text(40, y, titles[key], 15, bold=True)
        y += 26
        for i, r in enumerate(rows):
            kind = "green" if r["dropped"] == 0 else ("red" if i < len(rows) - 1 else "amber")
            c.text(60, y + 3, r["name"], 14)
            label = f"{r['dropped']:,}"
            if r["failed_launches"]:  # the breaker saves launches here, not requests
                label += f", {r['failed_launches']} failed launches"
            _bar(c, 420, y, 560 * r["dropped"] / worst, 22, kind, label, 13)
            y += 30
        y += 8


def _partitions(c, p):
    zone(c, 1200, 1080, 1780, 1500, "4. Consumer group on 12 partitions", "purple")
    runs = {r["name"]: r for r in p["runs"]}
    rows = [("max 12 consumers", runs["12 partitions, max 12 consumers"]),
            ("max 24 consumers", runs["12 partitions, max 24 consumers"]),
            ("24 partitions", runs["24 partitions, max 24 consumers"]),
            ("eager, no window", runs["12 partitions, eager, no down window"]),
            ("cooperative, 300 s", runs["12 partitions, cooperative, down window 300 s"])]
    c.text(1220, 1124, "consumer-h", 13, bold=True, color=QUIET)
    c.text(1350, 1124, "idle-h", 13, bold=True, color=QUIET)
    c.text(1450, 1124, "paused s", 13, bold=True, color=QUIET)
    c.text(1560, 1124, "lag drained", 13, bold=True, color=QUIET)
    y = 1150
    for label, r in rows:
        c.text(1220, y, label, 14, bold=True)
        y += 22
        drained = "never" if r["lag_drained_after_burst_s"] is None else f"{r['lag_drained_after_burst_s']:g} s"
        c.text(1220, y, f"{r['consumer_hours']:.2f}", 14)
        c.text(1350, y, f"{r['idle_consumer_hours']:.2f}", 14,
               color=PAL["red"][0] if r["idle_consumer_hours"] else INK, bold=bool(r["idle_consumer_hours"]))
        c.text(1450, y, f"{r['paused_partition_s']:,.0f}", 14)
        c.text(1560, y, drained, 14, color=PAL["red"][0] if r["lag_drained_after_burst_s"] is None else INK,
               bold=r["lag_drained_after_burst_s"] is None)
        y += 30
    c.text(1220, y + 2, "Consumers above the partition count sit idle.", 13, color=QUIET)


def scaling() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    c = Canvas(1600, "Auto-scaling at scale: the load test",
               "Virtual clock, same numbers on every machine (load_simulation.json, partitions.json); make load-test "
               "prints the tables and then runs a real HTTP burst.")
    _capacity_plot(c, sim)
    _cost_grid(c, sim)
    _failures(c, sim)
    _partitions(c, golden(PATTERN, "partitions.json"))
    legend(c, [("green", "meets the SLO or no loss"), ("amber", "mitigated, some loss"), ("red", "fails the SLO"),
               ("purple", "consumer group")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
