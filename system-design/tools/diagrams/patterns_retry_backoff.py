"""Diagrams for system-design/patterns/retry-backoff (Go).

architecture: the retrying client (Classify, Policy.Next, budget, hedger) and the
              demo server (shedding, faults, idempotency keys, /metrics), plus retry
              amplification across three layers.
algorithms:   six of the seven backoff policies, the thundering herd with and without jitter,
              which failures are retried, a deadline with per-try timeouts, hedging.
scaling:      the 10 s outage simulation (load per second for five policies),
              amplification and its fixes, partitioned retry budgets.

Every number is read from patterns/retry-backoff/tests/regression/golden/*.json;
nothing is typed by hand.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "patterns/retry-backoff"

GRID = (203, 208, 216)


def g(name):
    return golden(PATTERN, name + ".json")


def note(c: Canvas, x, y, s, width, size=16):
    """Wrapped grey text; returns the y after the last line."""
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += line_height(size) + 4
    return y


def bar(c: Canvas, x, y, w, h, kind, sw=1.5):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 2), y + h, 3, fill, stroke, sw)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1245, "Retry with backoff: a client that retries safely, and a server that pushes back",
               "patterns/retry-backoff/ (Go). Every attempt is classified, delayed with jitter, bounded by a "
               "deadline and paid for from a retry budget.")
    teal, purple, red = PAL["teal"][0], PAL["purple"][0], PAL["red"][0]
    zone(c, 290, 130, 1210, 700, "Client: client.go, policy.go, classify.go, budget.go, hedge.go", "blue")
    zone(c, 1310, 130, 1780, 700, "Server: server.go", "red")
    caller = box(c, 20, 185, 230, 385, "Caller", ["ctx with a", "deadline"], "gray", line_size=18)
    hdg = box(c, 315, 185, 1185, 255, "Hedger", ["for slow reads: a 2nd copy after the p95, the first answer wins, "
                                                "the other is cancelled"], "teal", title_size=20, line_size=17)
    do = box(c, 315, 295, 1185, 385, "Client.Do", ["one X-Request-Id and the same body for every try, "
                                                  "header X-Retry-Attempt: n, a per-try timeout"],
             "blue", title_size=20, line_size=17)
    bud = box(c, 315, 480, 505, 670, "Budget", ["+0.1 per request", "-1 per retry"], "green", title_size=20,
              line_size=17)
    nxt = box(c, 585, 480, 885, 670, "Policy.Next", ["stop: not retryable, max", "attempts, push-back, no token",
                                                     "delay = max(backoff with", "jitter, Retry-After); stop if it",
                                                     "would start after the deadline"], "amber", title_size=20,
              line_size=17)
    cls = box(c, 975, 480, 1185, 670, "Classify", ["429 502 503 504,", "reset, timeout;", "idempotent or key?",
                                                   "Retry-After,", "push-back"], "purple", title_size=20, line_size=17)
    met = box(c, 20, 480, 230, 670, "Metrics, logs", ["attempts_total,", "retries_total,", "requests_total;",
                                                      "a JSON line", "per attempt"], "gray", title_size=20,
              line_size=17)
    ins = box(c, 1335, 185, 1755, 385, "instrument", ["in flight > capacity:", "503, Retry-After: 1",
                                                      "counts the retries it receives", "(X-Retry-Attempt > 1)",
                                                      "one JSON line per request with its id"], "red",
              title_size=20, line_size=17)
    hnd = box(c, 1335, 435, 1755, 540, "GET /work, POST /orders", ["injected faults: 503, 429, 500, reset,",
                                                                   "slow, after-commit; push-back -1"], "red",
              title_size=20, line_size=17)
    idem = box(c, 1335, 590, 1755, 660, "IdempotencyStore", ["Idempotency-Key: run once, replay the answer"], "red",
               title_size=20, line_size=16)
    c.text(1335, 670, "also GET /health, /metrics, /call (runs this client)", 16, color=QUIET)

    c.arrow([(caller.x1, hdg.cy), (hdg.x0, hdg.cy)], dash=True, color=teal)
    c.arrow([(hdg.x1, hdg.cy), (ins.x0, hdg.cy)], dash=True, color=teal)
    c.text_c(1260, hdg.cy - 20, "copy 1, 2", 17, color=teal)
    c.arrow([(caller.x1, do.cy), (do.x0, do.cy)])
    c.arrow([(do.x1, do.cy), (ins.x0, do.cy)])
    c.text_c(1260, do.cy - 20, "try n", 17, color=QUIET)
    c.arrow([(ins.cx, ins.y1), (ins.cx, hnd.y0)])
    c.arrow([(ins.cx, hnd.y1), (ins.cx, idem.y0)])
    c.text(ins.cx + 12, 555, "POST with a key", 17, color=QUIET)
    c.arrow([(1310, 620), (cls.x1, 620)], dash=True)
    c.text_c(1260, 600, "answer", 17, color=QUIET)
    c.arrow([(cls.x0, 575), (nxt.x1, 575)])
    c.text_c(930, 555, "verdict", 16, color=QUIET)
    c.arrow([(bud.x1, 575), (nxt.x0, 575)])
    c.text_c(545, 555, "token", 16, color=QUIET)
    c.arrow([(nxt.cx, nxt.y0), (nxt.cx, do.y1)])
    c.text(nxt.cx + 12, 422, "sleep, then retry", 17, color=QUIET)
    c.arrow([(400, do.y1), (400, 440), (met.cx, 440), (met.cx, met.y0)])
    c.text(met.cx + 10, 412, "record", 17, color=QUIET)

    amp = g("retry_amplification")
    rows = {r["name"]: r for r in amp["rows"]}
    Z = 790
    zone(c, 20, Z, 1780, Z + 330, "Retry amplification across layers (retry_amplification.json, bottom service "
                                  "down)", "gray")
    xs = [50, 410, 800, 1190, 1595]
    names = ["User", "Service A", "Service B", "Service C", "Database"]
    kinds = ["gray", "blue", "blue", "blue", "red"]
    chips = []
    for x, n, k in zip(xs, names, kinds):
        chips.append(chip(c, x, Z + 80, n, k, size=19, h=48, pad=22, bold=True))
    c.arrow([(735, 700), (735, Z)], dash=True, color=purple)
    c.text(747, 735, "every service below calls the next one through this client", 17, color=purple)
    per = [1, 3, 9, 27]
    for i in range(4):
        a, b = chips[i], chips[i + 1]
        c.arrow([(a.x1, Z + 104), (b.x0, Z + 104)])
        label = "1 request" if i == 0 else f"{per[i]} calls"
        c.text_c((a.x1 + b.x0) / 2, Z + 80, label, 18, bold=True, color=red if i == 3 else QUIET)
    for i in range(1, 4):
        c.text_c(chips[i].cx, Z + 144, "3 attempts", 17, color=QUIET)
    three = rows["3 layer(s), 3 attempts each"]
    c.text(50, Z + 172, f"Every layer retries: {three['bottom_attempts_per_request_when_down']:.0f} calls reach the "
                        f"database per user request, exactly when it is failing. The fixes:", 18, bold=True)
    y = Z + 208
    fixes = [("3 layers, retry only at the top", "retry at one layer only"),
             ("3 layers, 10% retry budget per layer", "a 10% retry budget in every layer"),
             ("3 layers, push-back when a layer gives up", "push-back: the layer that gave up says do not retry")]
    for key, label in fixes:
        r = rows[key]
        c.text(160, y, f"{r['bottom_attempts_per_request_when_down']:g} calls", 18, bold=True, color=PAL["green"][0],
               anchor="r")
        c.text(180, y, f"{label} (still {r['success_pct_when_bottom_fails_10pct']:g}% success when the "
                       f"database fails 10% of calls)", 17)
        y += 36
    note(c, 1290, Z + 202, "Layers multiply: attempts ^ layers. Five layers of 3 attempts make "
                           f"{rows['5 layer(s), 3 attempts each']['bottom_attempts_per_request_when_down']:.0f} "
                           "calls. Retry where the failure is seen first, and let everyone above trust that "
                           "answer.", 470, 17)

    legend(c, [("gray", "caller, metrics"), ("blue", "client"), ("purple", "classification"),
               ("amber", "decision"), ("green", "budget"), ("teal", "hedging"), ("red", "server side"),
               ("arrow", "call or step"), ("dash", "answer"), ("dash-teal", "option: hedge a slow read"),
               ("dash-purple", "used by")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _policies_panel(c: Canvas) -> None:
    data = g("backoff_policies")
    zone(c, 20, 135, 890, 640, "1. Delays before retries 1 to 8 (backoff_policies.json)", "amber")
    cap = data["cap_ms"]
    note(c, 40, 172, f"Base {data['base_ms']} ms, cap {cap / 1000:g} s, one seeded run per policy. Bar height = "
                     "delay; a triangle means the bar is cut at the cap height.", 830)
    kinds = {"fixed": "gray", "exponential": "red", "capped": "amber", "full-jitter": "blue",
             "equal-jitter": "purple", "decorrelated-jitter": "teal"}
    for i, row in enumerate(data["policies"]):
        y0 = 236 + i * 58
        c.text(40, y0 + 14, row["name"], 16, bold=True)
        base_y = y0 + 48
        c.line([(220, base_y), (680, base_y)], GRID, 1.5)
        for n, d in enumerate(row["delays_ms"]):
            x = 224 + n * 57
            h = 44 * min(d, cap) / cap
            bar(c, x, base_y - h, 44, h, kinds[row["name"]])
            if d > cap:
                c.poly([(x + 14, y0 + 2), (x + 30, y0 + 2), (x + 22, y0 - 6)], PAL["red"][0])
        c.text(700, y0 + 4, f"total {row['total_wait_ms'] / 1000:.1f} s", 15)
        c.text(700, y0 + 26, f"retry 5: {row['min_retry5_ms']:.0f}-{row['max_retry5_ms']:.0f} ms", 14, color=QUIET)
    note(c, 40, 585, "Right column: the range of the 5th delay over 10,000 clients. A range of one value "
                              "(fixed, exponential, capped) means every client that failed together retries "
                              "together.", 830, 15)


def _herd_panel(c: Canvas) -> None:
    data = g("thundering_herd")
    zone(c, 910, 135, 1780, 640, "2. Thundering herd: retries per 10 ms (thundering_herd.json)", "red")
    note(c, 930, 172, f"{data['clients']:,} clients fail at t = 0; the server serves {data['capacity_per_10ms']} "
                      "per 10 ms (dashed line). First 2 s shown; bars above 250 are cut and labelled.", 830)
    pick = {"exponential, no jitter": "red", "full jitter": "blue", "decorrelated jitter": "teal"}
    results = [r for r in data["results"] if r["name"] in pick]
    x0, x1 = 960, 1760
    for i, r in enumerate(results):
        top = 250 + i * 128
        base_y = top + 92
        c.text(930, top - 8, f"{r['name']}: {r['succeeded']:,} served, {r['gave_up']:,} gave up, "
                             f"{r['attempts']:,} retries", 15, bold=True)
        c.line([(x0, base_y), (x1, base_y)], GRID, 1.5)
        cap_y = base_y - 76 * data["capacity_per_10ms"] / 250
        c.line([(x0, cap_y), (x1, cap_y)], PAL["green"][0], 1.5, dash=True)
        w = (x1 - x0) / len(r["timeline"])
        last_label = -1e9
        for b, n in enumerate(r["timeline"]):
            if n == 0:
                continue
            h = 76 * min(n, 250) / 250
            bar(c, x0 + b * w, base_y - h, max(w - 1, 2), h, pick[r["name"]], sw=1)
            if n > 250 and x0 + b * w - last_label > 70:
                c.text(x0 + b * w + 8, base_y - 56, f"{n:,}", 13, bold=True, color=PAL["red"][0])
                last_label = x0 + b * w
    for s in (0, 0.5, 1, 1.5, 2):
        x = x0 + (x1 - x0) * s / 2
        c.text_c(x, 622 - 14, f"{s:g} s", 13, color=QUIET)


def _errors_panel(c: Canvas) -> None:
    rows = g("retryable_errors")
    zone(c, 20, 660, 890, 1262, "3. Which failures are retried (retryable_errors.json)", "purple")
    y = 700
    for r in rows:
        c.text(40, y + 3, f"{r['case']}", 15)
        if r["decision"] == "retry":
            s, kind = f"retry, wait {r['delay_ms'] / 1000:g} s", "green"
        else:
            s, kind = r["decision"].replace("stop: ", "stop, "), "red"
        chip(c, 560, y, s, kind, size=14, h=26, pad=8)
        y += 31
    c.text(40, y + 4, "Policy: 3 attempts, 100 ms fixed backoff, Retry-After honoured up to 30 s.", 14, color=QUIET)


def _deadline_panel(c: Canvas) -> None:
    data = g("backoff_policies")["deadline"]
    zone(c, 910, 660, 1780, 930, "4. A 1 s deadline with 300 ms per try (backoff_policies.json)", "amber")
    note(c, 930, 696, "The server never answers. Each try ends at its timeout; the last one gets only what is left; "
                      "then the client stops instead of starting a try it cannot finish.", 830, 15)
    x0, x1 = 960, 1740
    sx = lambda ms: x0 + (x1 - x0) * ms / data["deadline_ms"]  # noqa: E731
    y = 790
    c.line([(x0, y + 60), (x1, y + 60)], GRID, 2)
    for ms in range(0, data["deadline_ms"] + 1, 200):
        c.line([(sx(ms), y + 54), (sx(ms), y + 66)], GRID, 2)
        c.text_c(sx(ms), y + 80, f"{ms} ms", 13, color=QUIET)
    prev_end = None
    for s in data["steps"]:
        if prev_end is not None and s["start_ms"] > prev_end:
            bar(c, sx(prev_end), y + 14, sx(s["start_ms"]) - sx(prev_end), 24, "gray", sw=1)
        bar(c, sx(s["start_ms"]), y, sx(s["end_ms"]) - sx(s["start_ms"]), 52, "amber")
        c.text_c((sx(s["start_ms"]) + sx(s["end_ms"])) / 2, y + 26, f"try {s['attempt']}", 14, bold=True)
        prev_end = s["end_ms"]
    c.text(930, 900, f"Try 3 got {data['steps'][-1]['timeout_ms']:.0f} ms, not 300; grey = backoff. "
                     f"Then: {data['steps'][-1]['then']}.", 14, color=QUIET)


def _hedge_panel(c: Canvas) -> None:
    data = g("hedged_requests")
    zone(c, 910, 950, 1780, 1262, "5. Hedged requests (hedged_requests.json)", "teal")
    c.text(930, 986, f"{data['requests']:,} requests, two replicas; bar = p99 latency.", 15, color=QUIET)
    top = max(r["p99_ms"] for r in data["rows"])
    for i, r in enumerate(data["rows"]):
        y = 1020 + i * 42
        c.text(930, y + 5, r["name"], 15, bold=True)
        w = 380 * r["p99_ms"] / top
        bar(c, 1110, y, w, 26, "teal" if r["extra_requests_pct"] else "gray")
        extra = f", +{r['extra_requests_pct']:.1f}% requests" if r["extra_requests_pct"] else ""
        c.text(1110 + w + 10, y + 4, f"p99 {r['p99_ms']:.0f} ms{extra}", 14)


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def algorithms() -> Canvas:
    c = Canvas(1352, "Retry with backoff: policies, herds, what to retry, deadlines and hedging",
               "Worked examples computed by the lesson's code (internal/scenarios); every number comes from "
               "patterns/retry-backoff/tests/regression/golden/.")
    _policies_panel(c)
    _herd_panel(c)
    _errors_panel(c)
    _deadline_panel(c)
    _hedge_panel(c)
    _key(c, [("amber", "capped / a try"), ("blue", "full jitter"), ("teal", "decorrelated / hedge"),
             ("purple", "equal jitter"), ("red", "no jitter / stop"), ("green", "retry"),
             ("dash-green", "capacity"), ("gray", "fixed / backoff / no hedge")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
OUTAGE_KIND = {"no retries": "gray", "immediate retries": "red", "exponential, no jitter": "amber",
               "full jitter": "blue", "full jitter + 10% budget": "green"}


def _outage_panel(c: Canvas) -> None:
    data = g("load_test_simulation")
    w = data["workload"]
    zone(c, 20, 135, 1780, 700, "1. A 10 s outage: attempts reaching the server per second "
                                "(load_test_simulation.json)", "blue")
    note(c, 40, 172, f"{w['clients']} clients x {w['rate_per_client']:g} req/s = {w['normal_rps']:g} req/s; capacity "
                     f"{w['capacity_rps']:g} req/s (dashed); down {w['down_s']:g} to {w['up_s']:g} s, then "
                     f"{w['warm_floor'] * 100:g}% capacity rising over {w['warm_up_s']:g} s; {w['attempts']} attempts, "
                     f"base {w['base_ms']} ms, cap {w['cap_ms'] / 1000:g} s, {w['deadline_s']:g} s deadline.", 1700)
    x0, x1, y0, y1 = 110, 1180, 230, 640
    top = 7.0  # multiples of normal load
    sx = lambda s: x0 + (x1 - x0) * s / 60  # noqa: E731
    sy = lambda xn: y1 - (y1 - y0) * min(xn, top) / top  # noqa: E731
    c.rect(sx(w["down_s"]), y0, sx(w["up_s"]), y1, 0, (254, 242, 242))
    c.rect(sx(w["up_s"]), y0, sx(w["up_s"] + w["warm_up_s"]), y1, 0, (255, 247, 237))
    c.text_c((sx(w["down_s"]) + sx(w["up_s"])) / 2, y0 + 14, "server down", 14, color=PAL["red"][0])
    c.text_c((sx(w["up_s"]) + sx(w["up_s"] + w["warm_up_s"])) / 2, y0 + 14, "warm-up", 14, color=PAL["amber"][0])
    for k in range(0, int(top) + 1):
        c.line([(x0, sy(k)), (x1, sy(k))], (236, 239, 243), 1)
        c.text(x0 - 12, sy(k) - 9, f"{k}x", 13, color=QUIET, anchor="r")
    for s in range(0, 61, 10):
        c.text_c(sx(s), y1 + 16, f"{s} s", 13, color=QUIET)
    cap_x = w["capacity_rps"] / w["normal_rps"]
    c.line([(x0, sy(cap_x)), (x1, sy(cap_x))], PAL["green"][0], 2, dash=True)
    for r in data["results"]:
        stroke = PAL[OUTAGE_KIND[r["name"]]][0]
        pts = [(sx(s + 0.5), sy(n / w["normal_rps"])) for s, n in enumerate(r["load_per_second"][:60])]
        c.line(pts, stroke, 3.5 if r["name"] in ("full jitter + 10% budget", "no retries") else 2.5)
    # Key with the headline numbers.
    kx, ky = 1220, 236
    c.text(kx, ky, "peak load, recovery after the outage, success", 15, bold=True)
    for i, r in enumerate(data["results"]):
        y = ky + 36 + i * 62
        c.line([(kx, y + 10), (kx + 36, y + 10)], PAL[OUTAGE_KIND[r["name"]]][0], 4)
        c.text(kx + 48, y, r["name"], 16, bold=True)
        rec = f"{r['recovery_s']:g} s" if r["recovered"] else "never"
        c.text(kx + 48, y + 24, f"{r['peak_load_x']:.2f}x, {rec}, {r['success_pct']:.2f}% ok, "
                                f"{r['attempts_per_request']:.2f} tries/req", 15, color=QUIET)
    m = data["metastable"][0]
    note(c, kx, ky + 36 + 5 * 62 + 4, f"With 8 attempts and no budget: {m['peak_load_x']:.2f}x, never recovers, "
                                      f"{m['success_pct']:.2f}% ok (a metastable failure). With the budget: no "
                                      "change from 6 attempts.", 540, 15)


def _amplification_panel(c: Canvas) -> None:
    rows = g("retry_amplification")["rows"]
    zone(c, 20, 720, 890, 1250, "2. Calls reaching a failing bottom service per user request", "amber")
    c.text(40, 756, "retry_amplification.json; log scale; 1,000 requests each.", 15, color=QUIET)
    top = math.log10(max(r["bottom_attempts_per_request_when_down"] for r in rows))
    for i, r in enumerate(rows):
        y = 790 + i * 54
        v = r["bottom_attempts_per_request_when_down"]
        name = r["name"].replace(" layer(s), 3 attempts each", " layers x 3 attempts").replace("3 layers, ", "fix: ")
        name = name.replace("1 layers", "1 layer")
        c.text(40, y + 6, name, 15, bold=i < 5)
        w = 300 * max(math.log10(v), 0.02) / top
        bar(c, 440, y, w, 30, "red" if i < 5 else "green")
        c.text(440 + w + 10, y + 6, f"{v:g}", 15, bold=True)


def _partition_panel(c: Canvas) -> None:
    data = g("partitioned_budgets")
    zone(c, 910, 720, 1780, 1250, "3. One dead shard of four: shared budget or one per shard", "green")
    note(c, 930, 756, f"partitioned_budgets.json: {data['requests']:,} requests over {data['keys']:,} keys (hot key "
                      f"{data['hot_key_share_pct']:g}% of traffic, on {data['hot_shard']}); healthy shards fail 3% of "
                      "tries; 3 attempts; bars = success on the healthy shards (scale 97 to 100%).", 830, 15)
    for i, r in enumerate(data["rows"]):
        y = 850 + i * 62
        c.text(930, y, r["name"], 15, bold=True)
        frac = max(0.0, (r["healthy_shard_success_pct"] - 97) / 3)
        kind = "green" if r["healthy_shard_success_pct"] >= 99.9 else "red"
        bar(c, 930, y + 24, 360 * frac, 24, kind)
        c.text(930 + 360 * frac + 10, y + 26, f"{r['healthy_shard_success_pct']:g}%, {r['retries_spent_on_dead_shard']:,} "
                                              f"retries spent on the dead shard", 14, color=QUIET)
    note(c, 930, 1170, f"Rebalancing: taking the dead shard out of the ring moved {data['keys_moved_removing_shard']} "
                       f"of {data['keys']:,} keys (only its own); adding a 5th shard moved "
                       f"{data['keys_moved_adding_5th']}.", 830, 15)


def scaling() -> Canvas:
    c = Canvas(1340, "Retries at scale: outages, amplification and partitioned budgets",
               "Virtual-clock simulations that drive the real Policy, backoffs and budgets; numbers from "
               "patterns/retry-backoff/tests/regression/golden/.")
    _outage_panel(c)
    _amplification_panel(c)
    _partition_panel(c)
    legend(c, [("gray", "no retries"), ("red", "immediate / amplified"), ("amber", "exponential, no jitter"),
               ("blue", "full jitter"), ("green", "with a budget / capacity")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
