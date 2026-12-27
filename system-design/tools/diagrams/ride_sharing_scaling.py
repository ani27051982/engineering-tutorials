"""Third diagram for system-design/ride-sharing (Java 21): the Uber style system at scale.

scaling: (1) the location path: pings routed by geo cell to partition mailboxes that
         coalesce, a latest-location store with a TTL, and a hot cell split and
         rebalanced; (2) dispatch: greedy versus a batched optimal assignment on one
         street, and blind writes versus a conditional lease when two trips race for one
         driver; (3) durable trips: three ways to hand a completed trip to payments, each
         with a crash in the worst place; (4) surge in the stadium zone, raw versus
         smoothed; (5) ETA sources through a routing outage and a city's region failover;
         (6) the load-test table on a virtual clock.

Every position, count, ETA and number is read from ride-sharing/tests/regression/golden/
(location_ingest.json, dispatch.json, trip_durability.json, eta.json,
region_failover.json and load_test.json).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, chip, golden, legend, wrap, zone

PATTERN = "ride-sharing"

LIGHT = (203, 208, 216)


def lines(c, x, y, texts, size=16, step=25, color=QUIET, width=800):
    """Wrapped text lines; ``texts`` holds strings or (string, color, bold) tuples. Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def flow(c, x, y, items, gap=34):
    """A row of chips joined by arrows; returns the chips."""
    out = []
    for i, (s, kind) in enumerate(items):
        b = chip(c, x, y, s, kind, size=15, h=32, pad=10)
        if out:
            c.arrow([(out[-1].x1, out[-1].cy), (b.x0, b.cy)])
        out.append(b)
        x = b.x1 + gap
    return out


def bars(c, x0, y0, values, width, height, kind, label):
    """Vertical bars of one series, scaled to ``height`` for the largest value of the series."""
    top = max(values) or 1
    stroke, fill = PAL[kind]
    step = width / len(values)
    for i, v in enumerate(values):
        h = max(3, height * v / top)
        bx = x0 + i * step + 6
        c.rect(bx, y0 + height - h, bx + step - 12, y0 + height, 4, fill, stroke, 2)
        c.text_c(bx + (step - 12) / 2, y0 + height + 16, f"p{i}", 14, color=QUIET)
        c.text_c(bx + (step - 12) / 2, y0 + height - h - 14, f"{v:,}", 14, bold=True, color=stroke)
    c.text_c(x0 + width / 2, y0 + height + 42, label, 15, color=QUIET)


def location_path(c, ingest, load):
    zone(c, 20, 130, 890, 640, "1. Location path: ping, route by cell, coalesce, expire", "blue")
    w = load["workload"]
    flow(c, 46, 176, [(f"{w['drivers']:,} phones", "gray"), ("cell to partition", "blue"),
                      (f"{w['partitions']} mailboxes", "blue"), ("latest location, TTL 15 s", "teal"),
                      ("driver index", "purple")], gap=26)
    pings = ingest["pings"]
    kinds = {"QUEUED": "green", "COALESCED": "teal", "STALE": "amber", "SHED": "red"}
    c.text(46, 232, "One mailbox (capacity 2), before the drain:", 16, bold=True)
    for i, p in enumerate(pings):
        y = 262 + i * 36
        c.text(46, y + 6, f"{p['driver']} seq {p['seq']}", 15, bold=True)
        chip(c, 170, y, p["result"], kinds[p["result"]], size=14, h=28, pad=8)
        c.text(300, y + 6, p["note"], 15, color=QUIET)
    hot = ingest["hotCell"]
    c.text(560, 232, f"Hot cell {hot['split'][0]} split into 32:", 16, bold=True)
    bars(c, 548, 286, hot["pingsByPartitionBefore"], 150, 90, "red", "before")
    bars(c, 723, 286, hot["pingsByPartitionAfter"], 150, 90, "green", "after")
    ing = load["ingestion"]
    lines(c, 46, 462, [
        (f"{ing['pingsReceived']:,} pings in {w['durationSec']} s ({ing['pingsPerSec']:,.0f}/s); "
         f"{ing['coalesced']:,} coalesced, {ing['stale']:,} stale or duplicate dropped, {ing['shed']} shed.",
         QUIET, False),
        (f"Ping to index: p50 {ing['applyLagP50Ms']:.0f} ms, p99 {ing['applyLagP99Ms']:.0f} ms. After a 10 s stall "
         f"of one partition the oldest ping applied had waited {ing['applyLagMaxMs'] / 1000:.1f} s: one per driver, "
         f"no backlog.", QUIET, False),
        (f"Busiest partition {ing['busiestShareHashOnly'] * 100:.1f}% of pings by hash alone, "
         f"{ing['busiestShareAfterSplit'] * 100:.1f}% after splitting {len(ing['splitCells'])} hot cells and "
         f"moving {ing['movedCells']}.", PAL["green"][0], True),
        (f"{ing['expiredDrivers']} silent phones left the index by the TTL; a ping never waits for matching.",
         QUIET, False),
    ], width=820)


