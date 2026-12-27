"""Diagrams of system-design/scalability/stateless-services (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
scalability/stateless-services/tests/regression/golden/*.json, so the
images show what the lesson code produced: the stateful bugs behind a
round-robin balancer and the step that fixes each one, session store
against signed tokens (hops, size, rotation, revocation), read-your-writes
on a lagging replica, graceful shutdown, the virtual-clock load test with
scaling 2 to 8 to 3, rolling deploys, sharding, hot keys, a store outage
and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, text_width, wrap, zone

PATTERN = "scalability/stateless-services"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _n(x):
    """Thousands with commas, no trailing .0."""
    if isinstance(x, float) and not x.is_integer():
        return f"{x:,}"
    return f"{int(x):,}"


def _row(rows, key, value):
    return next(r for r in rows if r[key] == value)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    sim = _g("load_test")
    sl = _row(sim["results"], "config", "stateless, session store")
    steps = _g("steps")["rows"]
    first, last = steps[0], steps[8]
    c = Canvas(1420, "Stateless services: the state lives outside the process",
               "scalability/stateless-services/ (Node.js 22, standard library). Any instance serves any request, "
               "so the balancer needs no stickiness.")
    violet, blue = PAL["purple"][0], PAL["blue"][0]

    zone(c, 20, 130, 250, 965, "Clients", "gray")
    br = box(c, 35, 180, 235, 300, "Browser", ["cookie session=...", "cv=<cart version>"], "gray", 19, 16)
    ph = box(c, 35, 460, 235, 580, "Phone app", ["Bearer <token>", "X-Cart-Version"], "gray", 19, 16)
    bot = box(c, 35, 740, 235, 860, "A bot", ["20 req/s", "from one IP"], "gray", 19, 16)

    zone(c, 310, 130, 550, 965, "Balancer", "blue")
    lb = box(c, 325, 180, 535, 945, "Round robin", ["no stickiness", "GET /ready every 2 s", "out after 2 failures",
                                                   "new instance in at", "its first ok check"], "blue", 19, 16)

    zone(c, 630, 130, 1070, 965, "Shop instances (2 to 8, identical)", "teal")
    inst = [box(c, 650, y0, 1050, y0 + 120, name,
                ["code + env only; config cached 5 s;", "price cache invalidated by pub/sub;",
                 "nothing that must survive a restart"], "teal", 18, 16)
            for name, y0 in (("i-1", 180), ("i-2", 320), ("i-N", 460))]
    keys = box(c, 650, 635, 1000, 775, "Signed tokens (the other option)",
               ["HS256 with a kid; any instance", "verifies with the keyring, no store hop;",
                "logout needs a deny list: looked up,", "or pushed + read once at start"], "amber", 17, 16)
    drain = box(c, 650, 815, 1050, 945, "On SIGTERM (graceful drain)",
                ["1. GET /ready answers 503, keep serving", "2. after pre-stop (5 s) close the listener",
                 "3. finish in-flight requests, then exit 0"], "teal", 18, 16)

    zone(c, 1260, 130, 1780, 965, "Shared state (outside every instance)", "purple")
    store = box(c, 1280, 180, 1760, 360, "Session store (Redis-like, simulated)",
                ["sess:{id}   cart:{user} (versioned)   deny:list", "rl:{ip} sliding window; 4 shards on a hash ring",
                 "(128 vnodes), primary + async replica;",
                 f"{sl['hopsPerRequest']} hops per request in the load test"], "purple", 19, 16)
    cfg = box(c, 1280, 385, 1760, 500, "config:shop", ["rate limit, version;", "read by every instance"], "purple", 19, 16)
    lease = box(c, 1280, 525, 1760, 640, "Lease + fencing", ["one cron leader; the reminder sink refuses", "a stale token and a tick it already has"],
                "purple", 19, 16)
    objs = box(c, 1280, 665, 1760, 780, "Object storage", ["uploads;", "every instance reads them"], "purple", 19, 16)
    pubs = box(c, 1280, 805, 1760, 945, "Pub/sub", ["cart events, price invalidation,", "deny list"], "purple", 19, 16)

    for b in (br, ph, bot):
        c.arrow([(b.x1, b.cy), (lb.x0, b.cy)])
    for b in inst:
        c.arrow([(lb.x1, b.cy), (b.x0, b.cy)])
    c.arrow([(lb.x1, drain.cy), (drain.x0, drain.cy)], color=blue, dash=True)
    c.text(620, drain.cy - 48, "GET", 16, color=blue, anchor="r")
    c.text(620, drain.cy - 27, "/ready", 16, color=blue, anchor="r")

    c.arrow([(820, inst[2].y1), (820, keys.y0)], color=PAL["amber"][0])
    c.text(808, 598, "sign, verify", 16, color=PAL["amber"][0], anchor="r")
    c.arrow([(1025, drain.y0), (1025, inst[2].y1)], dash=True)

    bus = 1100
    calls = [(store, 270, "every request"), (cfg, cfg.cy, "every 5 s"), (lease, lease.cy, "every cron tick"),
             (objs, objs.cy, "put, get"), (pubs, 850, "publish")]
    for b in inst:
        c.line([(b.x1, b.cy), (bus, b.cy)], violet)
    c.line([(bus, inst[0].cy), (bus, 850)], violet)
    for b, y, label in calls:
        c.arrow([(bus, y), (b.x0, y)], color=violet)
        c.text_c(1180, y - 16, label, 16, color=violet)
    c.arrow([(pubs.x0, 905), (1070, 905)], color=violet, dash=True)
    c.text_c(1170, 925, "deliver to all", 16, color=violet)

    zone(c, 20, 1015, 1780, 1290, "Where each piece of state went (4 instances, round robin; steps.json, step 0 against step 8)", "gray")
    c.arrow([(1520, 1015), (1520, 965)], dash=True)
    moves = [
        ("sessions", "session store or signed token", f"logged out {first['loggedOutOf8']}/8 -> {last['loggedOutOf8']}/8"),
        ("cart", "store, versioned, read-your-writes", f"checkout items {first['checkoutItemsOf8']}/8 -> {last['checkoutItemsOf8']}/8"),
        ("rate limit", "sliding window in the store", f"bot let through {first['botAllowedOf100']}/100 -> {last['botAllowedOf100']}/100"),
        ("uploads", "object storage", f"reads failed {first['uploadReadsFailedOf4']}/4 -> {last['uploadReadsFailedOf4']}/4"),
        ("cron", "leader lease + fencing token", f"runs for 10 ticks {first['cronRunsFor10Ticks']} -> {last['cronRunsFor10Ticks']}"),
        ("websocket fan-out", "pub/sub to every instance", f"notifications {first['notificationsOf16']}/16 -> {last['notificationsOf16']}/16"),
        ("price cache", "local, invalidated by pub/sub", f"stale prices {first['stalePriceOf4']}/4 -> {last['stalePriceOf4']}/4"),
        ("config", "config:shop key in the store", f"on old config {first['instancesOnOldConfigOf4']}/4 -> {last['instancesOnOldConfigOf4']}/4"),
    ]
    for i, (what, where, result) in enumerate(moves):
        x = 40 + (i % 2) * 880
        y = 1066 + (i // 2) * 54
        chip(c, x, y, what, "red", size=16, h=34, pad=10, bold=True)
        c.text(x + 210, y + 7, where, 16)
        chip(c, x + 530, y, result, "green", size=16, h=34, pad=10)
    legend(c, [("gray", "client, table"), ("blue", "balancer"), ("teal", "stateless instance"), ("purple", "shared state"),
               ("amber", "token option"), ("red", "was in the process"), ("green", "measured fix"), ("arrow", "request"),
               ("dash-blue", "health check"), ("arrow-purple", "use of shared state"), ("dash-purple", "pub/sub delivery"),
               ("arrow-amber", "token, no store hop"), ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
STEP_COLS = [
    ("loggedOutOf8", "logged out /8", 0),
    ("checkoutItemsOf8", "items /8", 8),
    ("botAllowedOf100", "bot /100", 20),
    ("uploadReadsFailedOf4", "upload fail /4", 0),
    ("cronRunsFor10Ticks", "cron /10", 10),
    ("notificationsOf16", "notify /16", 16),
    ("stalePriceOf4", "stale price /4", 0),
    ("instancesOnOldConfigOf4", "old config /4", 0),
]


def _steps_panel(c: Canvas) -> None:
    rows = _g("steps")["rows"]
    zone(c, 20, 130, 1170, 640, "1. Stateful to stateless, one step at a time (4 instances, round robin; steps.json)", "blue")
    x0, cw, y0, rh = 340, 101, 180, 44
    for j, (_, title, _) in enumerate(STEP_COLS):
        c.text(x0 + j * cw + cw / 2, y0, title, 13, bold=True, anchor="m")
    y = y0 + 30
    for r in rows:
        label = r["step"].replace(" (stateful)", ", stateful")
        c.text(40, y + 9, label, 14)
        for j, (k, _, good) in enumerate(STEP_COLS):
            ok = r[k] == good
            stroke, fill = PAL["green" if ok else "red"]
            c.rect(x0 + j * cw + 4, y, x0 + (j + 1) * cw - 4, y + rh - 8, 6, fill, stroke, 1.6)
            c.text(x0 + j * cw + cw / 2, y + 8, str(r[k]), 15, bold=not ok, anchor="m")
        y += rh
    z = _g("steps")
    _para(c, 40, y + 4, f"Each row keeps the changes above it. Zombie leader paused past its lease: tick 2 ran "
                        f"{z['leader']['withoutFencing']['runsOfTick2']} times without fencing, "
                        f"{z['leader']['withFencing']['runsOfTick2']} with it.", 1110, 14, step=20)


def _sessions_panel(c: Canvas) -> None:
    s = _g("sessions")
    zone(c, 1190, 130, 1780, 640, "2. Session store or signed token (sessions.json)", "purple")
    y = 175
    c.text(1210, y, "Added latency of GET /cart (store hop p50 / p99)", 15, bold=True)
    y += 30
    top = max(r["p99Ms"] for r in s["hops"]["cart"])
    for r in s["hops"]["cart"]:
        name = {"in-process memory (sticky)": "in memory", "session store": "store",
                "signed token, no deny list": "token"}[r["how"]]
        c.text(1210, y + 3, name, 14)
        _bar(c, 1310, y, 230 * r["p99Ms"] / top, 22, "purple", f"{r['hops']} hop{'' if r['hops'] == 1 else 's'}, {r['p50Ms']:g} / {r['p99Ms']:g} ms", 13)
        y += 32
    y += 6
    size = s["size"]["rows"]
    c.text(1210, y, "Cookie bytes on every request", 15, bold=True)
    y += 30
    for r in size:
        c.text(1210, y + 3, f"{r['cartItems']} items", 14)
        _bar(c, 1310, y, 230 * r["tokenCookie"] / size[-1]["tokenCookie"], 22, "amber", f"{_n(r['tokenCookie'])} B (id {r['sessionIdCookie']} B)", 13)
        y += 32
    y += 6
    rot = s["rotation"]
    c.text(1210, y, "Key rotation at 10 min", 15, bold=True)
    y += 26
    c.text(1210, y, f"old key retired at 15 min: {rot['retireTooEarly']['loggedOutEarly']} of "
                    f"{rot['retireTooEarly']['tokensIssued']} logged out", 14, color=QUIET)
    y += 22
    c.text(1210, y, f"retired one lifetime later: {rot['retireAfterOneLifetime']['loggedOutEarly']}", 14, color=QUIET)
    y += 30
    c.text(1210, y, "Logout, then replay the token", 15, bold=True)
    y += 26
    for r in s["revocation"]:
        c.text(1210, y, f"deny list {r['denyList']}: {r['acceptedRightAfterLogoutOf4']}/4 right after, "
                        f"{r['acceptedLater']}/{r['acceptedLaterOf']} later", 14, color=QUIET)
        y += 22


def _ryw_panel(c: Canvas) -> None:
    d = _g("consistency")
    zone(c, 20, 660, 890, 990, "3. Read-your-writes on a lagging replica (consistency.json)", "teal")
    rows = [r for r in d["rows"] if r["lagMs"] == "model"]
    y = 705
    c.text(40, y, "add an item, read the cart 2 ms later on another instance", 15, bold=True)
    y += 34
    for r in rows:
        c.text(40, y + 4, r["cartReads"], 15)
        kind = "red" if r["stalePct"] > 0 else "green"
        _bar(c, 200, y, 3.5 * r["stalePct"], 26, kind, f"{r['stalePct']:g}% stale", 14)
        _bar(c, 560, y, 1.9 * r["primaryPct"], 26, "teal", f"{r['primaryPct']:g}% primary", 14)
        y += 42
    f = d["failover"]
    y = _para(c, 40, y + 6, "The client sends the cart version it last wrote (X-Cart-Version or the cv cookie); a replica "
                            "that has not reached it is skipped for the primary, so only fresh writers pay the primary read.",
              830, 14, step=20)
    _para(c, 40, y + 6, f"Failover with {f['replicaLagMs']} ms of lag at {_n(f['cartAddsPerSec'])} cart adds/s ({_n(f['storeWritesPerSec'])} store writes/s): "
                        f"{f['lostWrites']} writes lost, {f['itemsLost']} of {_n(f['itemsAcked'])} acknowledged items gone "
                        "(async replication).", 830, 14, step=20)


def _shutdown_panel(c: Canvas) -> None:
    d = _g("shutdown")
    zone(c, 910, 660, 1780, 990, "4. One instance leaves a fleet of 4 under load (shutdown.json)", "green")
    y = 705
    seq = ["SIGTERM", "ready = false", "balancer out", "close listener", "drain", "exit 0"]
    x = 930
    for i, s in enumerate(seq):
        b = chip(c, x, y, s, "green", size=14, h=30, pad=8)
        if i < len(seq) - 1:
            c.arrow([(b.x1 + 2, y + 15), (b.x1 + 24, y + 15)])
        x = b.x1 + 26
    y += 52
    top = max(r["refused"] + r["cut"] for r in d["rows"]) or 1
    for r in d["rows"]:
        name = f"{r['mode']} {r['preStopMs'] // 1000:g} s" if r["mode"] == "graceful" else r["mode"]
        c.text(930, y + 4, name, 15)
        bad = r["refused"] + r["cut"]
        _bar(c, 1110, y, 330 * bad / top, 26, "red" if bad else "green",
             f"{r['refused']} refused, {r['cut']} cut, exit after {r['exitedAfterSec']:g} s", 14)
        y += 42
    left = d["rows"][0]["leftRotationAfterSec"]
    _para(c, 930, y + 6, f"The balancer takes {left:g} s to notice (2 failed checks, 2 s apart). The pre-stop wait "
                         "must cover that window, or requests still routed to the instance are refused.", 830, 14, step=20)


def algorithms() -> Canvas:
    c = Canvas(1080, "How the shop becomes stateless, and what each piece costs",
               "Worked examples on a virtual clock: every number below comes from the lesson's golden files.")
    _steps_panel(c)
    _sessions_panel(c)
    _ryw_panel(c)
    _shutdown_panel(c)
    legend(c, [("green", "correct / fixed"), ("red", "bug or loss"), ("purple", "store hop"), ("amber", "token bytes"),
               ("teal", "primary reads"), ("arrow", "next step")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
SHORT = {
    "stateful, round robin": "stateful, round robin",
    "stateful, sticky sessions": "stateful, sticky",
    "stateless, session store": "stateless, store",
    "stateless, session store, hard kill": "stateless, hard kill",
    "stateless, replica reads, no read-your-writes": "replica reads, no RYW",
    "stateless, signed tokens": "stateless, tokens",
}


def _load_panel(c: Canvas) -> None:
    sim = _g("load_test")
    w = sim["workload"]
    zone(c, 20, 130, 1170, 600, "1. Load test on a virtual clock: fleet 2 -> 8 -> 3 during traffic (load_test.json)", "blue")
    _para(c, 40, 170, f"{w['durationSec']} s of shoppers ({', '.join(str(p['usersPerSec']) for p in w['phases'])} per s), "
                      f"{len(w['steps'])} steps each, scale {', '.join(str(s['instances']) for s in w['scale'])} instances; "
                      f"a bot at {w['bot']['perSec']} req/s.", 1110, 14, step=20)
    cols = [("loggedOut", "logged out", 170), ("itemsLost", "items lost", 140), ("staleViewPct", "stale %", 110),
            ("bot", "bot req/s 2/8/3", 170), ("p99Ms", "p99 ms", 100), ("errorPct", "errors %", 100)]
    x0, y = 300, 220
    x = x0
    for _, t, wd in cols:
        c.text(x, y, t, 14, bold=True)
        x += wd
    y += 32
    for r in sim["results"]:
        c.text(40, y + 6, SHORT[r["config"]], 15)
        x = x0
        for k, _, wd in cols:
            v = "/".join(f"{b:g}" for b in r["botAllowedPerSec"]) if k == "bot" else r[k]
            bad = (k == "bot" and max(r["botAllowedPerSec"]) > 2.1) or (k != "bot" and k != "p99Ms" and v != 0)
            kind = "red" if bad else ("gray" if k == "p99Ms" else "green")
            stroke, fill = PAL[kind]
            c.rect(x - 6, y, x + wd - 14, y + 32, 6, fill, stroke, 1.4)
            c.text(x, y + 6, _n(v) if isinstance(v, (int, float)) else v, 15)
            x += wd
        y += 42
    _para(c, 40, y + 4, "Round robin with in-process sessions logs people out on half of all requests; sticky sessions hide it "
                        "until scale-in destroys the sessions; the stateless versions lose nothing and pay a store hop.",
          1110, 14, step=20)


def _deploy_panel(c: Canvas) -> None:
    d = _g("load_test")["deploy"]
    zone(c, 1190, 130, 1780, 600, f"2. Rolling deploy of {d['instances']} instances (load_test.json)", "green")
    y = 180
    top = max(r["errors"] + r["loggedOut"] for r in d["rows"]) or 1
    for r in d["rows"]:
        name = r["config"].replace("stateless, ", "").replace("stateful (sticky), graceful drain", "stateful, drained")
        c.text(1210, y, name, 15, bold=True)
        y += 26
        if r["errors"]:
            _bar(c, 1210, y, 300 * r["errors"] / top, 24, "red", f"{_n(r['errors'])} errors ({r['cut']} cut)", 14)
        elif r["loggedOut"]:
            _bar(c, 1210, y, 300 * r["loggedOut"] / top, 24, "red", f"{_n(r['loggedOut'])} logged out, {_n(r['itemsLost'])} items lost", 14)
        else:
            _bar(c, 1210, y, 0, 24, "green", "0 errors, nothing lost", 14)
        y += 32
        c.text(1210, y, f"deploy took {r['deploySec']:g} s, p99 {r['p99Ms']:g} ms", 14, color=QUIET)
        y += 30
    _para(c, 1210, y, "Draining makes the deploy slower and error free; it cannot save state that lives in the process.",
          550, 14, step=20)


def _store_panel(c: Canvas) -> None:
    s = _g("store_scaling")
    o = _g("load_test")["outage"]
    zone(c, 20, 620, 890, 1020, "3. The store: resharding, hot keys, outage", "purple")
    y = 665
    add = s["addOneShard"]
    c.text(40, y, "Add a 5th shard to 4: session keys that move", 15, bold=True)
    y += 30
    for name, r in (("hash ring", add["ring"]), ("hash mod N", add["modulo"])):
        c.text(40, y + 3, name, 14)
        _bar(c, 170, y, 3.2 * r["movedPct"], 22, "purple" if r["movedPct"] < 50 else "red", f"{r['movedPct']:g}%", 13)
        y += 30
    reb = {(r["router"], r["copy"]): r for r in s["rebalance"]}
    c.text(40, y, f"sessions still found without copying: ring {reb[('ring', False)]['sessionsFoundPct']:g}%, "
                  f"mod N {reb[('modulo', False)]['sessionsFoundPct']:g}%; with copy {reb[('ring', True)]['sessionsFoundPct']:g}%",
           14, color=QUIET)
    y += 34
    c.text(40, y, "Hot key: every request reads config:shop", 15, bold=True)
    y += 30
    for r in s["hotKeys"]:
        topk = r["top"][0]
        name = "no local cache" if r["config"] == "external-nocache" else "cached 5 s"
        c.text(40, y + 3, name, 14)
        _bar(c, 170, y, 120 * r["busiestShardOverMean"], 22, "red" if r["busiestShardOverMean"] > 1.5 else "green",
             f"busiest shard {r['busiestShardOverMean']:g}x mean; top key {topk['key']} {topk['sharePct']:g}%", 13)
        y += 30
    y += 8
    c.text(40, y, f"Store down for {o['downForSec']} s: ok % during it (login / browse / cart / checkout)", 15, bold=True)
    y += 30
    for r in o["rows"]:
        ok = r["okDuringOutagePct"]
        name = {"session store, no failover": "store", "signed tokens, no failover": "tokens",
                "session store, replica promoted after 2 s": "failover 2 s"}[r["config"]]
        c.text(40, y + 3, name, 14)
        _bar(c, 170, y, 3 * ok["login"], 22, "green" if ok["login"] > 50 else "red",
             f"{ok['login']:g} / {ok['browse']:g} / {ok['cart']:g} / {ok['checkout']:g}, errors {r['errorPct']:g}%", 13)
        y += 30


def _capacity_panel(c: Canvas) -> None:
    d = _g("capacity")
    zone(c, 910, 620, 1780, 1020, "4. Capacity plan (capacity.json)", "amber")
    a = d["assumptions"]
    _para(c, 930, 665, f"{_n(a['dailyActiveUsers'])} daily users, {a['requestsPerUserPerDay']} requests each, peak "
                       f"{a['peakFactor']}x, {a['cpuMsPerRequest']:g} ms CPU per request at {a['targetCpu'] * 100:g}%, "
                       f"{a['zones']} zones, {a['storeHopsPerRequest']:g} store hops per request.", 830, 14, step=20)
    cols = [("multiplier", "scale", 80), ("peakRps", "peak req/s", 140), ("instancesZoneSafe", "instances", 120),
            ("shards", "shards", 90), ("storeGB", "store GB", 110), ("broadcastDeliveriesPerSec", "broadcast/s", 160),
            ("targetedDeliveriesPerSec", "targeted/s", 120)]
    y = 730
    x = 930
    for _, t, wd in cols:
        c.text(x, y, t, 14, bold=True)
        x += wd
    y += 30
    for r in d["at"]:
        x = 930
        for k, _, wd in cols:
            v = f"{r[k]}x" if k == "multiplier" else _n(r[k])
            c.text(x, y, v, 14)
            x += wd
        y += 30
    _para(c, 930, y + 10, "Pub/sub broadcast to every instance grows with users times instances; from 10x on route each event "
                          "only to the instances that hold the user's sockets. The store needs shards long before the "
                          "instances need anything: they only add copies.", 830, 14, step=20)


def scaling() -> Canvas:
    c = Canvas(1110, "Running it at scale: scaling, deploys, the store and capacity",
               "Deterministic simulation on a virtual clock (make load-test); the real HTTP run is machine-dependent "
               "and only checked for correctness.")
    _load_panel(c)
    _deploy_panel(c)
    _store_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "correct / healthy"), ("red", "bug, loss or hot spot"), ("purple", "store"),
               ("amber", "capacity"), ("gray", "latency")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
