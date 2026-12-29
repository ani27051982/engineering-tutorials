"""Diagrams of system-design/patterns/circuit-breaker (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
patterns/circuit-breaker/tests/regression/golden/*.json, so the images show
what the lesson code produced (state-machine trace, window comparison,
fallbacks, shared versus local breakers, outlier ejection and the
virtual-clock load tests).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "patterns/circuit-breaker"

STATE_KIND = {"closed": "green", "open": "red", "half_open": "amber"}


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
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1075, "Circuit breaker: one product API instance and its dependency",
               "patterns/circuit-breaker/ (Go, standard library). Each client instance has its own breakers. "
               "The server has no load balancer.")
    red = PAL["red"][0]
    cl = box(c, 20, 185, 230, 300, "Callers", ["web, mobile,", "other services"], "gray")
    zone(c, 310, 130, 1300, 945, "Product API instance (service.go), one of N", "blue")
    hd = box(c, 335, 185, 765, 300, "HTTP handler", ["GET /price, /stock, /recommendations", "request id, one JSON log line"], "blue")
    fb = box(c, 845, 185, 1275, 300, "Fallback chain (fallback.go)", ["cache (max 5 min stale) -> degraded", "-> default -> error"],
             "purple")
    ca = box(c, 335, 370, 1275, 475, "Caller (retry.go): retry loop outside, retry budget 10% + 5/s",
             ["for each attempt: breaker.Acquire -> call with per-attempt timeout -> permit.Done(err)"], "purple")
    zone(c, 335, 550, 1275, 745, "Breaker group (group.go): one breaker per host + method + route template", "teal", size=18)
    keys = [("GET /stock/{sku}", "closed"), ("GET /recs/{user}", "half_open"), ("GET /price/{sku}", "open")]
    kb = [box(c, x0, 595, x0 + 280, 720, k, [st.replace("_", "-"), "window + thresholds"], STATE_KIND[st],
              title_size=19, line_size=17) for x0, (k, st) in zip((360, 665, 970), keys)]
    mt = box(c, 335, 820, 765, 920, "GET /metrics, GET /breakers", ["state gauges, calls, transitions,", "latency histograms"],
             "gray", title_size=19, line_size=17)
    ck = box(c, 845, 820, 1275, 920, "Clock (clock.go)", ["wall clock in production,", "manual clock in tests and the simulation"],
             "gray", title_size=19, line_size=17)
    dp = box(c, 1400, 345, 1780, 500, "Dependency (downstream.go)",
             ["one fake HTTP server, no hosts behind;", "each route: ok, slow or fail", "over loopback, tests bind port 0"], "gray",
             title_size=19, line_size=17)
    # Not part of the running service, so it is drawn apart, with dashed links.
    zone(c, 1400, 590, 1780, 945, "Example 6 only, not in the server", "teal", size=18)
    lb = box(c, 1425, 635, 1755, 750, "Load balancer (outlier.go)", ["outlier ejection:", "5 failures in a row -> out 30 s x n"],
             "teal", title_size=19, line_size=16)
    ok = box(c, 1425, 820, 1580, 920, "4 hosts", ["healthy"], "green", title_size=19, line_size=17)
    bad = box(c, 1600, 820, 1755, 920, "host-3", ["ejected"], "red", title_size=19, line_size=17)

    c.arrow([(cl.x1, cl.cy), (hd.x0, hd.cy)])
    c.text_c(270, 224, "HTTP", 18, color=QUIET)
    c.arrow([(hd.x1, hd.cy), (fb.x0, fb.cy)])
    c.arrow([(fb.cx, fb.y1), (fb.cx, ca.y0)])
    c.text(fb.cx + 12, 324, "primary call", 18, color=QUIET)
    c.arrow([(420, ca.y1), (420, 550)])
    c.text(432, 501, "Acquire, then Done(err)", 18, color=QUIET)
    c.arrow([(1200, kb[2].y0), (1200, ca.y1)], dash=True, color=red)
    c.text(1188, 501, "rejected: ErrOpen, not retried", 18, color=red, anchor="r")
    c.arrow([(ca.x1, 422), (dp.x0, 422)])
    c.text_c(1350, 400, "attempt", 18, color=QUIET)
    c.arrow([(dp.cx, dp.y1), (dp.cx, 590)], dash=True, color=PAL["teal"][0])
    c.text(dp.cx - 12, 522, "a real one:", 16, color=QUIET, anchor="r")
    c.text(dp.cx - 12, 544, "many hosts", 16, color=QUIET, anchor="r")
    c.arrow([(ok.cx, lb.y1), (ok.cx, ok.y0)])
    c.arrow([(bad.cx, lb.y1), (bad.cx, bad.y0)], dash=True, color=red)
    c.arrow([(mt.cx, 745), (mt.cx, mt.y0)], dash=True)
    c.text(mt.cx + 12, 773, "state, counts", 18, color=QUIET)
    c.arrow([(ck.cx, 745), (ck.cx, ck.y0)])
    c.text(ck.cx + 12, 773, "Now()", 18, color=QUIET)
    legend(c, [("blue", "request path"), ("purple", "fallback, retries"), ("teal", "breakers, ejection"),
               ("green", "closed, healthy"), ("amber", "half-open"), ("red", "open, ejected"),
               ("gray", "callers, dependency, clock, metrics"), ("arrow", "call"), ("dash-red", "refused, no traffic"), ("dash", "state read"),
               ("dash-teal", "not in the server: a real dependency")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _state_panel(c: Canvas) -> None:
    sm = _g("state_machine")
    zone(c, 20, 140, 890, 700, "1. States and transitions (state_machine.json)", "green")
    _para(c, 40, 176, sm["config"] + ".", 830)
    cl = box(c, 50, 250, 300, 350, "CLOSED", ["calls pass, outcomes", "fill the window"], "green", title_size=20, line_size=16)
    op = box(c, 610, 250, 860, 350, "OPEN", ["calls rejected at once", "(fail fast)"], "red", title_size=20, line_size=16)
    ho = box(c, 330, 420, 580, 520, "HALF-OPEN", ["N probes pass,", "the rest rejected"], "amber", title_size=20,
             line_size=16)
    c.arrow([(cl.x1, 280), (op.x0, 280)], "failure or slow rate >= threshold", at=(455, 262), label_size=15)
    c.arrow([(op.cx, op.y1), (op.cx, 470), (ho.x1, 470)], "open time over", at=(735, 445), label_size=15)
    c.arrow([(ho.x0, 470), (cl.cx, 470), (cl.cx, cl.y1)], "probes pass", at=(240, 445), label_size=15)
    c.arrow([(ho.cx + 60, ho.y0), (ho.cx + 60, 320), (op.x0, 320)], "bad probes >= threshold: open x2", at=(530, 380),
            label_size=15)
    y = 548
    c.text(40, y, "Trace:", 16, bold=True)
    y += 24
    for tr in sm["transitions"]:
        extra = f", open {tr['open_for_ms']} ms" if tr.get("open_for_ms") else ""
        c.text(40, y, f"t={tr['at_s']:.2f} s  {tr['from']} -> {tr['to']}  ({tr['reason']}{extra})", 15, mono=True)
        y += 21
    c.text(620, 548, f"late results ignored: {sm['counters']['late']}", 15, color=QUIET)
    c.text(620, 572, f"rejected calls: {sm['counters']['rejected']}", 15, color=QUIET)


def _window_panel(c: Canvas) -> None:
    w = _g("sliding_windows")
    low, high = w["low_traffic"], w["high_traffic"]
    zone(c, 910, 140, 1780, 700, "2. Count window versus time window (sliding_windows.json)", "blue")
    _para(c, 930, 176, "Low traffic: " + low["traffic"] + ". Failure rate each window reports:", 830)
    cols = [930, 1090, 1320, 1550]
    y = 236
    for x, h in zip(cols, ["time", "last 20 calls", "last 10 s", ""]):
        c.text(x, y, h, 16, bold=True)
    for r in low["rows"]:
        y += 30
        c.text(cols[0], y, f"t = {r['at_s']:.0f} s", 16)
        for x, calls, pct in [(cols[1], r["count_window_calls"], r["count_window_failure_pct"]),
                              (cols[2], r["time_window_calls"], r["time_window_failure_pct"])]:
            kind = "red" if pct >= 50 else "green"
            _bar(c, x, y + 2, max(3, 1.2 * pct), 18, kind, f"{pct:.0f}% of {calls}", 14)
    y += 46
    y = _para(c, 930, y, "The count window still says 59% failed 15 s after the burst; the time window forgot it "
                         "after 10 s.", 830, 16)
    y += 10
    c.text(930, y, "High traffic: " + high["traffic"], 16, bold=True)
    y += 34
    cw, tw = high["count_window_last_50_opens_after_s"], high["time_window_10s_opens_after_s"]
    _bar(c, 930, y, 3, 26, "green", f"count window (last 50 calls) opens after {cw:.3f} s", 15)
    _bar(c, 930, y + 38, 400 * tw / 5, 26, "amber", f"time window (10 s) after {tw:.1f} s", 15)


def _fallback_panel(c: Canvas) -> None:
    f = _g("fallbacks")
    zone(c, 20, 720, 890, 1230, f"3. Fallbacks and the stale read (fallbacks.json, max stale {f['max_stale_s']} s)", "amber")
    y = 776
    for x, h in [(40, "t"), (100, "request"), (330, "source"), (440, "answer")]:
        c.text(x, y, h, 16, bold=True)
    kinds = {"primary": "green", "cache": "amber", "degraded": "purple", "default": "teal", "none": "red"}
    for r in f["rows"]:
        y += 34
        c.text(40, y + 4, f"{r['at_s']:.0f}s", 15)
        c.text(100, y + 4, r["route"].replace("recommendations", "recs"), 15)
        chip(c, 330, y, r["source"], kinds[r["source"]], size=14, h=28, pad=8)
        val = r["value"].replace("error: ", "")
        if len(val) > 34:
            val = val[:32] + "..."
        if r.get("age_s"):
            val += f" (age {r['age_s']:.0f} s)"
        c.text(440, y + 4, val, 15)
    _para(c, 40, 1150, "At t=10 s the price changed to 2499 but the cache answers 1999: an eventually consistent read, "
                       "bounded to 60 s. A 404 is never replaced.", 830, 16)


def _fleet_panel(c: Canvas) -> None:
    s = _g("shared_vs_local")
    o = _g("outlier_ejection")
    zone(c, 910, 720, 1780, 1230, "4. Shared breaker, local breakers, outlier ejection", "red")
    c.text(930, 776, "One instance of 10 has a broken path (shared_vs_local.json)", 16, bold=True)
    rows = [("local breakers", s["one_bad_path"]["local_breakers"]),
            ("shared, 50%", s["one_bad_path"]["shared_breaker"]),
            ("shared, 10%", s["one_bad_path"]["shared_breaker_threshold_10"])]
    y = 814
    for name, r in rows:
        c.text(930, y + 4, name, 15)
        _bar(c, 1080, y, 0.8 * r["failed"] + 3, 24, "red", f"{r['failed']} failed", 14)
        _bar(c, 1300, y, 0.25 * r["rejected_but_path_was_healthy"] + 3, 24, "amber",
             f"{r['rejected_but_path_was_healthy']} healthy calls rejected", 14)
        y += 36
    d = s["dependency_down"]
    y = _para(c, 930, y + 4, f"Whole dependency down: local breakers let {d['local_breakers']['failed']} calls fail "
                             f"(20 per instance), a shared one {d['shared_breaker']['failed']}. Sharing helps only "
                             "here, and adds a store to every call.", 830, 15, step=21)
    y += 14
    c.text(930, y, "5 hosts, host-3 fails every request (outlier_ejection.json)", 16, bold=True)
    y += 34
    for name, r in [("client breaker 50%", o["client_breaker_threshold_50"]),
                    ("client breaker 20%", o["client_breaker_threshold_20"]),
                    ("LB outlier ejection", o["load_balancer_outlier_ejection"])]:
        c.text(930, y + 4, name, 15)
        _bar(c, 1110, y, 0.5 * r["failed"] + 3, 24, "red", f"{r['failed']} failed", 14)
        _bar(c, 1330, y, 0.25 * r["rejected_but_path_was_healthy"] + 3, 24, "amber",
             f"{r['rejected_but_path_was_healthy']} healthy rejected", 14)
        y += 36


def algorithms() -> Canvas:
    c = Canvas(1320, "Circuit breaker: states, windows, fallbacks, where the breaker lives",
               "Every number is read from patterns/circuit-breaker/tests/regression/golden/ (manual clock, scripted "
               "calls, no randomness).")
    _state_panel(c)
    _window_panel(c)
    _fallback_panel(c)
    _fleet_panel(c)
    legend(c, [("green", "closed / primary"), ("red", "open / failed"), ("amber", "half-open / cache / rejected healthy"),
               ("purple", "degraded"), ("teal", "default"), ("arrow", "transition")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
KIND = {"off": "gray", "count": "blue", "time": "teal"}


def _load_panel(c: Canvas) -> None:
    data = _g("load_test_simulation")
    rows = data["results"]
    zone(c, 20, 140, 1780, 640, "1. The outage, 1 / 10 / 100 client instances (load_test_simulation.json)", "blue")
    _para(c, 40, 176, "1,000 req/s for 60 s. Dependency: healthy, then slow for 10 s (every call times out at 1 s), "
                      "failing for 10 s, browning out for 10 s (capacity 400/s), healthy again. Each instance has its "
                      "own breaker. Bars: averages over the 30 s outage.", 1700)
    heads = [(40, "configuration"), (330, "load on the dependency (calls/s)"), (860, "calls waiting (in-flight)"),
             (1300, "success, open at, recover, p95")]
    for x, h in heads:
        c.text(x, 236, h, 16, bold=True)
    max_dep = max(r["dependency_calls_per_s_during_outage"] for r in rows)
    max_inf = max(r["avg_inflight_calls_during_outage"] for r in rows)
    y = 268
    for r in rows:
        kind = KIND[r["breaker"]]
        c.text(40, y + 2, r["name"], 15)
        _bar(c, 330, y, 400 * r["dependency_calls_per_s_during_outage"] / max_dep, 22, kind,
             f"{r['dependency_calls_per_s_during_outage']:.0f}", 14)
        _bar(c, 860, y, 330 * r["avg_inflight_calls_during_outage"] / max_inf, 22, kind,
             f"{r['avg_inflight_calls_during_outage']:.0f}", 14)
        opened = "-" if r["first_open_after_outage_s"] < 0 else f"{r['first_open_after_outage_s']:.2f} s"
        c.text(1300, y + 2, f"{r['success_pct']:.1f}%   {opened}   {r['time_to_recover_s']:.1f} s   "
                            f"{r['p95_ms']:.0f} ms", 15, mono=True)
        y += 38
    off = [r for r in rows if r["breaker"] == "off"][0]
    on = [r for r in rows if r["breaker"] != "off"]
    dep = [off["dependency_calls_per_s_during_outage"] / r["dependency_calls_per_s_during_outage"] for r in on]
    inf = [off["avg_inflight_calls_during_outage"] / r["avg_inflight_calls_during_outage"] for r in on]
    _para(c, 40, 612 - 4, f"A breaker cuts the load on the dependency by {min(dep):.1f}x to {max(dep):.0f}x and the calls "
                          f"waiting by {min(inf):.1f}x to {max(inf):.0f}x. More instances: each breaker sees less traffic, "
                          "so it opens later and the fleet probes more.", 1700, 15)


def _retry_panel(c: Canvas) -> None:
    rows = _g("retry_simulation")["results"]
    zone(c, 20, 660, 890, 1230, "2. Retries and the breaker (retry_simulation.json)", "purple")
    _para(c, 40, 696, "10 instances, same outage. Bars: calls/s the dependency receives during the outage.", 830, 16)
    mx = max(r["dependency_calls_per_s_during_outage"] for r in rows)
    kinds = ["blue", "blue", "green", "red", "amber"]
    y = 750
    for r, kind in zip(rows, kinds):
        c.text(40, y, r["name"], 16, bold=True)
        _bar(c, 40, y + 26, 520 * r["dependency_calls_per_s_during_outage"] / mx, 26, kind,
             f"{r['dependency_calls_per_s_during_outage']:.0f}/s, {r['attempts_per_request']:.2f} tries/req, "
             f"p99 {r['p99_ms']:.0f} ms", 14)
        y += 80
    inside, around = rows[1], rows[4]
    later = around["first_open_after_outage_s"] - inside["first_open_after_outage_s"]
    times = around["dependency_calls_per_s_during_outage"] / inside["dependency_calls_per_s_during_outage"]
    _para(c, 40, 1160, f"Breaker inside the retry loop: retries add little. Breaker around it: it opens {later:.1f} s "
                       f"later and the dependency gets {times:.1f}x the load.", 830, 15, step=21)


def _open_panel(c: Canvas) -> None:
    rows = _g("open_duration_simulation")["results"]
    zone(c, 910, 660, 1780, 1230, "3. Open duration: load versus recovery (open_duration_simulation.json)", "teal")
    _para(c, 930, 696, "10 instances, 90 s outage, mean of 8 seeds. Exponential open durations send fewer probes to a "
                       "dependency that is still down, and recover later once it is back.", 830, 16)
    mx_dep = max(r["dependency_calls_per_s_during_outage"] for r in rows)
    mx_rec = max(r["time_to_recover_s"] for r in rows)
    c.text(930, 780, "probe load during the outage", 16, bold=True)
    c.text(1360, 780, "time to recover after it ends", 16, bold=True)
    y = 820
    for r in rows:
        c.text(930, y, r["name"], 16)
        _bar(c, 930, y + 26, 300 * r["dependency_calls_per_s_during_outage"] / mx_dep, 26, "teal",
             f"{r['dependency_calls_per_s_during_outage']:.0f} calls/s", 14)
        _bar(c, 1360, y + 26, 260 * r["time_to_recover_s"] / mx_rec, 26, "amber", f"{r['time_to_recover_s']:.1f} s", 14)
        y += 90
    _para(c, 930, 1110, "Pick the cap from how long you can afford to wait after recovery: the expected extra wait is "
                        "about half the open duration in force when the dependency comes back.", 830, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1320, "Circuit breakers at scale: the outage, retries, open durations",
               "Virtual-clock simulations that drive the real Breaker and RetryBudget; numbers read from "
               "patterns/circuit-breaker/tests/regression/golden/.")
    _load_panel(c)
    _retry_panel(c)
    _open_panel(c)
    legend(c, [("gray", "no breaker"), ("blue", "count window"), ("teal", "time window / probes"),
               ("green", "retry budget"), ("red", "retry storm"), ("amber", "wrong order / recovery")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