def street(c, x0, x1, y, positions, offers, kind, title):
    """Riders and drivers on one street (metres east) with the offers as arcs."""
    span = 2_500

    def px(m):
        return x0 + (x1 - x0) * m / span

    c.text(x0 - 20, y - 76, title, 16, bold=True, color=PAL[kind][0])
    c.line([(x0, y), (x1, y)], LIGHT, 4)
    for name, m in positions.items():
        rider = name.startswith("r")
        c.circle(px(m), y, 9, PAL["blue" if rider else "gray"][0])
        c.text_c(px(m), y + 22, name if rider else f"d{name[1]}", 14, bold=True, color=QUIET)
    for o in offers:
        a, b = px(positions[o["driver"]]), px(positions[o["trip"]])
        lift = 30 if abs(positions[o["driver"]] - positions[o["trip"]]) > 1_000 else 14
        c.arrow([(a, y - 12), ((a + b) / 2, y - 12 - lift), (b, y - 12)], color=PAL[kind][0], sw=2.5)


def dispatch(c, d):
    zone(c, 910, 130, 1780, 640, "2. Dispatch: one driver, one trip", "purple")
    s = d["street"]
    pos = {"r2": 0, "dA": 1_000, "r1": 1_500, "dB": 2_500}
    street(c, 960, 1350, 262, pos, s["greedy"], "red", f"Greedy, in arrival order: {s['greedyTotalSeconds']} s")
    street(c, 1390, 1740, 262, pos, s["batched"], "green",
           f"Batched optimum: {s['batchedTotalSeconds']} s")
    g = {o["trip"]: o for o in s["greedy"]}
    b = {o["trip"]: o for o in s["batched"]}
    lines(c, 940, 316, [
        f"Greedy gives r1 its nearest driver ({g['r1']['etaSeconds']} s) and leaves r2 a {g['r2']['etaSeconds']} s "
        f"pickup. The batch (Hungarian assignment) gives both {b['r1']['etaSeconds']} s.",
    ], width=820)
    c.text(940, 386, "Two trips race for d1 from a stale view:", 16, bold=True)
    for i, (key, label) in enumerate((("blindWrite", "blind write"), ("conditionalLease", "conditional lease"))):
        r = d["race"][key]
        y = 420 + i * 44
        c.text(940, y + 6, label, 16, bold=True)
        chip(c, 1110, y, "t1 told assigned" if r["t1ToldAssigned"] else "t1 refused", "blue", size=14, h=30)
        chip(c, 1270, y, "t2 told assigned" if r["t2ToldAssigned"] else "t2 refused",
             "red" if r["doubleAssignment"] else "gray", size=14, h=30)
        chip(c, 1430, y, "DOUBLE ASSIGNMENT" if r["doubleAssignment"] else "one trip, one driver",
             "red" if r["doubleAssignment"] else "green", size=14, h=30, bold=True)
    t = d["offerTimeout"]
    lines(c, 940, 526, [
        (f"Offer timeout: {t['firstOffer']['driver']} ignores the offer; after 10 s it goes to "
         f"{t['reofferAfter10s']['driver']} ({t['reofferAfter10s']['etaSeconds']} s). The late accept is "
         f"{'accepted' if t['lateAcceptOfFirst'] else 'refused'}: its fencing token is old.", QUIET, False),
        ("The lease is a conditional write (compare and set) in the assignment table, the one source of truth.",
         PAL["purple"][0], True),
    ], width=820)


