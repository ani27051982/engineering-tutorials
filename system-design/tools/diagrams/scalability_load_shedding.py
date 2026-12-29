"""Diagrams of system-design/scalability/load-shedding (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
scalability/load-shedding/tests/regression/golden/*.json, so the images show
what the lesson code produced (the collapse timeline, the admission trace,
the client throttle, the checkout bug and fix, the strategy table, the
autoscaling timeline, the load-balancer runs and the per-shard run).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "scalability/load-shedding"

DECISION_KIND = {"admitted": "green", "queued": "blue", "rejected": "red", "released": "teal"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _vbar(c: Canvas, x, base, w, h, kind):
    stroke, fill = PAL[kind]
    if h < 1:
        c.line([(x, base), (x + w, base)], stroke, 2)
        return
    c.rect(x, base - h, x + w, base, 2, fill, stroke, 1.5)


def _axis(c: Canvas, x0, x1, base, top, vmax, ticks, unit=""):
    c.line([(x0, base), (x1, base)], QUIET, 1.5)
    for v in ticks:
        y = base - (base - top) * v / vmax
        c.line([(x0, y), (x1, y)], (226, 232, 240), 1)
        c.text(x0 - 8, y - line_height(13) / 2, f"{v:,}{unit}", 13, color=QUIET, anchor="r")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    red, green = PAL["red"][0], PAL["green"][0]
    c = Canvas(1310, "Load shedding: one API node and the fleet around it",
               "scalability/load-shedding/ (Go, standard library). Refuse early and cheaply, keep the important "
               "work, never shed after a side effect.")
    zone(c, 20, 140, 310, 880, "Clients", "gray")
    cl = box(c, 40, 185, 290, 690, "Callers", ["timeout sent as", "X-Deadline-Ms", "", "retry budget 10%", "",
                                               "adaptive throttle", "K = 2 per class", "",
                                               "Idempotency-Key", "on checkout"], "gray", line_size=17)
    _para(c, 40, 716, "A shed request costs the caller one fast 503. Retrying it right away adds load, so retries "
                      "are capped and demoted.", 250, 17, step=26)
    lb = box(c, 390, 185, 600, 620, "Load balancer", ["probes GET /ready", "", "a 503 is not fast:", "treat it as slow", "",
                                                      "3 good probes", "before traffic", "comes back", "",
                                                      "a cap on how many", "nodes it may skip"],
             "purple", line_size=17)
    orc = box(c, 390, 1015, 600, 1105, "Orchestrator", ["restarts a dead node"], "purple", title_size=20, line_size=17)
    au = box(c, 20, 1050, 310, 1190, "Autoscaler", ["util > 85% for 5 s:", "a new node is ready", "about 30 s later"],
             "purple", line_size=17)

    zone(c, 690, 140, 1780, 1010, "API node (service.go), one of N", "blue")
    hd = box(c, 750, 185, 1010, 305, "HTTP handler", ["route gives class, cost", "tenant, deadline, id"], "blue",
             line_size=17)
    st = box(c, 1470, 185, 1755, 385, "Checkout store", ["store.go", "reserve, then create order;", "admission is the last",
                                                         "shed point before it"], "amber", line_size=17)
    lm = box(c, 1090, 250, 1390, 350, "Shards (limiter.go)", ["one limiter, or one per shard:", "a hot shard sheds alone"], "teal",
             title_size=20, line_size=17)
    ad = box(c, 1090, 415, 1390, 535, "Admission (core.go)", ["deadline fits? tenant share?", "cost? class budget?"],
             "blue", title_size=20, line_size=17)
    rj = box(c, 750, 415, 1010, 535, "Shed: fast 503", ["Retry-After: 1", "X-Shed-Reason"], "red", line_size=17)
    zone(c, 750, 620, 1290, 810, "Queue per class: CoDel + adaptive LIFO", "teal", size=18)
    x = 768
    for name in ("critical", "normal", "background", "retry"):
        x = chip(c, x, 658, name, "teal", size=17, h=34).x1 + 14
    _para(c, 768, 706, "Max wait 500 ms, 50 ms once the queue has stood for 500 ms. While it stands, serve the newest "
                       "first. A full queue evicts its newest lowest-class request.", 512, 17, step=24)
    wk = box(c, 1370, 620, 1755, 810, "Workers", ["the concurrency limit (8 by default)", "",
                                                  "-per-shard: workers and queue", "are split over the shards"], "blue", line_size=17)
    rd = box(c, 750, 880, 1040, 990, "GET /ready", ["503 when 5% shed", "over the last 2 s"], "green", line_size=17)
    hl = box(c, 1095, 880, 1390, 990, "GET /health", ["liveness: 200", "even while shedding"], "green", line_size=17)
    mt = box(c, 1445, 880, 1755, 990, "GET /metrics", ["shed by class and reason,", "queue, inflight, p99"], "green",
             line_size=17)

    c.arrow([(cl.x1, 245), (lb.x0, 245)])
    c.arrow([(lb.x1, 245), (hd.x0, 245)])
    c.arrow([(hd.x1, 215), (st.x0, 215)])
    c.text_c(1240, 196, "a known Idempotency-Key: replay, no worker", 17, color=QUIET)
    c.arrow([(hd.x1, 285), (lm.x0, 285)])
    c.arrow([(lm.cx, lm.y1), (lm.cx, ad.y0)])
    c.text(lm.cx + 12, 372, "acquire", 17, color=QUIET)
    c.arrow([(ad.x0, 475), (rj.x1, 475)], color=red)
    c.text_c(1050, 456, "refuse", 17, color=red)
    c.arrow([(1180, ad.y1), (1180, 620)])
    c.text(1192, 570, "queued", 17, color=QUIET)
    c.arrow([(1380, ad.y1), (1380, wk.y0)])
    c.text(1392, 570, "a worker is free", 17, color=QUIET)
    c.arrow([(1290, 715), (wk.x0, 715)])
    c.text_c(1330, 696, "next", 17, color=QUIET)
    c.arrow([(880, 620), (880, rj.y1)], color=red)
    c.text(892, 570, "waited too long, evicted", 17, color=red)
    c.arrow([(1610, wk.y0), (1610, st.y1)])
    c.text(1622, 492, "a checkout", 17, color=QUIET)

    # signals of the node and what the fleet does with them
    c.arrow([(rj.x0, 475), (720, 475), (720, 905), (rd.x0, 905)], color=green, dash=True)
    c.text(732, 838, "shed ratio", 17, color=green)
    c.arrow([(1610, wk.y1), (1610, mt.y0)], color=green, dash=True)
    c.text(1622, 838, "counts", 17, color=green)
    c.arrow([(495, lb.y1), (495, 955), (rd.x0, 955)], dash=True)
    c.text(507, 924, "every second", 17, color=QUIET)
    c.arrow([(orc.x1, 1060), (1242, 1060), (1242, hl.y1)], dash=True)
    c.text_c(900, 1041, "liveness probe", 17, color=QUIET)
    c.arrow([(570, orc.y0), (570, 985), (690, 985)], color=PAL["purple"][0])
    c.arrow([(1600, mt.y1), (1600, 1150), (au.x1, 1150)], dash=True)
    c.text_c(900, 1131, "utilisation", 17, color=QUIET)
    c.arrow([(au.x1, 1080), (350, 1080), (350, 400), (lb.x0, 400)], color=PAL["purple"][0])
    c.text(338, 980, "adds a node", 17, color=PAL["purple"][0], anchor="r")
    legend(c, [("gray", "client"), ("blue", "request path"), ("red", "shed (no work done)"), ("teal", "limiter, queue"),
               ("amber", "side effects"), ("green", "health, metrics"), ("purple", "fleet control"), ("arrow", "request"),
               ("arrow-red", "shed"), ("dash", "probe, scrape"), ("dash-green", "recorded in the node"),
               ("arrow-purple", "changes the fleet")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _collapse_panel(c: Canvas) -> None:
    d = _g("congestive_collapse")
    s = d["summary"]
    zone(c, 20, 140, 890, 700, "1. Congestive collapse at 2x (congestive_collapse.json)", "red")
    _para(c, 40, 176, d["workload"] + ". Bars: requests per second that succeeded in time (goodput).", 830)
    x0, x1, base, top = 110, 870, 560, 260
    _axis(c, x0, x1, base, top, 2000, [0, 500, 1000, 1500, 2000])
    rows = list(zip(d["no_shedding"], d["priority"]))[:20]
    step = (x1 - x0) / len(rows)
    for i, (a, b) in enumerate(rows):
        x = x0 + i * step + 3
        _vbar(c, x, base, step / 2 - 3, (base - top) * a["goodput_rps"] / 2000, "red")
        _vbar(c, x + step / 2 - 2, base, step / 2 - 3, (base - top) * b["goodput_rps"] / 2000, "green")
        if i % 5 == 0:
            c.text(x, base + 6, f"{a['t']} s", 13, color=QUIET)
    c.line([(x0 + 5 * step, top - 10), (x0 + 5 * step, base)], PAL["amber"][0], 2, dash=True)
    c.text(x0 + 5 * step + 8, top - 18, "2x load from 5 s", 14, color=PAL["amber"][0])
    peak = max(r["queued"] for r in d["no_shedding"])
    _para(c, 40, 600, f"No shedding (red): the queue grows to {peak:,} requests, every one waits longer than the "
                      f"1 s client timeout, and retries triple the attempts. Goodput {s['no_shedding_goodput_rps']:.0f} "
                      f"req/s, {s['no_shedding_wasted_work_pct']:.0f}% of the work wasted. Priority shedding (green): "
                      f"{s['priority_goodput_rps']:.0f} req/s, {s['priority_wasted_work_pct']:.0f}% wasted.", 830, 15,
          step=21)


def _admission_panel(c: Canvas) -> None:
    d = _g("admission_decisions")
    zone(c, 910, 140, 1780, 700, "2. Admission decisions, step by step (admission_decisions.json)", "blue")
    _para(c, 930, 176, d["priority_config"] + ".", 830, 15, step=21)
    y = 248
    for x, h in [(930, "ms"), (985, "event"), (1405, "decision"), (1530, "why / effect")]:
        c.text(x, y, h, 15, bold=True)
    for st in d["priority_steps"]:
        y += 36
        c.text(930, y + 4, f"{st['at_ms']:g}", 14, mono=True)
        c.text(985, y + 4, st["action"].replace("arrive ", "").replace(", deadline 30 ms", ", due at 30 ms"), 14)
        chip(c, 1405, y, st["decision"], DECISION_KIND[st["decision"]], size=13, h=26, pad=8)
        note = st.get("reason", "")
        if st.get("dropped"):
            names = [x.split(" ")[0] for x in st["dropped"]]
            why = st["dropped"][0].split("(")[1].rstrip(")")
            note = f"{', '.join(names)} {why}"
        elif st.get("started"):
            note = "started " + st["started"]
        if note:
            c.text(1530, y + 4, note, 13, color=QUIET)


def _throttle_panel(c: Canvas) -> None:
    d = _g("client_throttling")
    zone(c, 20, 720, 890, 1250, "3. Client-side adaptive throttle (client_throttling.json)", "amber")
    _para(c, 40, 756, d["throttle"] + ". The backend accepts only 20/s from 5 s to 20 s.", 830, 15, step=21)
    x0, x1, base, top = 90, 870, 1080, 830
    _axis(c, x0, x1, base, top, 100, [0, 50, 100])
    secs = d["seconds"]
    step = (x1 - x0) / len(secs)
    for i, s in enumerate(secs):
        x = x0 + i * step + 2
        w = step - 4
        sent = (base - top) * s["sent"] / 100
        _vbar(c, x, base, w, sent, "blue")
        _vbar(c, x, base, w, (base - top) * s["accepted"] / 100, "green")
        _vbar(c, x, base - sent, w, (base - top) * s["rejected_locally"] / 100, "amber")
        if i % 5 == 0:
            c.text(x, base + 6, f"{s['t']} s", 13, color=QUIET)
    rows = {r["demand_over_capacity"]: r for r in d["steady_state"]}
    b = d["retry_budget"]
    _para(c, 40, 1116, "Green: accepted. Blue: sent and refused by the backend. Amber: refused by the client itself. "
                       f"In steady state the client sends at most 2x what is accepted: at 10x demand it drops "
                       f"{rows[10]['reject_probability_pct']:.0f}% locally. Retry budget: {b['retries_wanted']} retries "
                       f"wanted after {b['first_attempts']} failures, {b['retries_granted']} granted.", 830, 15, step=21)


def _side_effect_panel(c: Canvas) -> None:
    d = _g("shed_before_side_effects")
    zone(c, 910, 720, 1780, 1250, "4. Shed only before side effects (shed_before_side_effects.json)", "purple")
    _para(c, 930, 756, d["setup"] + ".", 830, 15, step=21)
    for i, (key, title, kind) in enumerate([("bug", "Bug: a second shed point after reserve", "red"),
                                            ("fixed", "Fix: admission is the only shed point", "green")]):
        r = d[key]
        x = 930 + i * 430
        c.text(x, 850, title, 16, bold=True, color=PAL[kind][0])
        y = 884
        for st in r["steps"]:
            label = "1st" if st["request"].startswith("first") else "retry"
            status = f"{st['status']}" + (" replay" if st.get("replayed") else "")
            chip(c, x, y, f"{label}: {status}", "red" if st["status"] != 200 else "green", size=14, h=28, pad=8)
            c.text(x + 160, y + 5, f"reserved {st['reserved_units_after']}, ordered {st['ordered_units_after']}", 14)
            y += 40
        y += 8
        _bar(c, x, y, 60 * r["reserved_units"], 24, "amber", f"reserved {r['reserved_units']}")
        _bar(c, x, y + 32, 60 * r["ordered_units"], 24, "green", f"ordered {r['ordered_units']}")
        c.text(x, y + 72, f"leaked units: {r['leaked_units']}, partial writes: {r['partial_writes']:g}", 15,
               color=PAL[kind][0], bold=True)
    _para(c, 930, 1140, "Admission compares the whole checkout cost with the deadline. After the first write the work "
                        "runs to the end on a context the client cannot cancel, and the retry gets the same order back.",
          830, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1340, "Load shedding: collapse, admission, client throttling, side effects",
               "Every number is read from scalability/load-shedding/tests/regression/golden/ (virtual clock, fixed "
               "seeds).")
    _collapse_panel(c)
    _admission_panel(c)
    _throttle_panel(c)
    _side_effect_panel(c)
    legend(c, [("green", "served / admitted"), ("red", "no shedding / rejected"), ("blue", "queued / sent"),
               ("amber", "refused by the client / reserved"), ("teal", "released")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
STRAT_KIND = ["red", "blue", "blue", "teal", "green", "green", "purple", "purple"]


def _strategy_panel(c: Canvas) -> None:
    d = _g("load_test_simulation")
    rows = d["results"]
    zone(c, 20, 140, 1780, 760, "1. Every strategy at 1.5x, 2x and 5x of capacity (load_test_simulation.json)", "blue")
    _para(c, 40, 176, "One node, 1,000 req/s of capacity, 4 tenants, clients retry twice after a 1 s timeout unless "
                      "noted. Bars: goodput at 1.5x, 2x and 5x (top to bottom). Then, at 2x: checkout success, p99 of "
                      "the successful requests, attempts per second the server received.", 1720, 15, step=21)
    by = {}
    for r in rows:
        load, name = r["name"].split(" ", 1)
        by.setdefault(name, {})[load] = r
    names = list(by)
    for x, h in [(40, "strategy"), (500, "goodput (req/s)"), (1150, "checkout ok"), (1320, "p99"),
                 (1450, "attempts/s at 2x")]:
        c.text(x, 246, h, 15, bold=True)
    y = 280
    for name, kind in zip(names, STRAT_KIND):
        r2 = by[name]["2x"]
        c.text(40, y + 14, name.replace("(unbounded FIFO)", "(FIFO)"), 15)
        for j, load in enumerate(["1.5x", "2x", "5x"]):
            g = by[name][load]["goodput_rps"]
            _bar(c, 500, y + j * 17, 0.42 * g, 13, kind, f"{g:.0f}" if j == 1 else None, 12)
        crit = r2["critical_success_pct"]
        c.text(1150, y + 14, f"{crit:.0f}%", 15, mono=True, color=PAL["green" if crit >= 99 else "red"][0])
        c.text(1320, y + 14, "-" if r2["goodput_rps"] == 0 else f"{r2['p99_ms']:.0f} ms", 15, mono=True)
        _bar(c, 1450, y + 14, 0.045 * r2["attempt_rps"], 18, kind, f"{r2['attempt_rps']:.0f}", 13)
        y += 58


def _autoscale_panel(c: Canvas) -> None:
    d = _g("autoscaling_simulation")
    none, prio = d["results"]
    zone(c, 20, 780, 890, 1320, "2. Shedding buys time for the autoscaler (autoscaling_simulation.json)", "green")
    _para(c, 40, 816, d["workload"] + ". Goodput per second.", 830, 15, step=21)
    x0, x1, base, top = 100, 870, 1150, 910
    vmax = 3000
    _axis(c, x0, x1, base, top, vmax, [0, 1000, 2000, 3000])
    tl_n, tl_p = none["timeline"][:120], prio["timeline"][:120]
    step = (x1 - x0) / len(tl_n)
    pts_n = [(x0 + i * step, base - (base - top) * s["goodput_rps"] / vmax) for i, s in enumerate(tl_n)]
    pts_p = [(x0 + i * step, base - (base - top) * s["goodput_rps"] / vmax) for i, s in enumerate(tl_p)]
    c.line(pts_n, PAL["red"][0], 2.5)
    c.line(pts_p, PAL["green"][0], 2.5)
    for t in [0, 30, 60, 90]:
        c.text(x0 + t * step, base + 6, f"{t} s", 13, color=QUIET, anchor="m" if t else "l")
    for t in prio["scale_out_ready_at_s"]:
        x = x0 + t * step
        c.line([(x, top + 30), (x, base)], PAL["purple"][0], 2, dash=True)
        c.text(x + 6, top + 26, f"node {t:g} s", 13, color=PAL["purple"][0])
    _para(c, 40, 1190, f"Without shedding (red) each node collapses about 2 s after it joins, because retries triple the "
                       f"attempts: goodput over 10 to 120 s is {none['goodput_rps']:.0f} req/s even with 3 nodes. "
                       f"With priority shedding (green) "
                       f"checkout stays at {prio['critical_success_pct']:.0f}% and goodput follows the new nodes "
                       f"({prio['goodput_rps']:.0f} req/s on average).", 830, 15, step=21)


def _fleet_panel(c: Canvas) -> None:
    d = _g("health_vs_readiness")
    zone(c, 910, 780, 1780, 1060, "3. Load balancer and health (health_vs_readiness.json)", "purple")
    c.text(930, 816, "3 nodes (C has half the workers), 2,000 req/s. Bars: success; text: share sent to C.", 15,
           color=QUIET)
    y = 850
    for r in d["results"]:
        name = r["name"].replace("(503 looks fast)", "").replace(" = overload (bug)", " = overload").strip()
        c.text(930, y + 2, name, 14)
        kind = "green" if r["success_pct"] >= 95 else "red"
        extra = f", {r['restarts']} restarts" if r.get("restarts") else ""
        _bar(c, 1290, y, 2.6 * r["success_pct"], 20, kind,
             f"{r['success_pct']:.0f}%, C {r['node_attempt_pct']['C']:.0f}%{extra}", 13)
        y += 38


def _shard_panel(c: Canvas) -> None:
    d = _g("partition_simulation")
    zone(c, 910, 1080, 1780, 1320, "4. One hot shard (partition_simulation.json)", "teal")
    c.text(930, 1116, "Half of 1,200 req/s for shard 0. Bars: success per shard.", 15, color=QUIET)
    y = 1150
    for r in d["results"]:
        c.text(930, y, r["name"], 14, bold=True)
        x = 930
        for s in r["shards"]:
            kind = "green" if s["success_pct"] >= 99 else ("amber" if s["shard"] == 0 else "red")
            c.text(x, y + 26, f"s{s['shard']}", 13, color=QUIET)
            _bar(c, x + 26, y + 26, 1.2 * s["success_pct"], 18, kind)
            c.text(x + 26 + 1.2 * s["success_pct"] + 6, y + 26, f"{s['success_pct']:.0f}%", 13, color=QUIET)
            x += 205
        y += 70


def scaling() -> Canvas:
    c = Canvas(1410, "Load shedding at scale: strategies, autoscaling, balancers, hot shards",
               "Discrete-event simulations that drive the real admission code on a virtual clock; numbers read from "
               "scalability/load-shedding/tests/regression/golden/.")
    _strategy_panel(c)
    _autoscale_panel(c)
    _fleet_panel(c)
    _shard_panel(c)
    legend(c, [("red", "no shedding / harmed"), ("blue", "limit or deadline"), ("teal", "CoDel + LIFO"),
               ("green", "priority / served"), ("purple", "with client limits / fleet"), ("amber", "hot shard")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
