"""Diagrams of system-design/messaging/back-pressure (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
messaging/back-pressure/tests/regression/golden/*.json, so the images show
what the lesson code produced (Little's law and the crash without
back-pressure, a burst into a bounded queue under each policy, credit
windows, AIMD, the virtual-clock load test, adaptive concurrency limits,
tenant fairness and partition lag).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "messaging/back-pressure"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=17, color=QUIET, step=24):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _ms(x):
    return f"{x / 1000:.1f} s" if x >= 10000 else f"{x:.0f} ms"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(960, "Back-pressure: an ingestion pipeline whose slow end slows its fast end",
               "messaging/back-pressure/ (Go, standard library). Data flows right; back-pressure flows left until a "
               "caller waits, retries later, or data is dropped.")
    cl = box(c, 30, 250, 250, 420, "Producers", ["clients of", "several tenants", "POST /events"], "gray")
    ed = box(c, 290, 230, 560, 440, "Edge (service.go)", ["token bucket per tenant", "over its rate:", "429 + Retry-After",
                                                          "batch > burst: 413"], "amber", title_size=20, line_size=16)
    zone(c, 600, 140, 1500, 560, "Pipeline (pipeline.go)", "blue")
    en = box(c, 625, 200, 865, 330, "Entry queue", ["block / drop newest /", "drop oldest / sample", "or spill (spill.go)"],
             "blue", title_size=19, line_size=15)
    dk = box(c, 625, 400, 865, 520, "Spill file", ["FIFO behind memory,", "capped; full: drop"], "gray", title_size=19,
             line_size=15)
    ing = box(c, 905, 200, 1035, 330, "ingest", ["1 worker"], "teal", title_size=19, line_size=15)
    eq = box(c, 1075, 200, 1225, 330, "enrich queue", ["block, 128"], "blue", title_size=17, line_size=15)
    ew = box(c, 1265, 200, 1475, 330, "enrich x2", ["waits for a credit", "before handing on"], "teal", title_size=19,
             line_size=15)
    sq = box(c, 1265, 400, 1475, 520, "sink queue", ["block, 128 =", "credits granted"], "blue", title_size=17,
             line_size=15)
    wr = box(c, 960, 400, 1225, 520, "writer", ["pulls one, waits for", "a slot in the limit"], "purple", title_size=19,
             line_size=15)
    zone(c, 1540, 140, 1780, 560, "Slow sink (sink.go)", "red")
    sk = box(c, 1560, 200, 1760, 520, "database", ["20 slots x 20 ms", "= 1,000 writes/s", "more queued inside:", "each write slower",
                                                    "(contention)"], "red", title_size=19, line_size=15)

    c.arrow([(cl.x1, 335), (ed.x0, 335)])
    c.arrow([(ed.x1, 265), (en.x0, 265)], "202", at=(580, 235), label_size=15)
    c.arrow([(745, en.y1), (745, dk.y0)], dash=True)
    c.text(755, 352, "spill", 15, color=QUIET)
    c.arrow([(en.x1, 265), (ing.x0, 265)])
    c.arrow([(ing.x1, 265), (eq.x0, 265)])
    c.arrow([(eq.x1, 265), (ew.x0, 265)])
    c.arrow([(1370, ew.y1), (1370, sq.y0)])
    c.arrow([(sq.x0, 460), (wr.x1, 460)])
    c.arrow([(1092, wr.y1), (1092, 545), (1520, 545), (1520, 470), (sk.x0, 470)], "write (limit: Vegas, gradient or static)",
            at=(1300, 545), label_size=15)

    red = PAL["red"][0]
    c.arrow([(wr.x0 + 40, wr.y0), (wr.x0 + 40, 370), (1440, 370), (1440, ew.y1)], color=red, dash=True)
    c.text(1050, 355, "request(1) per message pulled: a credit", 14, color=red, bg=WHITE)
    c.arrow([(1400, ew.y0), (1400, 186), (1190, 186), (1190, eq.y0)], color=red, dash=True)
    c.text(1255, 150, "no credit: enrich stops taking", 14, color=red, bg=WHITE)
    c.arrow([(1120, eq.y0), (1120, 186), (970, 186), (970, ing.y0)], color=red, dash=True)
    c.text(880, 158, "enrich queue full: ingest blocks", 14, color=red, bg=WHITE)
    c.arrow([(en.x0 + 20, en.y0), (en.x0 + 20, 180), (430, 180), (430, ed.y0)], color=red, dash=True)
    c.text(300, 150, "entry full: wait, then 503 + Retry-After", 14, color=red, bg=WHITE)

    zone(c, 30, 600, 880, 870, "Observability", "green")
    box(c, 50, 650, 450, 780, "GET /metrics", ["queue depth per stage, credits,", "concurrency limit, in flight,",
                                                "messages by outcome, e2e latency"], "green", title_size=19, line_size=15)
    box(c, 470, 650, 860, 780, "JSON log per request", ["request id (X-Request-Id),", "tenant, accepted, dropped,",
                                                         "rejected, status"], "green", title_size=19, line_size=15)
    _para(c, 50, 800, "GET /stats returns the same snapshot as JSON; POST /admin/sink slows or pauses the fake sink "
                      "to watch the pressure travel left.", 810, 15, step=21)
    zone(c, 920, 600, 1780, 870, "Across a broker (broker_and_partitions example)", "purple")
    box(c, 945, 650, 1200, 780, "Log (Kafka)", ["8 partitions", "keeps the backlog", "durably"], "gray", title_size=19,
        line_size=15)
    cn = box(c, 1260, 650, 1560, 780, "Consumer", ["buffer per partition,", "pause at 500, resume", "at 250"], "purple",
             title_size=19, line_size=15)
    c.arrow([(1200, 690), (cn.x0, 690)], "fetch", at=(1230, 668), label_size=14)
    c.arrow([(cn.x0, 750), (1200, 750)], "pause(p)", at=(1230, 770), label_size=14, color=red, dash=True)
    c.text(1580, 660, "Lag grows in", 15, color=QUIET)
    c.text(1580, 682, "the log, not in", 15, color=QUIET)
    c.text(1580, 704, "the consumer's", 15, color=QUIET)
    c.text(1580, 726, "memory.", 15, color=QUIET)
    _para(c, 945, 800, "The broker is the bounded, durable buffer: a consumer that falls behind only lets lag grow; "
                       "lag is the back-pressure signal to scale on.", 810, 15, step=21)
    legend(c, [("blue", "bounded queue"), ("teal", "stage worker"), ("purple", "pull / limit"), ("amber", "edge"),
               ("red", "slow sink"), ("arrow", "data"), ("dash", "back-pressure signal")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _no_bp_panel(c: Canvas) -> None:
    g = _g("no_back_pressure")
    zone(c, 20, 140, 890, 700, "1. No back-pressure (no_back_pressure.json)", "red")
    _para(c, 40, 176, "1,500 msg/s into a sink that writes 1,000 msg/s, every queue unbounded. Little's law: "
                      "wait = depth / throughput.", 830, 16, step=22)
    y = 236
    for x, h in [(40, "t"), (120, "queue depth"), (330, "predicted wait"), (520, "measured"), (680, "memory")]:
        c.text(x, y, h, 16, bold=True)
    for r in g["littles_law"]:
        y += 30
        c.text(40, y, f"{r['at_s']:.0f} s", 15)
        _bar(c, 120, y + 2, 120 * r["queue_depth"] / 15200, 18, "red", f"{r['queue_depth']:,}", 14)
        c.text(330, y, _ms(r["predicted_wait_ms"]), 15, mono=True)
        meas = "lost in crash" if r["measured_wait_ms"] < 0 else _ms(r["measured_wait_ms"])
        c.text(520, y, meas, 15, mono=True)
        c.text(680, y, f"{r['memory_mb']:.1f} MB", 15, mono=True)
    y += 44
    u, rt = g["unbounded"], g["with_client_retries"]
    y = _para(c, 40, y, f"The queue grows {g['expected_growth_per_s']} msg/s; at 16 MiB the process dies at "
                        f"{u['first_crash_at_s']:.1f} s and loses {u['drop_events']['lost_in_crash']:,} messages "
                        f"(predicted {g['expected_oom_after_s']:.1f} s).", 830, 15, step=21)
    y += 8
    y = _para(c, 40, y, f"Add client retries after a 2 s timeout: {rt['sends_per_message']:.2f} sends per message, "
                        f"{rt['crashes']} crashes (first at {rt['first_crash_at_s']:.1f} s), goodput "
                        f"{rt['goodput_10_30_s_per_s']:.0f}/s instead of {u['goodput_10_30_s_per_s']:.0f}/s, "
                        f"{rt['duplicates_written']:,} duplicates written.", 830, 15, step=21)
    # Memory over time, both runs, against the 16 MiB limit.
    x0, y0, w, h = 110, y + 14, 560, 690 - y - 44
    c.rect(x0, y0, x0 + w, y0 + h, 4, None, (203, 208, 216), 1.5)
    lim = y0 + h - h * 16 / 18
    c.line([(x0, lim), (x0 + w, lim)], PAL["gray"][0], 2, dash=True)
    c.text(x0 + w + 8, lim - 10, "16 MiB: crash", 13, color=QUIET)
    for key, kind in [("unbounded_timeline", "red"), ("with_retries_timeline", "amber")]:
        pts = [(x0, y0 + h)] + [(x0 + w * p["t_s"] / 60, y0 + h - h * p["memory_mb"] / 18) for p in g[key]]
        c.line(pts, PAL[kind][0], 3)
    c.text(x0 - 8, y0 + h - 10, "0", 13, anchor="r", color=QUIET)
    c.text(x0, y0 + h + 4, "0 s", 13, color=QUIET)
    c.text(x0 + w, y0 + h + 4, "60 s", 13, anchor="r", color=QUIET)
    c.text(x0 + w + 8, y0 + h - 44, "memory: no retries", 13, color=PAL["red"][0])
    c.text(x0 + w + 8, y0 + h - 24, "with retries", 13, color=PAL["amber"][0])


def _burst_panel(c: Canvas) -> None:
    g = _g("blocking_and_drops")
    zone(c, 910, 140, 1780, 700, "2. A burst of 12 into a queue of 4 (blocking_and_drops.json)", "blue")
    y = 190
    c.text(930, y, "kept (in order)", 15, color=PAL["green"][0], bold=True)
    c.text(1100, y, "lost", 15, color=PAL["red"][0], bold=True)
    c.text(1170, y, "still at the producer", 15, color=PAL["amber"][0], bold=True)
    y += 40
    for r in g["burst"]:
        kept, lost = set(r["kept_in_order"]), set(r["lost"] or [])
        wait = set(r.get("still_at_producer") or [])
        c.text(930, y, r["policy"], 16, bold=True)
        for i in range(1, 13):
            kind = "green" if i in kept else "red" if i in lost else "amber" if i in wait else "gray"
            x = 1260 + (i - 1) * 40
            stroke, fill = PAL[kind]
            c.rect(x, y - 2, x + 32, y + 26, 5, fill, stroke, 2)
            c.text_c(x + 16, y + 12, str(i), 14)
        y += 36
        y = _para(c, 950, y, r["comment"], 800, 14, step=19) + 12
    last = g["propagation"][-1]
    _para(c, 930, y + 4, f"Propagation through three blocking queues of 4 and a slow sink: by tick {last['tick']} every queue holds "
                         f"4 and the producer {last['producer']}; blocked: {last['blocked'].strip('[]')}.", 830, 15,
          step=21)


def _credit_panel(c: Canvas) -> None:
    g = _g("credit_flow_control")
    zone(c, 20, 720, 890, 1230, "3. Credits and windows (credit_flow_control.json)", "purple")
    t = g["demand_totals"]
    y = _para(c, 40, 756, f"request(n): {g['demand_setup']}. Totals: requested {t['requested']}, used {t['used']}, "
                          f"the publisher waited {t['sender_waits']} times and never overflowed the buffer.", 830, 15,
              step=21)
    y += 14
    c.text(40, y, "HTTP/2-style window, 40 ms round trip, receiver 1,000 msg/s (1 KiB each):", 16, bold=True)
    y += 36
    for r in g["window"]:
        c.text(40, y + 2, f"{r['window_kib']} KiB", 15)
        _bar(c, 140, y, 0.42 * r["bound_window_over_rtt_per_s"], 14, "gray", "", 14)
        _bar(c, 140, y + 16, 0.42 * r["measured_per_s"], 14, "purple", "", 14)
        c.text(600, y + 6, f"{r['measured_per_s']:.0f}/s of a {r['bound_window_over_rtt_per_s']:.0f}/s bound", 15,
               color=QUIET)
        y += 44
    _para(c, 40, y + 4, f"Bandwidth-delay product: 1,000 msg/s x 40 ms = {g['bdp_for_1000_per_s']:.0f} messages. A window "
                        "below it caps throughput (grey: window / RTT); above it only adds buffer.", 830, 15, step=21)


def _aimd_panel(c: Canvas) -> None:
    g = _g("rate_control")
    s = _g("sink_concurrency_and_batching")
    zone(c, 910, 720, 1780, 1230, "4. AIMD rate and the Vegas limit (rate_control, sink_concurrency_*)", "teal")
    tr = g["aimd_trace"]
    x0, y0, w, h = 960, 790, 520, 170
    top = 1500.0
    c.rect(x0, y0, x0 + w, y0 + h, 4, None, (203, 208, 216), 1.5)
    tmax = tr[-1]["t_s"]
    cap = [(x0 + w * p["t_s"] / tmax, y0 + h - h * p["capacity"] / top) for p in tr]
    rate = [(x0 + w * p["t_s"] / tmax, y0 + h - h * min(p["rate"], top) / top) for p in tr]
    c.line(cap, PAL["gray"][0], 3, dash=True)
    c.line(rate, PAL["teal"][0], 3)
    c.text(930, y0 - 26, "producer rate (teal) against sink capacity (grey), 0 to 30 s", 15, bold=True)
    c.text(x0 - 6, y0 - 8, "1500", 13, anchor="r", color=QUIET)
    c.text(x0 - 6, y0 + h - 10, "0", 13, anchor="r", color=QUIET)
    py = y0 + 6
    for p in g["aimd_phases"]:
        c.text(1500, py, f"{p['from_s']}-{p['to_s']} s: {p['avg_rate']:.0f}/s", 15)
        c.text(1500, py + 20, f"of {p['capacity']}, queue <= {p['max_queue']:.0f}", 14, color=QUIET)
        py += 54
    y = y0 + h + 24
    c.text(930, y, "Vegas: queue estimate = limit x (1 - min RTT / RTT)", 16, bold=True)
    y += 32
    for i, st in enumerate(s["vegas_steps"]):
        x = 930 + i * 92
        chip(c, x, y, f"{st['rtt_ms']:.0f} ms", "gray", size=14, h=26, pad=8)
        chip(c, x, y + 34, f"{st['limit_after']}", "teal", size=14, h=26, pad=8)
    c.text(930, y + 70, "RTT of each window (top) and the limit after it (bottom): grows by beta with no queue, holds "
                        "between", 14, color=QUIET)
    c.text(930, y + 90, "alpha and beta, shrinks by 1 above beta.", 14, color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1320, "Back-pressure: what happens without it, and the mechanisms that provide it",
               "Every number is read from messaging/back-pressure/tests/regression/golden/ (virtual clock or fixed "
               "steps, fixed seeds).")
    _no_bp_panel(c)
    _burst_panel(c)
    _credit_panel(c)
    _aimd_panel(c)
    legend(c, [("green", "kept"), ("red", "lost / unbounded"), ("amber", "waits at the producer"), ("purple", "credits"),
               ("teal", "rate and limit"), ("gray", "bound / capacity")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
STRAT_KIND = {"unbounded": "red", "unbounded+retries": "red", "block": "blue", "drop-newest": "amber",
              "drop-oldest": "amber", "sample": "amber", "credits": "purple", "aimd": "teal", "edge-429": "green",
              "spill": "gray"}


def _load_panel(c: Canvas) -> None:
    data = _g("load_test_simulation")
    rows = data["results"]
    zone(c, 20, 140, 1780, 640, "1. Same 3x overload burst, every strategy (load_test_simulation.json)", "blue")
    _para(c, 40, 176, "500 msg/s, 3,000 msg/s from 10 s to 15 s, sink 1,000 msg/s, 16 MiB of memory. Latency counts "
                      "the wait at the source; lost counts drops, evictions and crashes.", 1700, 16)
    for x, h in [(40, "strategy"), (470, "p99 latency"), (850, "peak memory"), (1180, "lost"), (1480, "backlog cleared")]:
        c.text(x, 222, h, 16, bold=True)
    mx_p99 = max(r["p99_ms"] for r in rows)
    mx_mem = 16.0
    mx_lost = max(r["lost"] for r in rows) or 1
    y = 254
    for r in rows:
        kind = STRAT_KIND[r["strategy"]]
        c.text(40, y + 2, r["name"], 15)
        _bar(c, 470, y, 230 * r["p99_ms"] / mx_p99, 20, kind, _ms(r["p99_ms"]), 14)
        mem = f"{r['peak_memory_mb']:.1f} MB" + (f", OOM x{r['crashes']}" if r["crashes"] else "")
        _bar(c, 850, y, 150 * r["peak_memory_mb"] / mx_mem, 20, kind, mem, 14)
        _bar(c, 1180, y, 160 * r["lost"] / mx_lost, 20, kind, f"{r['lost']:,}", 14)
        rec = "not by 90 s" if r["recovered_at_s"] < 0 else f"{r['recovered_at_s']:.1f} s"
        c.text(1480, y + 2, rec, 15, mono=True)
        y += 34


def _limit_panel(c: Canvas) -> None:
    g = _g("concurrency_simulation")
    zone(c, 20, 660, 890, 1230, "2. Writer concurrency limit (concurrency_simulation.json)", "purple")
    _para(c, 40, 696, "Block entry; the sink drops to 10 slots from 25 s to 35 s. Limit over time:", 830, 16)
    x0, y0, w, h = 90, 750, 600, 200
    c.rect(x0, y0, x0 + w, y0 + h, 4, None, (203, 208, 216), 1.5)
    top = 100.0
    tmax = 60.0
    c.rect(x0 + w * 25 / tmax, y0, x0 + w * 35 / tmax, y0 + h, 0, (254, 242, 242))
    kinds = {"static 20": "gray", "vegas": "purple", "gradient": "amber"}
    for name, kind in kinds.items():
        pts = [(x0 + w * p["t_s"] / tmax, y0 + h - h * min(p["limit"], top) / top) for p in g["timelines"][name]]
        c.line(pts, PAL[kind][0], 3)
    c.text(x0 - 8, y0 - 8, "100", 13, anchor="r", color=QUIET)
    c.text(x0 - 8, y0 + h - 10, "0", 13, anchor="r", color=QUIET)
    c.text(x0, y0 + h + 6, "0 s", 13, color=QUIET)
    c.text(x0 + w, y0 + h + 6, "60 s", 13, anchor="r", color=QUIET)
    c.text(x0 + w * 25 / tmax + 4, y0 + 6, "sink slow", 13, color=PAL["red"][0])
    ly = y0 + 10
    for name, kind in kinds.items():
        c.line([(x0 + w + 20, ly + 9), (x0 + w + 50, ly + 9)], PAL[kind][0], 4)
        c.text(x0 + w + 58, ly, name, 14)
        ly += 26
    y = y0 + h + 40
    for r in g["results"]:
        c.text(40, y + 2, r["name"], 15)
        _bar(c, 200, y, 0.3 * r["goodput_per_s"], 20, kinds.get(r["name"], "red"),
             f"{r['goodput_per_s']:.0f}/s goodput, p99 {_ms(r['p99_ms'])}", 14)
        y += 30


def _fair_panel(c: Canvas) -> None:
    rows = _g("fairness_simulation")["results"]
    zone(c, 910, 660, 1780, 940, "3. A noisy tenant (fairness_simulation.json)", "amber")
    c.text(930, 696, "Tenant a bursts to 2,600 msg/s; b, c, d send 100 each. p99 of the quiet tenants:", 15, color=QUIET)
    mx = max(r["tenants"][1]["p99_ms"] for r in rows)
    y = 730
    for r in rows:
        quiet = max(t["p99_ms"] for t in r["tenants"][1:])
        pct = min(t["delivered_pct"] for t in r["tenants"][1:])
        c.text(930, y + 2, r["name"], 14)
        kind = "red" if quiet > 5000 else "amber" if pct < 99 else "green"
        _bar(c, 1250, y, 260 * quiet / mx, 18, kind, f"{_ms(quiet)}, {pct:.0f}% kept", 13)
        y += 38


def _broker_panel(c: Canvas) -> None:
    g = _g("broker_and_partitions")
    zone(c, 910, 960, 1780, 1230, "4. Partitions (broker_and_partitions.json)", "teal")
    c.text(930, 996, "Hot partition 3 gets 1,600 msg/s, one consumer does 1,000: lag growth per second", 15, color=QUIET)
    y = 1030
    mx = max(r["hot_partition_lag_growth_per_s"] for r in g["rows"]) or 1
    for r in g["rows"]:
        name = r["name"].replace("per-partition, ", "").replace("per-partition buffers, ", "")
        c.text(930, y + 2, name, 14)
        extra = f", others {r['max_lag_other_partitions']}" if r["max_lag_other_partitions"] else ""
        _bar(c, 1390, y, 160 * r["hot_partition_lag_growth_per_s"] / mx, 18, "teal",
             f"+{r['hot_partition_lag_growth_per_s']:.0f}/s{extra}", 13)
        y += 32


def scaling() -> Canvas:
    c = Canvas(1320, "Back-pressure at scale: strategies, limits, tenants, partitions",
               "Virtual-clock simulations that drive the real queues, credits, limiters and fair queue; numbers read "
               "from messaging/back-pressure/tests/regression/golden/.")
    _load_panel(c)
    _limit_panel(c)
    _fair_panel(c)
    _broker_panel(c)
    legend(c, [("red", "unbounded / collapse"), ("blue", "block"), ("amber", "drop / noisy"), ("purple", "credits / Vegas"),
               ("teal", "AIMD / partitions"), ("green", "edge 429 / fair"), ("gray", "spill / static")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