def durability(c, dur):
    zone(c, 20, 660, 890, 1050, "3. Durable trips: completed trip to payment", "amber")
    flow(c, 46, 706, [("trip event", "gray"), ("one transaction: trip row + outbox row", "amber"),
                      ("relay", "teal"), ("payments (key)", "blue")], gap=28)
    rows = (("commitThenCall", "commit, then call"), ("callThenCommit", "call, then commit"),
            ("transactionalOutbox", "transactional outbox"))
    for i, (key, label) in enumerate(rows):
        r = dur[key]
        y = 770 + i * 64
        n = r["timesCharged"]
        kind = "green" if n == 1 else "red"
        c.text(46, y + 6, label, 16, bold=True)
        chip(c, 260, y, f"charged {n}x", kind, size=15, h=30, bold=True)
        crash = r["crash"].replace("simulated crash ", "")
        c.text(400, y + 6, f"crash {crash}", 15, color=QUIET)
        c.text(400, y + 30, f"redelivery: {r['redeliveredCompletion'].lower()}, provider called "
                            f"{r['providerRequests']}x", 14, color=QUIET)
    lines(c, 46, 970, [
        ("Events carry ids (a redelivery is a no-op); the outbox row holds the payment key, so a relay that "
         "crashes after charging sends the same key again and the provider charges once.", PAL["green"][0], False),
    ], width=820)


def surge(c, load):
    s = load["surge"]
    zone(c, 910, 660, 1780, 1050, f"4. Surge in the stadium zone {s['cell']}, every 5 s", "red")
    x0, x1, y0, y1 = 980, 1740, 720, 940
    secs = s["seconds"]
    top = 300

    def px(t):
        return x0 + (x1 - x0) * (t - secs[0]) / (secs[-1] - secs[0])

    def py(v):
        return y1 - (y1 - y0) * (v - 100) / (top - 100)

    for v in (100, 200, 300):
        c.line([(x0, py(v)), (x1, py(v))], LIGHT, 1)
        c.text(x0 - 10, py(v) - 9, f"{v / 100:.1f}x", 14, color=QUIET, anchor="r")
    w = load["workload"]
    c.rect(px(w["spikeStartSec"]), y0 - 6, px(w["spikeEndSec"]), y1, 0, (254, 242, 242))
    c.text_c((px(w["spikeStartSec"]) + px(w["spikeEndSec"])) / 2, y0 - 16, "stadium spike", 14, color=QUIET)
    c.line([(px(t), py(v)) for t, v in zip(secs, s["raw"])], PAL["red"][0], 2)
    c.line([(px(t), py(v)) for t, v in zip(secs, s["smoothed"])], PAL["green"][0], 4)
    for t in range(0, secs[-1] + 1, 120):
        c.text_c(px(t) + (14 if t == 0 else 0), y1 + 18, f"{t} s", 14, color=QUIET)
    lines(c, 940, 976, [
        (f"Raw (red): {s['rawChanges']} price changes, {s['rawReversals']} reversals. Smoothed (green, EWMA + "
         f"band + 30 s hold): {s['smoothedChanges']} changes, {s['smoothedReversals']} reversal.", QUIET, False),
    ], width=820)


def eta_regions(c, eta, reg):
    zone(c, 20, 1070, 890, 1420, "5a. ETA through a routing outage", "teal")
    kinds = {"ROUTED": "green", "CACHED": "teal", "STALE_CACHE": "amber", "FALLBACK": "red"}
    for i, st in enumerate(eta["steps"]):
        y = 1112 + i * 38
        c.text(46, y + 6, f"t={st['atSecond']} s", 15, color=QUIET)
        chip(c, 130, y, st["source"].replace("_", " ").lower(), kinds[st["source"]], size=14, h=30)
        c.text(290, y + 6, f"{st['seconds']} s", 15, bold=True)
        c.text(360, y + 6, st["note"], 15, color=QUIET)
    c.text(46, 1112 + len(eta["steps"]) * 38 + 4,
           f"{eta['routerCalls']} router calls, breaker opened {eta['breakerOpens']}x; the fallback is straight "
           f"line x 1.4 at 30 km/h.", 15, color=QUIET)

    zone(c, 910, 1070, 1780, 1420, "5b. A city lives in one region; failover", "purple")
    before, after = reg["before"], reg["after"]
    a = chip(c, 940, 1116, f"{before['home']} (home, epoch {before['epoch']})", "blue", size=15)
    b = chip(c, 1360, 1116, f"{before['standby']} (standby)", "gray", size=15)
    c.arrow([(a.x1, a.cy), (b.x0, b.cy)], label=f"async, {reg['replicationLagWrites']} behind", label_size=14)
    a2 = chip(c, 940, 1212, f"{before['home']}: fenced", "red", size=15)
    b2 = chip(c, 1360, 1212, f"{after['home']} (home, epoch {after['epoch']})", "green", size=15, bold=True)
    c.arrow([(1020, a.y1), (1020, a2.y0)], dash=True)
    c.text(1034, 1172, f"back with epoch {before['epoch']}", 15, color=QUIET)
    c.arrow([(1440, b.y1), (1440, b2.y0)], dash=True)
    c.text(1454, 1172, "takes over", 15, color=QUIET)
    lost = ", ".join(f"{w['tripId']} {w['status'].lower()}" for w in reg["lostOnFailover"])
    lines(c, 940, 1268, [
        (f"Lost on failover (the RPO): {lost}. The phones re-send them and the new home accepts them under "
         f"epoch {after['epoch']}.", QUIET, False),
        ("The old home comes back with epoch 1 and every write is refused: no split brain.",
         PAL["green"][0], True),
        (f"Cities in {after['home']} now: {', '.join(reg['citiesInEuWest'])}.", QUIET, False),
    ], width=820)


