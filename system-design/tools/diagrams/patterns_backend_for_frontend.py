"""Diagrams of system-design/patterns/backend-for-frontend (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
patterns/backend-for-frontend/tests/regression/golden/*.json, so the images
show what the lesson code produced: response sizes per client, deadlines and
partial responses, coalescing and batching, read-your-writes, the logic
duplication trap, instance failover, hot keys, concurrency limits, the
virtual-clock load test and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "patterns/backend-for-frontend"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _kb(b):
    return f"{b / 1000:.1f} KB"


def _status_kind(status):
    return "green" if status < 300 else "red"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    s = {(r["client"], r["screen"]): r for r in _g("shaping")["rows"]}
    c = Canvas(1060, "Backend for Frontend: one API per client experience",
               "patterns/backend-for-frontend/ (Node.js 22, standard library). Each BFF is owned by its client "
               "team, stateless, and shapes the same four services for its own screens.")
    zone(c, 20, 130, 330, 960, "Clients", "gray")
    app = box(c, 40, 180, 310, 300, "Phone app (v2)", ["120 ms RTT, 4 Mbit/s", "few round trips, small JSON"],
              "gray", title_size=20, line_size=15)
    old = box(c, 40, 360, 310, 460, "Old app builds (v1)", ["still installed,", "need the old shape"],
              "gray", title_size=20, line_size=15)
    web = box(c, 40, 560, 310, 680, "Browser (web app)", ["40 ms RTT, 50 Mbit/s", "rich pages, SEO"],
              "gray", title_size=20, line_size=15)
    box(c, 40, 790, 310, 930, "What each gets", [f"phone home {_kb(s[('mobile BFF v2', 'home')]['bytes'])}",
                                                 f"web home {_kb(s[('web BFF', 'home')]['bytes'])}",
                                                 f"gateway home {_kb(s[('generic gateway', 'home')]['bytes'])}",
                                                 "one round trip each"], "gray", title_size=18, line_size=15)

    zone(c, 370, 130, 1300, 520, "Mobile BFF (mobile team owns it, deploys it, pages for it)", "blue")
    mb = box(c, 395, 175, 830, 330, "Routes", ["GET /mobile/v2/home?cursor= (10 cards, 6 fields)",
                                              "GET /mobile/v2/products/:id (one 750 px image)",
                                              "GET /mobile/v1/... kept for old builds",
                                              "budget 800 ms, ETag and 304"], "blue", title_size=19, line_size=15)
    zone(c, 370, 560, 1300, 960, "Web BFF (web team owns it)", "teal")
    wb = box(c, 395, 605, 830, 760, "Routes", ["GET /web/products?page= (24 cards, totals)",
                                              "GET /web/products/:id (gallery, 5 reviews)",
                                              "POST /web/products/:id/reviews",
                                              "budget 1000 ms, X-Consistency-Token"], "teal", title_size=19,
             line_size=15)
    pipe = ["per-request cache", "shared TTL cache", "singleflight", "DataLoader batch",
            "deadline + budget", "bulkhead + breaker", "retry budget", "contract check"]
    for zy, kind in ((175, "blue"), (605, "teal")):
        c.text(860, zy, "ServiceClient per downstream:", 15, bold=True, color=QUIET)
        for i, p in enumerate(pipe):
            chip(c, 860 + (i % 2) * 215, zy + 30 + (i // 2) * 36, p, kind, size=14, h=29, pad=8)
    for y0, kind in ((360, "blue"), (790, "teal")):
        box(c, 395, y0, 1275, y0 + 130, "Sections of a screen",
            ["critical: product, price (failure = 504 / 502 at the deadline)",
             "optional: rating, similar, for you (dropped and listed in \"partial\")",
             "same code for both; what is critical is each team's choice"], kind, title_size=18, line_size=15)

    lib = box(c, 1340, 150, 1780, 270, "Shared library", ["shared/display.js 1.5.0: money,", "discount rule, cursors"],
              "purple", title_size=19, line_size=15)
    zone(c, 1340, 300, 1780, 960, "Downstream services (fakes)", "gray")
    svc = []
    for i, (name, note, kind) in enumerate([("catalog", "list, batch get by ids", "blue"),
                                            ("pricing", "batch get, set (versions)", "blue"),
                                            ("reviews", "summaries, list, add", "blue"),
                                            ("recommendations", "for user, similar (slow tail)", "amber")]):
        y0 = 350 + i * 150
        svc.append(box(c, 1380, y0, 1740, y0 + 110, name, [note], kind, title_size=19, line_size=15))

    c.arrow([(app.x1, app.cy), (mb.x0, app.cy)], "1 call", at=(352, 222))
    c.arrow([(old.x1, old.cy), (352, old.cy), (352, 300), (mb.x0, 300)])
    c.arrow([(web.x1, web.cy), (wb.x0, web.cy)], "1 call", at=(352, 650))
    for b in svc:
        c.arrow([(1300, b.cy), (b.x0, b.cy)])
    c.arrow([(1300, 260), (1320, 260), (1320, 210), (lib.x0, 210)], dash=True)
    legend(c, [("blue", "mobile BFF"), ("teal", "web BFF"), ("purple", "shared library"),
               ("amber", "optional, slow service"), ("arrow", "request"), ("dash", "imports")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _shaping_panel(c: Canvas) -> None:
    rows = [r for r in _g("shaping")["rows"] if r["screen"] == "home"]
    zone(c, 20, 130, 890, 560, "1. Shaping: home screen bytes and round trips (shaping.json)", "blue")
    top = max(r["bytes"] for r in rows)
    y = 180
    for r in rows:
        kind = {"generic gateway": "gray", "mobile app, no BFF": "red"}.get(r["client"], "blue")
        c.text(40, y + 4, r["client"], 15, bold=True)
        _bar(c, 250, y, 380 * r["bytes"] / top, 26, kind,
             f"{_kb(r['bytes'])}, {r['roundTrips']} RT, {r['items']} x {r['fieldsPerCard']} fields", 14)
        y += 50
    _para(c, 40, y + 14, "Each BFF picks fields, image sizes and page size for its screen; the gateway sends the union "
                         "of every field to everyone; the app without a BFF pays six round trips on a 120 ms link.",
          830, 15, step=21)


def _deadline_panel(c: Canvas) -> None:
    d = _g("deadlines")
    zone(c, 910, 130, 1780, 560, "2. Deadlines and partial responses (deadlines.json)", "purple")
    cases = ["recommendations 600 ms", "catalog 900 ms (critical)"]
    y = 175
    for case in cases:
        c.text(930, y, case, 16, bold=True)
        y += 32
        for r in [x for x in d["results"] if x["case"] == case]:
            c.text(930, y + 4, r["client"], 14)
            ok = r["status"] < 300
            kind = "amber" if ok and r["partial"] else ("red" if not ok else ("gray" if r["client"] == "generic gateway" else "green"))
            note = f"{r['status']} at {r['ms']:g} ms" + (f", partial: {', '.join(r['partial'])}" if r["partial"] else "")
            _bar(c, 1080, y, 420 * min(r["ms"], 1000) / 1000, 24, kind, note, 14)
            y += 38
        y += 12
    _para(c, 930, y, f"Budgets: mobile {d['budgets']['mobile']} ms, web {d['budgets']['web']} ms, gateway "
                     f"{d['budgets']['gatewayPerCall']} ms per call. A slow optional call is cut at its own deadline; "
                     "a slow critical one fails fast instead of holding the screen.", 830, 15, step=21)


def _coalescing_panel(c: Canvas) -> None:
    g = _g("coalescing_batching")
    zone(c, 20, 590, 890, 1080, "3. Fewer downstream calls (coalescing_batching.json)", "green")
    st, nb = g["stampede"], g["nPlusOne"]
    items = [("20 identical screens at once", st["without coalescing"]["downstreamCalls"],
              st["with coalescing"]["downstreamCalls"], "singleflight"),
             (f"one web product page, {nb['DataLoader batching']['keys']} keys",
              nb["one call per key (N+1)"]["downstreamCalls"], nb["DataLoader batching"]["downstreamCalls"],
              "DataLoader")]
    y = 635
    top = max(i[1] for i in items)
    for label, before, after, how in items:
        c.text(40, y, label, 16, bold=True)
        _bar(c, 40, y + 30, 520 * before / top, 24, "red", f"{before} calls without")
        _bar(c, 40, y + 62, 520 * after / top, 24, "green", f"{after} calls with {how}")
        y += 120
    c.text(40, y, "Shared TTL cache, same page again:", 16, bold=True)
    y += 32
    for row in g["sharedCache"]:
        chip(c, 40 + g["sharedCache"].index(row) * 270, y, f"at {row['atMs']} ms: {row['downstreamCalls']} calls",
             "green" if row["downstreamCalls"] == 0 else "gray", size=14, h=30, pad=8)
    _para(c, 40, y + 48, "The shared cache answers a repeat within its TTL (price 1 s, catalog 5 s); after 11 s every key is "
                         "fetched again. " f"Per-request cache: {g['perRequestCache']['asked']} asks for "
                         f"{g['perRequestCache']['distinct']} keys in one screen, {g['perRequestCache']['batchCalls']} "
                         "batch call. Batch answers are mapped by id, never by position.", 830, 15, step=21)


def _consistency_panel(c: Canvas) -> None:
    cs, own = _g("consistency"), _g("ownership")
    zone(c, 910, 590, 1780, 1080, "4. Read-your-writes and the duplication trap", "amber")
    steps = cs["reviews"]
    picks = [(steps[0], "A and B both cache the page", steps[0]["b"]["reviews"]),
             (steps[3], "posted via A, read on B, no token", steps[3]["b"]["reviews"]),
             (steps[4], "read on B with X-Consistency-Token", steps[4]["b"]["reviews"])]
    y = 635
    c.text(930, y, "review count shown (consistency.json)", 16, bold=True)
    y += 34
    for i, (_, label, n) in enumerate(picks):
        stale = i == 1
        c.text(930, y + 4, label, 14)
        chip(c, 1290, y, f"{n} reviews" + (" (stale)" if stale else ""), "red" if stale else "green", size=14,
             h=28, pad=8)
        y += 38
    t = cs["priceTimeline"]
    c.text(930, y + 6, f"price TTL {cs['priceTtlMs']} ms: " + ", ".join(f"{p['atMs']} ms {p['shown']}" for p in t),
           14, color=QUIET)
    y += 50
    d = own["duplication"]
    c.text(930, y, f"discount rule, {d['discounted']} discounted products (ownership.json)", 16, bold=True)
    y += 32
    for o in d["options"]:
        kind = "red" if o["disagreeing"] else "green"
        chip(c, 930, y, f"{o['disagreeing']} differ", kind, size=14, h=28, pad=8)
        c.text(1060, y + 4, f"{o['option']}, {o['deploysPerRuleChange']} deploy(s)", 14, color=QUIET)
        y += 36


def algorithms() -> Canvas:
    c = Canvas(1170, "How the BFFs build a screen",
               "Shape per client, cut slow optional calls, share identical calls, batch keys, and keep a user's "
               "own writes visible across stateless instances.")
    _shaping_panel(c)
    _deadline_panel(c)
    _coalescing_panel(c)
    _consistency_panel(c)
    legend(c, [("blue", "BFF"), ("green", "good outcome"), ("amber", "partial / bounded stale"),
               ("red", "error, stale or wasted calls"), ("gray", "gateway / baseline")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _instances_panel(c: Canvas) -> None:
    s = _g("scaling")
    inst = s["instances"]
    zone(c, 20, 130, 590, 560, "1. Stateless instances (scaling.json)", "blue")
    y = 175
    top = max(m["served"] for m in inst["members"])
    for m in inst["members"]:
        c.text(40, y + 3, m["id"], 15, bold=True)
        _bar(c, 90, y, 300 * m["served"] / top, 24, "blue" if m["up"] else "red",
             f"{m['served']} screens" + ("" if m["up"] else " (crashed)"), 14)
        y += 40
    y = _para(c, 40, y + 10, f"Least outstanding requests. {inst['crashAt']}: one instance dies; "
                             f"{inst['results']['retriedOnAnotherInstance']} in-flight GET retried on another. "
                             f"{inst['addedAt']}: a new instance takes traffic at once. "
                             f"{inst['results']['ok']} ok, {inst['results']['failed']} failed.", 530, 15, step=21)


def _cache_panel(c: Canvas) -> None:
    s = _g("scaling")
    ring, hot = s["cacheRing"], s["hotKeys"]
    zone(c, 610, 130, 1190, 560, "2. Shared cache shards and hot keys", "green")
    c.text(630, 175, f"{ring['keys']} keys, {ring['shardsBefore']} to {ring['shardsAfter']} shards: keys that move",
           15, bold=True)
    _bar(c, 630, 210, 4 * ring["movedPct"], 24, "green", f"consistent hashing {ring['movedPct']}%")
    _bar(c, 630, 244, 4 * ring["moduloMovedPct"], 24, "red", f"hash mod N {ring['moduloMovedPct']}%")
    c.text(630, 300, f"{hot['readsPerSecond']} reads/s, Zipf {hot['zipfS']}, hottest {hot['hottest']['key']} "
                     f"= {hot['hottest']['sharePct']}%", 15, bold=True)
    w, n = hot["withoutNearCache"], hot["withNearCache"]
    top = w["busiestShard"]
    _bar(c, 630, 335, 330 * w["busiestShard"] / top, 24, "red", f"busiest shard {w['busiestShard']}/s")
    _bar(c, 630, 369, 330 * n["busiestShard"] / top, 24, "green", f"with near cache {n['busiestShard']}/s")
    _para(c, 630, 415, f"{hot['detected']} hot keys detected; each of {hot['instances']} BFF instances keeps them in "
                       f"a near cache, so {n['servedFromNearCache']} reads/s never reach a shard.", 540, 15, step=21)


def _limit_panel(c: Canvas) -> None:
    rows = _g("scaling")["concurrencyLimit"]
    zone(c, 1210, 130, 1780, 560, "3. Protecting a slow downstream", "amber")
    y = 175
    for r in rows:
        c.text(1230, y, r["config"], 16, bold=True)
        y += 30
        for label, v, top, unit in [("screens partial", r["partialPct"], 100, "%"),
                                    ("recs queue peak", r["recsPeakQueue"], 120, ""),
                                    ("recs busy until", r["recsBusyUntilMs"], 2600, " ms")]:
            c.text(1230, y + 3, label, 14)
            _bar(c, 1380, y, 200 * v / top, 22, "amber" if r is rows[0] else "green", f"{v}{unit}", 14)
            y += 32
        y += 14
    _para(c, 1230, y, "A concurrency limit refuses fast instead of queueing: fewer screens lose the optional "
                      "section, and the service recovers sooner.", 530, 15, step=21)


def _load_panel(c: Canvas) -> None:
    lt = _g("load_test")
    zone(c, 20, 590, 1190, 1060, "4. Load test on a virtual clock (load_test.json)", "purple")
    w = lt["workload"]
    c.text(40, 630, f"{w['screens']} screens in {w['durationSec']} s; recommendations: "
                    f"{round(w['services']['recommendations']['slowShare'] * 100)}% of calls 300 to 2500 ms slower",
           15, color=QUIET)
    heads = [(40, "config"), (180, "client"), (290, "RT/screen"), (410, "bytes"), (510, "p50 ms"),
             (610, "p99 ms"), (720, "calls/screen"), (860, "partial %"), (970, "errors %")]
    y = 668
    for x, h in heads:
        c.text(x, y, h, 15, bold=True)
    for r in lt["results"]:
        y += 40
        kind = "green" if r["config"] == "bff" else ("gray" if r["config"] != "direct" else "red")
        chip(c, 40, y - 4, r["config"], kind, size=14, h=28, pad=8)
        vals = [r["client"], f"{r['roundTripsPerScreen']:g}", str(r["bytesPerScreen"]), f"{r['p50Ms']:g}",
                f"{r['p99Ms']:g}", f"{r['downstreamCallsPerScreen']:g}", f"{r['partialPct']:g}", f"{r['errorPct']:g}"]
        for (x, _), v in zip(heads[1:], vals):
            c.text(x, y, v, 15)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    zone(c, 1210, 590, 1780, 1060, "5. Capacity (capacity.json)", "teal")
    a = cap["assumptions"]
    y = _para(c, 1230, 630, f"{a['dailyUsers'] // 1_000_000}M daily users, {round(a['mobileShare'] * 100)}% mobile, "
                            f"peak x{a['peakFactor']}, {a['cpuMsPerScreen']['mobile']} / {a['cpuMsPerScreen']['web']} "
                            f"ms CPU per mobile / web screen, {round(a['targetUtilisation'] * 100)}% target CPU.",
              530, 15, step=21)
    y += 10
    for row in cap["at"]:
        c.text(1230, y, f"{row['multiplier']}x: {row['screensPerSecPeak']:,} screens/s at peak", 15, bold=True)
        c.text(1230, y + 26, f"{row['instances']['mobile']} mobile + {row['instances']['web']} web instances, "
                             f"{row['downstreamCallsPerSecPeak']['bffFull']:,} calls/s", 14, color=QUIET)
        c.text(1230, y + 50, f"egress {row['egressMBpsPeak']['bff']:,} MB/s (gateway shape "
                             f"{row['egressMBpsPeak']['generic']:,})", 14, color=QUIET)
        y += 92


def scaling() -> Canvas:
    c = Canvas(1150, "Running the BFFs at scale",
               "Stateless instances, sharded shared caches with near caches for hot keys, concurrency limits "
               "per downstream, and the numbers that size the fleet.")
    _instances_panel(c)
    _cache_panel(c)
    _limit_panel(c)
    _load_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "BFF / good outcome"), ("amber", "unprotected"), ("red", "failure or baseline cost"),
               ("gray", "gateway / naive"), ("blue", "instance")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
