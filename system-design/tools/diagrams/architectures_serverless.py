"""Diagrams of system-design/architectures/serverless (Node.js): architecture, algorithms, scaling.

Every measured number drawn is read from
architectures/serverless/tests/regression/golden/*.json (the running app's
settings, such as 4 partitions, are written here), so the images show
what the lesson code produced: cold and warm starts on a timeline,
throttling by the account limit, reserved concurrency, the retry schedule of
an async event, the double-charge matrix, database connections with and
without a proxy, rebalancing of ordered lanes, the orchestrator's fan-out,
the spiky virtual-clock load test, the break-even against a container fleet
and the capacity plan.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "architectures/serverless"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=14, color=QUIET, step=20):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=13):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _fmt(n):
    return f"{n:,.0f}" if n >= 100 else f"{n:g}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    cs = _g("cold_start")
    first = cs["timeline"][0]
    warm = next(t for t in cs["timeline"] if not t["coldStart"] and t["what"].startswith("burst"))
    cc = _g("concurrency")
    c = Canvas(1274, "Serverless: a local function-as-a-service runtime behind an HTTP front door",
               f"architectures/serverless/ (Node.js 22, standard library). First request {first['latencyMs']:g} ms "
               f"(init {first['initMs']:g} + handler {first['durationMs']:g}); warm {warm['latencyMs']:g} ms "
               f"(cold_start.json).")
    purple, red = PAL["purple"][0], PAL["red"][0]
    small = {"title_size": 19, "line_size": 16}

    zone(c, 20, 130, 290, 858, "Callers", "gray")
    prod = box(c, 35, 180, 275, 315, "Producers", ["POST /functions/{f}/", "invocations with", "X-Invocation-Type: Event"],
               "gray", **small)
    ops = box(c, 35, 350, 275, 505, "On call", ["GET /metrics, /health", "GET /logs/{requestId}", "PUT .../concurrency",
                                                "PUT .../fault"], "gray", **small)
    shop = box(c, 35, 600, 275, 780, "Shop app", ["GET /api/products/{id}", "POST /api/orders", "POST /api/checkout",
                                                "POST /api/reports (async)"],
               "gray", **small)

    zone(c, 350, 130, 640, 858, "HTTP front door", "amber")
    api = box(c, 365, 180, 625, 330, "Platform API", ["async invoke: 202 at once,", "runs later; metrics, logs,",
                                                      "concurrency, faults"], "amber", **small)
    ans = box(c, 365, 376, 625, 512, "Invocation's answer", ["X-Request-Id; if it ran:", "X-Cold-Start", "X-Init-Duration-Ms",
                                                      "X-Billed-Duration-Ms"], "amber", **small)
    gw = box(c, 365, 552, 625, 838, "API gateway", ["route to a function", "sync: wait for it", "ok -> its statusCode",
                                                    "throttled -> 429,", "Retry-After: 1", "timeout -> 504",
                                                    "error -> 502"], "amber", **small)

    # The platform: whoever invokes, step 1 decides, then a warm or a cold instance runs the function.
    zone(c, 700, 130, 1250, 858, "Function platform (scheduler)", "blue")
    inv = box(c, 715, 180, 965, 335, "Async invoker", ["retries 2 (1 min, 2 min)", "throttles wait, not counted",
                                                       "max event age 6 h", "then the DLQ, with reason"],
              "purple", **small)
    lim = box(c, 715, 395, 965, 622, "1. Concurrency unit?", ["account limit 1,000", "(min 100 unreserved);",
                                                         "reserved: cap, guarantee;", "provisioned: ready,",
                                                         "always counted; no unit:", "throttle (function,",
                                                         "account, burst)"], "blue", **small)
    noisy, guard = cc["rows"][2], cc["rows"][3]
    nn = box(c, 715, 684, 965, 842, "Noisy neighbour",
             [f"a batch job holds all {noisy['peakAccount']}:", f"{noisy['api']['throttled']} of 20 API calls get 429",
              f"API reserved 30: {guard['api']['ok']} of", f"20 ok, batch keeps {guard['batch']['ok']}",
              "(concurrency.json)"], "red", **small)
    cold = box(c, 1014, 180, 1238, 320, "2a. Cold start", ["new instance: init phase", "(runtime, imports, db)",
                                                           "then the handler"], "blue", **small)
    pool = box(c, 1014, 346, 1238, 486, "2b. Warm start", ["reuse an idle instance", "(most recent first);",
                                                           "module state kept"], "blue", **small)
    reap = box(c, 1014, 536, 1238, 676, "3. Idle reaper", ["no call for 60 s (5 min in", "the simulation): scale to",
                                                           "zero; billed: init +", "handler, whole ms x GB"], "blue", **small)
    kill = box(c, 1014, 702, 1238, 842, "4. Limits", ["timeout or memory", "over the limit (OOM):", "the instance dies;",
                                                      "CPU grows with memory"], "red", **small)

    zone(c, 1320, 130, 1780, 858, "Functions (one request per instance)", "teal")
    fns = [("get-product", "512 MB, reads the database"), ("create-order", "512 MB, sends to the payments queue"),
           ("charge, refund", "256 MB; each acts once per order"),
           ("validate / reserve / release", "256 MB, the workflow's steps"),
           ("notify", "256 MB, the workflow's last step"), ("report", "1,024 MB, async, 15 s timeout")]
    fb = [box(c, 1360, 180 + i * 112, 1695, 262 + i * 112, name, [what], "teal", **small)
          for i, (name, what) in enumerate(fns)]

    zone(c, 20, 920, 1100, 1144, "Workflow and queue: they invoke functions too", "purple")
    wf = box(c, 35, 965, 625, 1129, "Checkout workflow",
             ["Validate -> Reserve (map, at most 10 at once) -> Charge -> Notify;",
              "a failed Reserve releases the stock; a failed Charge or Notify",
              "refunds the card first, then releases; retries per state;", "billed per state transition"],
             "purple", **small)
    q = box(c, 720, 965, 1085, 1129, "Payments queue", ["4 partitions, poller", "batch 10, concurrency 10", "visibility 36 s = 6 x 6 s",
                                                        "partial batch failures", "5 receives -> DLQ"],
            "purple", **small)
    zone(c, 1150, 920, 1780, 1144, "State", "green")
    once = box(c, 1165, 965, 1448, 1129, "Charging once", ["a delivery claims the order", "(conditional write, lease);", "the card call has a key;",
                                                           "result kept 24 h; a refund", "closes the order for good"], "green", **small)
    db = box(c, 1467, 965, 1765, 1129, "Database behind a proxy", ["100 connections allowed;", "the proxy opens up to 20, lends",
                                                                   "one per invocation; a pool per", "instance would need 10 each"], "green", **small)

    # Requests.
    c.arrow([(prod.x1, 235), (api.x0, 235)])
    c.arrow([(ops.x1, 420), (320, 420), (320, 290), (api.x0, 290)])
    c.arrow([(shop.x1, shop.cy), (gw.x0, shop.cy)])
    c.arrow([(ans.cx, api.y1), (ans.cx, ans.y0)])
    c.arrow([(ans.cx, gw.y0), (ans.cx, ans.y1)])
    c.arrow([(gw.x1, 580), (lim.x0, 580)])
    c.arrow([(lim.x1, 410), (990, 410), (990, cold.cy), (cold.x0, cold.cy)])
    c.arrow([(lim.x1, 440), (pool.x0, 440)])
    c.arrow([(reap.cx, reap.y0), (reap.cx, pool.y1)])
    c.arrow([(cold.x1, cold.cy), (1320, cold.cy)])
    c.arrow([(pool.x1, pool.cy), (1320, pool.cy)])
    c.arrow([(fb[0].x1, fb[0].cy), (1744, fb[0].cy), (1744, db.y0)])
    c.arrow([(fb[1].x1, fb[1].cy), (1744, fb[1].cy), (1744, db.y0)])
    c.arrow([(fb[2].x1, fb[2].cy), (1716, fb[2].cy), (1716, 888), (1400, 888), (1400, once.y0)])

    # Asynchronous events, messages and workflow steps.
    c.arrow([(api.x1, 255), (inv.x0, 255)], color=purple)
    c.arrow([(gw.x1, 564), (670, 564), (670, 300), (inv.x0, 300)], color=purple)
    c.arrow([(inv.cx, inv.y1), (inv.cx, lim.y0)], color=purple)
    c.arrow([(590, gw.y1), (590, wf.y0)], color=purple)
    c.text(578, 878, "POST /api/checkout", 17, color=QUIET, anchor="r")
    c.arrow([(wf.x1, 1047), (670, 1047), (670, 606), (lim.x0, 606)], color=purple)
    c.arrow([(q.x0, 1047), (670, 1047), (670, 606), (lim.x0, 606)], color=purple)
    c.arrow([(fb[1].x0, fb[1].cy), (1342, fb[1].cy), (1342, 888), (902, 888), (902, q.y0)], "payment message", at=(1122, 888),
            color=purple, label_size=17)

    # What the limits do and what the measured case shows.
    c.arrow([(kill.x1, kill.cy), (1320, kill.cy)], color=red)
    c.arrow([(nn.cx, nn.y0), (nn.cx, lim.y1)], dash=True)
    legend(c, [("gray", "caller"), ("amber", "front door"), ("blue", "scheduler"), ("teal", "function"),
               ("purple", "async, queue, workflow"), ("green", "state"), ("red", "limits, failure"),
               ("arrow", "call"), ("arrow-purple", "event or step"), ("arrow-red", "kills the instance"),
               ("dash", "measured case of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _lifecycle_panel(c: Canvas) -> None:
    cs = _g("cold_start")
    zone(c, 20, 130, 600, 600, "1. Cold, warm, scale to zero (cold_start.json)", "amber")
    y = 175
    scale = 0.75  # px per ms
    for t in cs["timeline"]:
        c.text(40, y + 2, f"{t['atMs'] / 1000:g} s", 13, bold=True)
        c.text(100, y + 2, "#" + t["instanceId"].split("#")[1], 13, color=QUIET)
        x = 140
        if t["coldStart"]:
            _bar(c, x, y, t["initMs"] * scale, 20, "amber")
            x += t["initMs"] * scale
        _bar(c, x, y, t["durationMs"] * scale, 20, "green" if not t["coldStart"] else "blue")
        c.text(x + t["durationMs"] * scale + 8, y + 2, f"{t['latencyMs']:g} ms", 13, color=QUIET)
        y += 30
    s = cs["stats"]
    y = _para(c, 40, y + 4, f"Amber is the init phase, blue the handler after it, green a warm handler. The burst of 5 "
                            f"reuses one warm instance and starts 4; after 6 quiet minutes all {s['scaledToZero']} "
                            f"instances had scaled to zero, so the next call is cold again.", 540, 13, step=19)
    p = cs["provisioned"]
    lk = cs["leak"]
    y = _para(c, 40, y + 6, f"With 2 provisioned instances the same burst has {p['coldStarts']} cold starts, not 4. "
                            f"A cache that grows {lk['leakMbPerInvocation']} MB per warm call kills its instance "
                            f"(OOM) on call {lk['firstOomAt']}.", 540, 13, step=19)


def _throttle_panel(c: Canvas) -> None:
    cc = _g("concurrency")
    zone(c, 620, 130, 1190, 600, "2. Limits, account 100 (concurrency.json)", "blue")
    names = ["150 API calls at once", "API reserved 30 (a cap)", "batch holds 100, 20 API calls",
             "API reserved 30 (a guarantee)", "20 new instances a second"]
    y = 175
    for name, r in zip(names, cc["rows"][:5]):
        part = r["api"]
        total = part["ok"] + part["throttled"]
        c.text(640, y, name, 13, bold=True)
        w_ok = 300 * part["ok"] / total
        _bar(c, 640, y + 22, w_ok, 18, "green")
        if part["throttled"]:
            _bar(c, 640 + w_ok, y + 22, 300 * part["throttled"] / total, 18, "red")
        reason = ", ".join(f"{k}" for k in part["reasons"]) or "none"
        c.text(960, y + 23, f"{part['ok']} ok, {part['throttled']} x 429", 13, color=QUIET)
        c.text(960, y + 1, f"reason: {reason}", 12, color=QUIET)
        y += 56
    a = cc["rows"][5]["async"]
    _para(c, 640, y + 4, f"The same limit with async events: {a['accepted']} batch events are throttled "
                         f"{a['throttleRetries']:,} times, wait with backoff, and all {a['succeeded']} finish by "
                         f"{a['lastFinishedSec']:g} s. Throttling a queue is cheap; throttling a user is a 429.",
          530, 13, step=19)


def _retry_panel(c: Canvas) -> None:
    a = _g("async")
    zone(c, 1210, 130, 1780, 600, "3. Async retries and double charges (async.json)", "purple")
    att = a["failing"]["attempts"]
    x0, x1, y = 1240, 1700, 190
    c.line([(x0, y + 10), (x1, y + 10)], PAL["purple"][0], 2)
    span = att[-1]["atSec"]
    for t in att:
        x = x0 + (x1 - 60 - x0) * t["atSec"] / span
        c.circle(x, y + 10, 7, PAL["red"][1], PAL["red"][0])
        c.text(x, y + 24, f"{t['atSec']:g} s", 12, anchor="m", color=QUIET)
    chip(c, x1 - 30, y - 4, "DLQ", "red", size=13, h=28, pad=8, bold=True)
    c.text(x0, y - 22, "always failing: attempt 1, retry after 1 min, after 2 min, then the DLQ", 12, color=QUIET)
    modes = ["naive", "eventual", "store", "store+key"]
    causes = ["client retried the request", "two deliveries at once", "timeout after the charge, then a retry",
              "visibility timeout shorter than the function"]
    short = ["client retried POST", "two at once", "timeout after charge", "visibility < function"]
    y = 268
    for i, m in enumerate(modes):
        c.text(1440 + i * 85, y, m, 12, bold=True, anchor="m")
    y += 24
    by = {(r["cause"], r["mode"]): r for r in a["doubleCharge"]}
    for cause, label in zip(causes, short):
        c.text(1230, y + 6, label, 12)
        for i, m in enumerate(modes):
            r = by[(cause, m)]
            kind = "red" if r["extraCharges"] else "green"
            stroke, fill = PAL[kind]
            c.rect(1405 + i * 85, y, 1475 + i * 85, y + 28, 5, fill, stroke, 2)
            c.text(1440 + i * 85, y + 6, f"+{r['extraCharges']}" if r["extraCharges"] else "ok", 12, anchor="m")
        y += 36
    _para(c, 1230, y + 6, "20 orders per cell; red is extra charges. Only a conditional claim in the idempotency "
                          "table plus an idempotency key on the card call survives all four causes: a function that "
                          "times out after charging never records the result.", 530, 13, step=19)


def _db_panel(c: Canvas) -> None:
    d = _g("connections")
    zone(c, 20, 615, 600, 990, "4. Database connections (connections.json)", "green")
    y = 660
    for r in d["rows"]:
        bad = r["errorPct"] > 0
        c.text(40, y, r["case"], 13, bold=True)
        _bar(c, 40, y + 22, 3 * r["dbPeak"], 16, "red" if r["dbRefused"] else "green")
        c.text(360, y + 22, f"db peak {r['dbPeak']} of {d['database']['maxConnections']}", 13, color=QUIET)
        c.text(40, y + 46, f"errors {r['errorPct']:g}%, p99 {r['p99Ms']:g} ms, "
                           f"{r['instancesCreated']:,} instances created", 13,
               color=PAL["red"][0] if bad else QUIET)
        y += 80
    _para(c, 40, y + 2, f"{d['load']['rps']:,} req/s for {d['load']['seconds']} s. A pool of 10 per instance fills the database at 10 instances, and every new instance "
                        "fails its init. Idle instances keep their connections until they scale to zero. The "
                        "proxy lends one connection per invocation.", 540, 13, step=19)


def _lanes_panel(c: Canvas) -> None:
    p = _g("partitions")
    zone(c, 620, 615, 1190, 990, "5. Lanes and per-key order (partitions.json)", "teal")
    y = 660
    c.text(640, y, "32 lanes moved per change (green sticky, amber modulo):", 13, bold=True)
    y += 26
    sticky, modulo = p["rebalance"][0]["steps"], p["rebalance"][1]["steps"]
    for s, m in zip(sticky, modulo):
        c.text(640, y + 2, f"{s['from']} -> {s['to']}", 12)
        _bar(c, 720, y, 6 * s["moved"], 9, "green")
        _bar(c, 720, y + 10, 6 * m["moved"], 9, "amber")
        c.text(880, y + 2, f"sticky {s['moved']}, modulo {m['moved']} (least {s['leastPossible']})", 12, color=QUIET)
        y += 26
    y += 8
    for r in p["order"]:
        c.text(640, y, f"{r['mode']}: {r['inversions']} per-key inversions, {r['keysEndingStale']} keys end stale", 13,
               bold=True, color=PAL["red"][0] if r["inversions"] else PAL["green"][0])
        y += 22
    seq = next(r for r in p["order"] if r["mode"] == "unordered")["acct7FirstApplied"]
    c.text(640, y, "acct-7 applied (unordered): " + ",".join(str(x) for x in seq[14:24]), 12, color=QUIET)
    y += 24
    h = p["hot"]
    _para(c, 640, y, f"Ordered lanes hash each key to one lane, so retries hold only that lane. A key with "
                     f"{h['hotShare'] * 100:g}% of the events puts {h['busiestLanePct']:g}% on one lane "
                     f"(even share {h['evenLanePct']:g}%).", 530, 13, step=19)


def _workflow_panel(c: Canvas) -> None:
    o = _g("orchestration")
    zone(c, 1210, 615, 1780, 990, "6. Fan-out, orchestrator (orchestration.json)", "amber")
    y = 660
    for r in o["runs"]:
        label = "parallel map" if r["transitions"] else "a function waiting on each step"
        c.text(1230, y, label, 13, bold=True)
        _bar(c, 1230, y + 22, r["durationMs"] / 2.5, 16, "blue" if r["transitions"] else "amber")
        c.text(1230 + r["durationMs"] / 2.5 + 10, y + 22, f"{r['durationMs']:g} ms", 13, color=QUIET)
        c.text(1230, y + 44, f"${r['usdPerMillion']['total']:g} per M checkouts (${r['usdPerMillion']['transitions']:g} of it "
                             f"transitions, {r['waitingGbSeconds']:g} GB-s waiting)", 12, color=QUIET)
        y += 76
    f = o["failure"]
    y = _para(c, 1230, y, f"A sold-out item fails the map; the catch runs Release only after the reservations in "
                          f"flight finish: stock {f['stockBefore']} -> {f['stockAfter']}, charged {f['charged']}.",
              530, 13, step=19)
    for r in o["fanout"]:
        c.text(1230, y + 6, f"100 checkouts, map at most {r['maxConcurrency']}: reserve-stock peak "
                            f"{r['reservePeakConcurrency']}, p99 {r['p99Ms']:g} ms", 13, color=QUIET)
        y += 24
    n = next(r for r in o["compensated"] if r["fault"] == "notify never works")
    _para(c, 1230, y + 10, f"If Notify never works the card goes back first: charged {n['charges']}, refunded "
                           f"{n['refunds']}, stock {n['stockAfter']}.", 530, 13, step=19)


def algorithms() -> Canvas:
    c = Canvas(1080, "How the platform decides: cold starts, limits, retries, connections, lanes, fan-out",
               "Six worked examples on a virtual clock; every bar and number is read from the golden files.")
    _lifecycle_panel(c)
    _throttle_panel(c)
    _retry_panel(c)
    _db_panel(c)
    _lanes_panel(c)
    _workflow_panel(c)
    legend(c, [("amber", "init phase, cold"), ("blue", "handler after init"), ("green", "warm, ok, sticky"),
               ("red", "throttled, failed, extra charge"), ("purple", "async"), ("teal", "lanes")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _series_panel(c: Canvas) -> None:
    lt = _g("load_test")
    od = lt["spiky"]["results"][0]
    s = od["series"]
    zone(c, 20, 130, 1080, 560, "1. Spiky traffic on demand (load_test.json, 5 s buckets)", "blue")
    x0, x1, y0, y1 = 90, 1050, 225, 470
    peak = max(max(p["rps"] for p in s), 1)
    top = math.ceil(peak / 500) * 500
    c.line([(x0, y1), (x1, y1)], QUIET, 1.5)
    c.line([(x0, y0), (x0, y1)], QUIET, 1.5)
    for v in range(0, top + 1, 1000):
        y = y1 - (y1 - y0) * v / top
        c.text(x0 - 8, y - 8, f"{v:,}", 12, anchor="r", color=QUIET)
    tmax = s[-1]["t"]
    for t in range(0, tmax + 1, 120):
        c.text(x0 + (x1 - x0) * t / tmax, y1 + 6, f"{t} s", 12, anchor="m", color=QUIET)

    def pts(key, k=1.0):
        return [(x0 + (x1 - x0) * p["t"] / tmax, y1 - (y1 - y0) * min(top, p[key] * k) / top) for p in s]

    c.line(pts("rps"), PAL["blue"][0], 2.5)
    c.line(pts("instances"), PAL["green"][0], 2.5)
    for p in s:
        if p["cold"] > 0:
            x = x0 + (x1 - x0) * p["t"] / tmax
            h = 4 + 60 * p["cold"] / max(q["cold"] for q in s)
            c.rect(x - 3, y1 - h, x + 3, y1, 1, PAL["amber"][1], PAL["amber"][0], 1.5)
    c.text(x0 + 10, y0 - 30, "blue: requests/s   green: live instances (same scale)   amber: cold starts in the bucket", 13,
           color=QUIET)
    _para(c, 40, 490, f"{od['requests']:,} requests. Instances follow the spikes up within seconds "
                      f"(peak {od['peakConcurrency']} at once) and fall to zero in the 6 quiet minutes "
                      f"({od['scaledToZero']} scaled to zero), so the second spike pays its cold starts again: "
                      f"{od['coldStarts']:,} in all, {od['coldPct']:g}% of requests.", 1020, 14, step=20)


def _results_panel(c: Canvas) -> None:
    lt = _g("load_test")
    zone(c, 1100, 130, 1780, 560, "2. Same traffic, seven setups", "purple")
    heads = [("setup", 1120), ("ok %", 1400), ("p99", 1460), ("p99.9", 1530), ("cold", 1610), ("$/M", 1690)]
    y = 175
    for h, x in heads:
        c.text(x, y, h, 13, bold=True)
    y += 26
    names = {"on demand": "on demand", "provisioned 200": "provisioned 200", "reserved 150 (a cap)": "reserved 150",
             "noisy neighbour, no reservation": "noisy neighbour", "noisy neighbour, API reserved 500": "neighbour, reserved 500",
             "fleet of 6 containers (base load)": "6 containers", "fleet of 60 containers (peak)": "60 containers"}
    for r in lt["spiky"]["results"]:
        bad = r["okPct"] < 95
        col = PAL["red"][0] if bad else None
        kw = {"color": col} if col else {}
        c.text(1120, y, names[r["config"]], 13, bold=True, **kw)
        c.text(1400, y, f"{r['okPct']:g}", 13, **kw)
        c.text(1460, y, f"{r['p99Ms']:,.0f}", 13, **kw)
        c.text(1530, y, f"{r['p999Ms']:,.0f}", 13, **kw)
        c.text(1610, y, f"{r['coldStarts']:,}", 13, **kw)
        c.text(1690, y, f"{r['costPerMillion']:g}", 13, **kw)
        y += 28
    _para(c, 1120, y + 6, "Latency in ms. Provisioned concurrency trims the cold tail and nearly doubles the cost for this "
                          "spiky load. A batch neighbour without limits takes the account; a reservation protects "
                          "the API. A fleet sized for the base melts in the spike; sized for the peak it is faster "
                          "and dearer.", 640, 13, step=19)


def _breakeven_panel(c: Canvas) -> None:
    cost = _g("cost")
    zone(c, 20, 580, 900, 1070, "3. Cost per month against requests per second (cost.json)", "amber")
    x0, x1, y0, y1 = 110, 870, 640, 960
    rows = cost["table"]
    lo, hi = math.log10(rows[0]["rps"]), math.log10(rows[-1]["rps"])
    vmax = max(max(r["serverless"], r["fleet"]) for r in rows)
    vlo, vhi = math.log10(0.1), math.log10(vmax * 1.5)
    X = lambda v: x0 + (x1 - x0) * (math.log10(v) - lo) / (hi - lo)  # noqa: E731
    Y = lambda v: y1 - (y1 - y0) * (math.log10(max(v, 0.1)) - vlo) / (vhi - vlo)  # noqa: E731
    c.line([(x0, y1), (x1, y1)], QUIET, 1.5)
    c.line([(x0, y0), (x0, y1)], QUIET, 1.5)
    for r in rows:
        c.text(X(r["rps"]), y1 + 6, _fmt(r["rps"]), 12, anchor="m", color=QUIET)
    for v in (1, 10, 100, 1000):
        c.text(x0 - 8, Y(v) - 8, f"${v:,}", 12, anchor="r", color=QUIET)
    c.line([(X(r["rps"]), Y(r["serverless"])) for r in rows], PAL["amber"][0], 3)
    # The fleet's cost is a staircase (src/cost.js): one step up per container, so the lines cross at the break-even.
    f, pr = cost["profiles"]["fleet"], cost["prices"]
    per = f["vcpu"] * 1000 * f["targetUtil"] / f["cpuMs"] / f["peakFactor"]
    month = (f["vcpu"] * pr["containerVcpuHour"] + f["memoryGb"] * pr["containerGbHour"]) * 730
    stair, n = [(rows[0]["rps"], rows[0]["fleet"])], f["minContainers"]
    while n * per < rows[-1]["rps"] - 1e-6:
        stair += [(n * per, k * month + pr["loadBalancerMonthly"]) for k in (n, n + 1)]
        n += 1
    stair.append((rows[-1]["rps"], rows[-1]["fleet"]))
    c.line([(X(v), Y(usd)) for v, usd in stair], PAL["teal"][0], 3)
    be = cost["breakEvenRps"]["api"]
    bx = X(be)
    c.line([(bx, y0), (bx, y1)], PAL["red"][0], 1.5, dash=True)
    c.text(bx + 8, y0, f"break-even {be:g} req/s", 13, bold=True, color=PAL["red"][0])
    c.text(x0 + 10, y0 + 30, "amber: serverless (requests + GB-s + gateway)", 13, color=PAL["amber"][0])
    c.text(x0 + 10, y0 + 52, "teal: containers sized for 3x peak, min 2, + load balancer", 13, color=PAL["teal"][0])
    p = cost["profiles"]["api"]
    _para(c, 40, 990, f"API profile: {p['cpuMs']} ms CPU + {p['ioMs']} ms waiting at {p['memoryMb']} MB. An I/O-heavy "
                      f"profile (waits {cost['profiles']['ioHeavy']['ioMs']} ms) breaks even at "
                      f"{cost['breakEvenRps']['ioHeavy']:g} req/s: serverless bills the waiting, a container does not. "
                      f"Prices are illustrative.", 840, 13, step=19)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    a = cap["assumptions"]
    zone(c, 920, 580, 1780, 1070, "4. Capacity at 1x, 10x, 100x (capacity.json)", "teal")
    y = _para(c, 940, 620, f"{a['apiRequestsPerDay'] // 1_000_000}M API requests/day, peak x{a['peakFactor']}, "
                           f"{a['apiBilledMs']} ms at {a['apiMemoryMb']} MB, spikes {a['spikeConcurrencyFactor']}x the "
                           f"steady concurrency, {a['dbShareOfApi'] * 100:g}% of calls use the database.", 820, 13,
              step=19)
    y += 8
    heads = [("", 940), ("peak req/s", 1000), ("spike conc.", 1130), ("account limit", 1250), ("db via proxy", 1380),
             ("db direct", 1510), ("$/month", 1640)]
    for h, x in heads:
        c.text(x, y, h, 13, bold=True)
    y += 26
    for r in cap["at"]:
        vals = [f"{r['multiplier']}x", f"{r['peakRps']:,.0f}", f"{r['spikeConcurrency']:,}", f"{r['accountLimitNeeded']:,}",
                f"{r['dbConnectionsViaProxy']:,}", f"{r['dbConnectionsDirect']:,}", f"{r['monthly']['total']:,}"]
        for (h, x), v in zip(heads, vals):
            c.text(x, y, v, 13, bold=(h == ""), color=PAL["red"][0] if h == "db direct" else None or (31, 41, 55))
        y += 28
    one = cap["at"][0]
    y = _para(c, 940, y + 8, f"Already at 1x the spike needs {one['accountLimitNeeded']:,} units, past the default "
                         f"{a['accountDefaultLimit']:,}: ask for a higher limit before launch. Direct pools need "
                         f"{one['dbConnectionsDirect']:,} connections; a proxy needs {one['dbConnectionsViaProxy']:,}. "
                         f"Logs grow to {one['logGBPerDay']:g} GB a day. At 10x a fleet costs "
                         f"${cap['at'][1]['fleet']['monthly']:,} against ${cap['at'][1]['monthly']['total']:,}.",
          820, 13, step=19)
    cost = _g("cost")
    y += 14
    c.text(940, y, "Memory size (cost.json): more memory is more CPU, billed per GB-second", 14, bold=True)
    y += 28
    cols = [("memory", 940), ("API: ms", 1080), ("API: $ per M", 1200), ("400 ms CPU job: ms", 1360),
            ("job: $ per M", 1560)]
    for h, x in cols:
        c.text(x, y, h, 13, bold=True)
    y += 26
    for a_row, b_row in zip(cost["memoryTuning"], cost["memoryTuningCpuHeavy"]):
        vals = [f"{a_row['memoryMb']:,} MB", f"{a_row['durationMs']:g}", f"{a_row['costPerMillion']:g}",
                f"{b_row['durationMs']:,.0f}", f"{b_row['costPerMillion']:g}"]
        for (_, x), v in zip(cols, vals):
            c.text(x, y, v, 13)
        y += 22
    _para(c, 940, y + 6, "Past 1,769 MB (one full vCPU) a single-threaded handler gets no faster, so the bill only "
                         "grows. For a CPU-bound job the price per request barely moves up to that point while the "
                         "latency falls 13x.", 820, 13, step=19)


def scaling() -> Canvas:
    c = Canvas(1160, "Running serverless at scale: spikes, setups, cost and capacity",
               "The virtual-clock load test (12 simulated minutes), the break-even against a container fleet, "
               "and the capacity plan.")
    _series_panel(c)
    _results_panel(c)
    _breakeven_panel(c)
    _capacity_panel(c)
    legend(c, [("blue", "traffic"), ("green", "instances"), ("amber", "cold starts, serverless cost"),
               ("teal", "container fleet"), ("red", "fails, break-even"), ("purple", "results")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