def load_table(c, load):
    w = load["workload"]
    zone(c, 20, 1440, 1780, 1770,
         f"6. Load test on a virtual clock: {w['drivers']:,} drivers, {w['durationSec']} s, rush hour "
         f"{w['baseRatePerSec']:.0f} requests/s, stadium spike +{w['spikeRatePerSec']:.0f}/s", "teal")
    cols = [(50, "dispatch"), (400, "matched"), (510, "mean"), (600, "p50"), (680, "p95"), (760, "p99"),
            (850, "wait p95"), (960, "conflicts"), (1080, "double")]
    for x, h in cols:
        c.text(x, 1484, h, 17, bold=True, color=PAL["teal"][0])
    c.text(1200, 1484, "pickup ETA: mean bar, p95 tick (s)", 17, bold=True, color=PAL["teal"][0])
    top = max(r["pickupP95Sec"] for r in load["results"])
    for i, r in enumerate(load["results"]):
        y = 1526 + i * 46
        cells = [r["config"], f"{r['matchRate'] * 100:.2f}%", f"{r['pickupMeanSec']:.0f} s",
                 f"{r['pickupP50Sec']:.0f} s", f"{r['pickupP95Sec']:.0f} s", f"{r['pickupP99Sec']:.0f} s",
                 f"{r['waitP95Sec']:.1f} s", f"{r['leaseConflicts']:,}", f"{r['doubleAssignments']}"]
        for (x, _), v in zip(cols, cells):
            bad = x == 1080 and r["doubleAssignments"] > 0
            c.text(x, y, v, 16, bold=(x == 50 or bad), color=PAL["red"][0] if bad else (31, 41, 55))
        bx0, bx1 = 1210, 1730
        kind = "red" if r["doubleAssignments"] else "green" if "batched" in r["config"] else "blue"
        stroke, fill = PAL[kind]
        c.rect(bx0, y, bx0 + (bx1 - bx0) * r["pickupMeanSec"] / top, y + 22, 5, fill, stroke, 2)
        px = bx0 + (bx1 - bx0) * r["pickupP95Sec"] / top
        c.line([(px, y - 4), (px, y + 26)], stroke, 4)
    blind, greedy, b2, b5 = load["results"]
    lines(c, 50, 1714, [
        (f"Blind writes look fast because {blind['doubleAssignments']} times a busy driver was promised to a second "
         f"rider. With leases: greedy {greedy['pickupMeanSec']:.0f} s mean pickup, batched "
         f"{b2['pickupMeanSec']:.0f} s (2 s window) and {b5['pickupMeanSec']:.0f} s (5 s), at the cost of a longer "
         f"median wait for a driver ({greedy['waitP50Sec']} s greedy, {b2['waitP50Sec']} s and {b5['waitP50Sec']} s batched).",
         QUIET, False),
    ], width=1700)


def scaling() -> Canvas:
    ingest = golden(PATTERN, "location_ingest.json")
    d = golden(PATTERN, "dispatch.json")
    dur = golden(PATTERN, "trip_durability.json")
    eta = golden(PATTERN, "eta.json")
    reg = golden(PATTERN, "region_failover.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1886, "Ride sharing at scale (an Uber style system): pings, dispatch, trips, surge, regions",
               "ride-sharing/ (Java 21). Positions, counts, ETAs and numbers are read from "
               "tests/regression/golden/.")
    location_path(c, ingest, load)
    dispatch(c, d)
    durability(c, dur)
    surge(c, load)
    eta_regions(c, eta, reg)
    load_table(c, load)
    legend(c, [("green", "correct or improved"), ("teal", "cached or coalesced"), ("amber", "stale but served"),
               ("red", "lost, doubled or raw"), ("purple", "source of truth"), ("gray", "outside the system, driver or idle"),
               ("blue", "system part, rider or baseline"), ("arrow", "next step"), ("dash", "after the failover"),
               ("arrow-red", "greedy offer"), ("arrow-green", "batched offer")])
    return c


DIAGRAMS = {"scaling": scaling}
