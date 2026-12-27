"""Diagrams of system-design/full-systems/parking-lot (Java 21).

architecture: gates, pay stations, sensors and the driver app; the site service per site (one
              partition owns a site) with its idempotency store, allocator, ticket state machine,
              pricing pipeline, payments, reservations and sensor debounce over the spot table;
              the event bus feeding floor boards and the central search index; the payment
              provider; the offline gate with its lease and journal; metrics and logs.
algorithms:   (1) two gates and one free bay: check-then-set, compare-and-set, per-floor lock;
              (2) the ticket state machine and two gates exiting one ticket; (3) the pricing rule
              pipeline on nine stays; (4) the booking burst: latency and conflicts per allocator.
scaling:      (1) the morning-rush load test per configuration; (2) partitioning 500 sites,
              adding a partition and the airport hot spot; (3) stale search counts and the
              fixes; (4) failures: payment outage HOLD against DEFER, sensors, offline gate.

Every number drawn is read from full-systems/parking-lot/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "full-systems/parking-lot"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _money(minor):
    return f"{minor / 100:,.2f}"


def _num(n):
    return f"{n:,}"


def _hbar(c, x, y, w, frac, kind, h=22):
    """A horizontal bar of ``frac`` (0..1) of ``w`` on a light track."""
    c.rect(x, y, x + w, y + h, 5, (241, 245, 249))
    if frac > 0:
        c.rect(x, y, x + max(4, w * min(frac, 1.0)), y + h, 5, PAL[kind][0])


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    search = golden(PATTERN, "multi_site_search.json")
    c = Canvas(1530, "Smart parking: many sites, many gates, one spot per car, one charge per exit",
               "full-systems/parking-lot/ (Java 21). One partition owns each site; gates call it with idempotency "
               "keys; drivers search a central index that lags.")

    # clients
    zone(c, 70, 130, 605, 280, "Gates", "gray", size=18)
    eg = box(c, 90, 166, 330, 266, "Entry lanes", ["plate camera, ticket,", "a key per car"],
             "gray", title_size=19, line_size=17)
    xg = box(c, 350, 166, 585, 266, "Exit lanes", ["ticket or plate, card", "reader, barrier"], "gray",
             title_size=19, line_size=17)
    ps = box(c, 645, 166, 965, 266, "Pay stations", ["pay early, 15 min", "to walk to the car"], "gray",
             title_size=19, line_size=17)
    sn = box(c, 1005, 166, 1325, 266, "Bay sensors", ["one reading per", "bay every 30 s"], "gray",
             title_size=19, line_size=17)
    app = box(c, 1440, 166, 1770, 266, "Driver app", ["search nearby, book", "a bay type"], "gray",
              title_size=19, line_size=17)

    zone(c, 70, 325, 1370, 1050, "", "blue")
    c.text(490, 336, "Site service (per partition)", 19, bold=True, color=PAL["blue"][0])
    api = box(c, 95, 372, 1345, 457, "HTTP API and idempotency store", [
        "entries, exits and payments carry an Idempotency-Key; a resend gets the stored answer"],
        "blue", title_size=20, line_size=17)
    for x, b in ((270, eg), (xg.cx, xg), (ps.cx, ps), (sn.cx, sn)):
        c.arrow([(x, b.y1), (x, api.y0)])
    c.arrow([(1500, app.y1), (1500, 392), (api.x1, 392)])
    c.text(1490, 366, "book", 17, color=QUIET, anchor="r")

    sd = box(c, 95, 505, 310, 675, "Sensor debounce", ["3 readings in a row;", "a ticket outranks", "a sensor: alert,",
                                                       "never free"], "purple", title_size=19, line_size=17)
    rs = box(c, 335, 505, 555, 675, "Reservations", ["quota 30% per type;", "hold 15 min before,", "release 15 min after",
                                                     "(no-show)"], "purple", title_size=19, line_size=17)
    al = box(c, 580, 505, 800, 675, "Allocator", ["strategy: nearest,", "fill-floor, ev-first,", "spread; commit: CAS",
                                                  "on (state, version)"], "teal", title_size=19, line_size=17)
    tk = box(c, 825, 505, 1065, 675, "Ticket state machine", ["ISSUED, PAYING, PAID,", "LOST, EXITED;",
                                                              "one CAS per transition,", "one exit per ticket"],
             "amber", title_size=18, line_size=17)
    pr = box(c, 1125, 505, 1345, 675, "Pricing pipeline", ["grace, tiers, daily", "cap, night, lost, EV", "kWh, surge locked",
                                                           "at entry"], "amber", title_size=19, line_size=17)
    for b in (sd, rs, al, tk):
        c.arrow([(b.cx, api.y1), (b.cx, b.y0)])
    c.arrow([(tk.x1, tk.cy), (pr.x0, pr.cy)])
    st = box(c, 95, 745, 1000, 845, "Spot table", ["slot = (state, holder, version)", "per bay, per floor"],
             "teal", title_size=20, line_size=17)
    for b, s in ((sd, "block, unblock"), (rs, "hold"), (al, "claim")):
        c.arrow([(b.cx, b.y1), (b.cx, st.y0)])
        c.text(b.cx + 12, 698, s, 17, color=QUIET)
    c.arrow([(880, tk.y1), (880, st.y0)])
    c.text(868, 698, "exit frees", 17, color=QUIET, anchor="r")
    pay = box(c, 1105, 745, 1345, 915, "Payments", ["provider key = ticket id", "+ payment number;",
                                                    "3 tries, full jitter;", "outage: HOLD or DEFER"],
              "red", title_size=19, line_size=17)
    c.arrow([(1030, tk.y1), (1030, 710), (pay.cx, 710), (pay.cx, pay.y0)])
    c.text(1042, 681, "amount due", 17, color=QUIET)
    bd = box(c, 95, 925, 480, 1025, "Floor boards", ["apply a count only", "if its seq is newer"], "green",
             title_size=20, line_size=17)
    ev = box(c, 600, 925, 1000, 1025, "Event bus", ["free count per floor", "and type, with seq"], "green",
             title_size=20, line_size=17)
    c.arrow([(ev.cx, st.y1), (ev.cx, ev.y0)])
    c.text(ev.cx + 12, 872, "every bay change", 17, color=QUIET)
    c.arrow([(ev.x0, ev.cy), (bd.x1, ev.cy)])

    mt = box(c, 1440, 415, 1715, 590, "GET /metrics, logs", ["p50/95/99 per gate op;", "one JSON line per", "request: requestId,",
                                                              "route, status, latency"],
             "blue", title_size=19, line_size=17)
    c.arrow([(api.x1, 435), (mt.x0, 435)])
    c.text_c(1405, 455, "serves", 17, color=QUIET)
    pv = box(c, 1440, 745, 1715, 895, "Payment provider", ["charges once per key;", "may time out after",
                                                           "it has charged"], "red", title_size=19,
             line_size=17)
    c.arrow([(pay.x1, pay.cy), (pv.x0, pay.cy)])
    c.text_c(1405, 810, "charge", 17, color=QUIET)
    zone(c, 1420, 925, 1780, 1265, "Central (all sites)", "green")
    idx = box(c, 1440, 962, 1762, 1105, "Search index", [
        "free counts per site and type;", "lags the sites by the feed delay;", "a margin for garages that fill up;",
        "hold at search: simulated only"], "green", title_size=19, line_size=17)
    pm = box(c, 1440, 1130, 1762, 1245, "Partition map", ["hash ring, 64 virtual nodes;", "big sites split into zones",
                                                          "and placed by weight"], "green", title_size=19, line_size=17)
    c.arrow([(ev.x1, ev.cy + 10), (idx.x0, ev.cy + 10)], "feed (async)", at=(1190, ev.cy + 10), dash=True)
    c.arrow([(1744, app.y1), (1744, idx.y0)])
    c.text(1732, 300, "GET /search", 17, color=QUIET, anchor="r")
    c.arrow([(pm.x0, 1187), (1240, 1187), (1240, 1050)], dash=True)
    c.text_c(1330, 1207, "which node", 17, color=QUIET)
    c.text_c(1330, 1229, "owns a site", 17, color=QUIET)

    zone(c, 70, 1120, 1130, 1300, "Link down (examples and tests only)", "gray")
    off = box(c, 95, 1164, 570, 1282, "Offline gate", ["keeps a lease of HELD bays; prints its own",
                                                       "tickets; opens on a signed paid token;",
                                                       "journals every car"], "gray", title_size=19,
              line_size=17)
    rc = box(c, 670, 1164, 1105, 1282, "Reconciler", ["replays the journal by idempotency key:",
                                                      "duplicate, accepted, reassigned, bound;",
                                                      "unpaid exits charged later"], "gray", title_size=19,
             line_size=17)
    c.arrow([(off.x1, off.cy), (rc.x0, off.cy)])
    c.text_c(620, off.cy - 20, "journal", 17, color=QUIET)
    c.arrow([(70, 215), (40, 215), (40, off.cy), (off.x0, off.cy)], dash=True)
    c.text(52, 294, "when the link is down", 17, color=QUIET)
    c.arrow([(550, off.y0), (550, 1050)])
    c.text(538, 1074, "leases bays while the link is up", 17, color=QUIET, anchor="r")
    c.arrow([(rc.cx, rc.y0), (rc.cx, 1050)])
    c.text(rc.cx + 12, 1074, "merges when the link is back", 17, color=QUIET)

    rush = {r["config"]: r for r in load["results"]}
    cas = rush["cas spread, event rush"]
    naive = rush["naive, event rush"]
    _lines(c, 74, 1320, [
        (f"Morning rush, {load['workload']['sites']} sites, {load['workload']['spots']:,} bays, 20 lanes:",
         INK, True),
        f"entry p50 {cas['entryP50Ms']} ms, p99 {cas['entryP99Ms']} ms with the allocator in the service "
        f"(gate-side check-then-set: p50 {naive['entryP50Ms']} ms and {naive['doubleAssignedSpots']} "
        f"spot given twice); exit p99 {cas['exitP99Ms'] / 1000:.1f} s with {cas['paymentTimeouts']} payment timeouts, "
        f"{cas['doubleCharges']} double charges.",
        f"Search staleness: {search['staleness'][4]['arrivedToFullPct']}% of drivers found the garage full "
        f"at 10 min lag, 0% with a hold at search time."], size=17, step=25, width=1690)
    legend(c, [("gray", "gates (online, offline), devices, drivers"), ("blue", "API, its metrics and logs"), ("teal", "bays"),
               ("amber", "tickets, prices"), ("red", "money"), ("purple", "reservations, sensors"),
               ("green", "events, central data"), ("arrow", "call or event"),
               ("dash", "async feed, offline mode, placement")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _race(c, conc, y0):
    zone(c, 30, y0, 1770, y0 + 262, "1. Two gates, one free bay", "teal")
    cols = [("Check-then-set (the bug)", "red", conc["naiveCheckThenSet"]["trace"],
             f"double-assigned spots: {conc['naiveCheckThenSet']['doubleAssignedSpots']}"),
            ("Compare-and-set on the version", "green", conc["compareAndSet"]["trace"],
             f"lost races: {conc['compareAndSet']['lostRaces']}, double-assigned: "
             f"{conc['compareAndSet']['doubleAssignedSpots']}"),
            ("Per-floor lock", "blue", conc["perFloorLock"]["trace"],
             f"double-assigned: {conc['perFloorLock']['doubleAssignedSpots']}; one floor = one queue")]
    x = 55
    for title, kind, trace, result in cols:
        c.rect(x, y0 + 50, x + 545, y0 + 244, 12, PAL[kind][1], PAL[kind][0], 2)
        c.text(x + 18, y0 + 62, title, 18, bold=True, color=PAL[kind][0])
        yy = _lines(c, x + 18, y0 + 96, [f"{i + 1}. {t}" for i, t in enumerate(trace)], size=15, step=21,
                    color=INK, width=505)
        c.text(x + 18, max(yy + 6, y0 + 208), result, 15, bold=True, color=PAL[kind][0])
        x += 570


def _states(c, conc, y0):
    zone(c, 30, y0, 880, y0 + 460, "2. Ticket state machine: one exit per ticket", "amber")
    iss = chip(c, 60, y0 + 70, "ISSUED", "amber", size=17, h=36, bold=True)
    pay = chip(c, 300, y0 + 70, "PAYING", "red", size=17, h=36, bold=True)
    pd = chip(c, 540, y0 + 70, "PAID", "green", size=17, h=36, bold=True)
    ex = chip(c, 740, y0 + 70, "EXITED", "gray", size=17, h=36, bold=True)
    lost = chip(c, 60, y0 + 200, "LOST", "purple", size=17, h=36, bold=True)
    c.arrow([(iss.x1, iss.cy), (pay.x0, pay.cy)], "pay or exit", at=((iss.x1 + pay.x0) / 2, iss.y0 - 14),
            label_size=14)
    c.arrow([(pay.x1, pay.cy), (pd.x0, pd.cy)], "charged", at=((pay.x1 + pd.x0) / 2, iss.y0 - 14),
            label_size=14)
    c.arrow([(pd.x1, pd.cy), (ex.x0, ex.cy)], "exit", at=((pd.x1 + ex.x0) / 2, iss.y0 - 14), label_size=14)
    c.arrow([(pay.cx - 20, pay.y1), (pay.cx - 20, y0 + 156), (iss.cx + 20, y0 + 156), (iss.cx + 20, iss.y1)],
            "declined", at=((pay.cx + iss.cx) / 2, y0 + 156), label_size=14)
    c.arrow([(iss.cx - 20, iss.y1), (iss.cx - 20, lost.y0)])
    c.text(iss.cx - 28, y0 + 168, "lost", 14, color=QUIET, anchor="r")
    c.arrow([(lost.x1, lost.cy), (pay.cx + 8, lost.cy), (pay.cx + 8, pay.y1)])
    c.text(pay.cx + 18, y0 + 196, "pay the lost fee", 14, color=QUIET)
    c.arrow([(pd.cx, pd.y1), (pd.cx, y0 + 156), (pay.x1 - 12, y0 + 156), (pay.x1 - 12, pay.y1)],
            "overstay", at=((pd.cx + pay.x1) / 2 + 10, y0 + 156), label_size=14)
    c.arrow([(iss.x1 - 10, iss.y0), (iss.x1 - 10, iss.y0 - 30), (ex.cx, iss.y0 - 30), (ex.cx, ex.y0)], None,
            dash=True)
    c.text(ex.cx - 8, iss.y0 - 58, "nothing due (grace)", 14, color=QUIET, anchor="r")
    sm = conc["ticketStateMachine"]
    nv = conc["naiveExit"]
    _lines(c, 60, y0 + 262, [
        ("Two gates exit one ticket at the same moment:", INK, True),
        f"without the state machine: X1 {nv['gateX1']}, X2 {nv['gateX2']}; "
        f"{nv['chargesForTicket']} charges, {nv['barriersOpened']} barriers opened.",
        (f"with it: X1 {sm['gateX1']}; X2 {sm['gateX2WhileX1Pays']}, then {sm['gateX2Again']}; "
         f"{sm['chargesForTicket']} charge, {sm['barriersOpened']} barrier.", PAL["green"][0], True),
        "Each step is one compare-and-set; an exit gate goes from PAYING to EXITED in one. A payment "
        "left open by a request that gave up is taken over with the SAME provider key and amount: the "
        "old charge is found, not repeated. The price is read after taking the PAYING slot."],
           size=15, step=22, width=790)


def _pricing(c, pl, y0):
    zone(c, 900, y0, 1770, y0 + 460, "3. Pricing: a pipeline of rules on one quote", "amber")
    rows = pl["quotes"]
    top = max(q["totalMinor"] for q in rows)
    y = y0 + 52
    for q in rows:
        c.text(925, y, q["stay"], 15, color=INK)
        _hbar(c, 1240, y + 1, 330, q["totalMinor"] / top, "amber", h=18)
        c.text(1585, y, _money(q["totalMinor"]), 15, bold=True, color=INK)
        y += 36
    c.text(925, y + 8, "Surge is read at entry and stored on the ticket; the night flat replaces", 14,
           color=QUIET)
    c.text(925, y + 30, "the capped day price when the stay fits the night window.", 14, color=QUIET)


def _burst(c, lt, y0):
    zone(c, 30, y0, 1770, y0 + 390, "4. Booking burst: 300 bookings into 360 bays at a given rate", "teal")
    rows = lt["bookingBurst"]["results"]
    rates = sorted({r["ratePerSecond"] for r in rows})
    modes = [("naive", "nearest"), ("floor-lock", "nearest"), ("floor-lock", "spread"), ("cas", "nearest"),
             ("cas", "spread")]
    kinds = {"naive": "red", "floor-lock": "blue", "cas": "green"}
    xs = [430, 830, 1230]
    c.text(55, y0 + 56, "allocator / strategy", 15, bold=True, color=INK)
    for x, rate in zip(xs, rates):
        c.text(x, y0 + 56, f"{rate:,} bookings/s: p99 ms, conflicts or double", 15, bold=True, color=INK)
    top = max(r["p99Ms"] for r in rows)
    y = y0 + 92
    for a, s in modes:
        c.text(55, y + 2, f"{a} / {s}", 16, bold=True, color=PAL[kinds[a]][0])
        for x, rate in zip(xs, rates):
            r = next(r for r in rows if r["allocator"] == a and r["strategy"] == s and r["ratePerSecond"] == rate)
            _hbar(c, x, y + 2, 160, r["p99Ms"] / top, kinds[a], h=20)
            if a == "naive":
                note = f"{r['doubleAssignedSpots']} double"
            elif a == "cas":
                note = f"{r['conflictsPerBooking']} CAS/bk"
            else:
                note = f"wait {r['lockWaitP99Ms']}"
            c.text(x + 170, y, f"{r['p99Ms']}", 15, bold=True, color=INK)
            c.text(x + 240, y, note, 15, color=PAL["red"][0] if a == "naive" else QUIET)
        y += 44
    _lines(c, 55, y + 10, [
        "Check-then-set never waits and never fails, so it double-assigns more as the rate grows. One lock per "
        "floor is correct but every gate queues behind the nearest floor; nearest-first CAS fights over the same "
        "few bays; spreading candidates over floors keeps CAS conflicts low and p99 flat."], size=15, step=22,
           width=1680)


def algorithms() -> Canvas:
    conc = golden(PATTERN, "concurrency.json")
    pl = golden(PATTERN, "pricing_and_lifecycle.json")
    lt = golden(PATTERN, "load_test.json")
    c = Canvas(1500, "How it works: claiming a bay, leaving once, pricing a stay",
               "Two gates racing for one bay, the ticket state machine that lets a ticket out once, the pricing "
               "rules, and what each allocator does under a booking burst.")
    _race(c, conc, 130)
    _states(c, conc, 422)
    _pricing(c, pl, 422)
    _burst(c, lt, 912)
    _lines(c, 55, 1328, [
        ("Why compare-and-set and not a lock: a gate claims one bay, so the unit of conflict is one slot. CAS "
         "turns a lost race into a retry on the next candidate; a lock turns it into a queue. The ticket uses "
         "the same idea: the state is the lock.", INK, False)], size=16, step=24, width=1690)
    legend(c, [("red", "bug, money"), ("green", "fixed, paid"), ("blue", "lock"), ("teal", "spots"),
               ("amber", "tickets, pricing"), ("purple", "lost"), ("gray", "exited"), ("arrow", "transition"),
               ("dash", "no payment")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _rush(c, lt, y0):
    zone(c, 30, y0, 1770, y0 + 360, "1. Morning rush: 5 sites, 1,260 bays, 20 lanes, virtual clock", "blue")
    heads = [("configuration", 55), ("admitted", 450), ("full", 570), ("entry p50/p99 ms", 660),
             ("lane wait p95", 870), ("exit p50/p99 ms", 1040), ("timeouts", 1250), ("double spot", 1370),
             ("double charge", 1530)]
    for h, x in heads:
        c.text(x, y0 + 54, h, 15, bold=True, color=INK)
    y = y0 + 90
    for r in lt["results"]:
        bad = r["doubleAssignedSpots"] > 0 or r["doubleCharges"] > 0
        col = PAL["red"][0] if bad else INK
        vals = [r["config"], _num(r["admitted"]), _num(r["turnedAwayFull"]),
                f"{r['entryP50Ms']} / {r['entryP99Ms']}", f"{r['laneQueueP95Ms'] / 1000:.1f} s",
                f"{r['exitP50Ms']:.0f} / {r['exitP99Ms']:.0f}", str(r["paymentTimeouts"]),
                str(r["doubleAssignedSpots"]), str(r["doubleCharges"])]
        for (h, x), v in zip(heads, vals):
            c.text(x, y, v, 15, color=col, bold=(h == "configuration"))
        y += 34
    _lines(c, 55, y + 8, [
        "Gates are slow (a barrier cycle is 4 s), so in the event rush the queue is at the lane, not in the "
        "service. Service-side allocation halves entry latency (one round trip, not two). A fresh idempotency "
        "key per retry turns every timeout-after-charge into a second charge."], size=15, step=22, width=1690)


def _partitions(c, ms, y0):
    zone(c, 30, y0, 880, y0 + 380, "2. Partitioning 500 sites over 16 partitions", "teal")
    p = ms["partitioning"]
    c.text(55, y0 + 52, f"{_num(p['gateOpsPerDay'])} gate operations a day; busiest partition / mean:", 15,
           bold=True, color=INK)
    y = y0 + 88
    for row in p["balance16Partitions"]:
        c.text(55, y, row["placement"], 15, color=INK)
        _hbar(c, 330, y, 380, row["maxOverMean"] / 3.0, "teal", h=20)
        c.text(722, y, f"{row['maxOverMean']}x", 15, bold=True, color=INK)
        y += 32
    a = p["addSeventeenthPartition"]
    y = _lines(c, 55, y + 10, [
        (f"Adding a 17th partition moves {a['hashRingMovedPct']}% of sites on the ring "
         f"(ideal {a['idealPct']}%), {a['hashModMovedPct']}% with hash mod N.", INK, True)], size=15, step=22,
               width=800)
    h = p["hotSite"]
    _lines(c, 55, y + 8, [
        f"Hot key: the airport does {_num(h['airportGateOpsPerDay'])} gate ops a day, "
        f"{h['airportAloneOverMeanPartition']}x a whole average partition by itself. Ring busiest "
        f"{h['ringMaxOverMean']}x; split into four zones {h['splitIntoFourZonesMaxOverMean']}x; "
        f"split and placed by weight {h['splitAndWeightedMaxOverMean']}x.",
        "A gate op never leaves its site, so a site (or a zone of one) is the unit to move."],
           size=15, step=22, width=800)


def _staleness(c, ms, y0):
    zone(c, 900, y0, 1770, y0 + 380, "3. Search is eventually consistent: stale counts", "green")
    c.text(925, y0 + 52, "drivers who arrived to a full garage, by feed lag and fix", 15, bold=True, color=INK)
    rows = ms["staleness"]
    top = max(r["arrivedToFullPct"] for r in rows) or 1
    y = y0 + 88
    for r in rows:
        kind = "green" if r["reserveOnSearch"] else ("amber" if r["margin"] else "red")
        c.text(925, y, r["config"], 15, color=INK)
        _hbar(c, 1215, y, 330, r["arrivedToFullPct"] / top, kind, h=20)
        c.text(1560, y, f"{r['arrivedToFullPct']}%", 15, bold=True, color=INK)
        y += 32
    hold = rows[-1]
    _lines(c, 925, y + 10, [
        f"A hold at search time costs {_num(hold['heldBayMinutes'])} bay-minutes and moved "
        f"{hold.get('searchesMovedToNextGarage', 0)} searches to the next garage. A margin helps only when "
        "the lag is long; with a fresh feed the walk-ins still win the last bay."], size=15, step=22, width=820)


def _failures(c, fl, y0):
    zone(c, 30, y0, 1770, y0 + 270, "4. Failures, injected and measured", "red")
    po = {r["policy"]: r for r in fl["paymentOutage"]}
    c.text(55, y0 + 52, "Payment provider down 15 min while 250 cars leave a stadium:", 15, bold=True,
           color=INK)
    y = y0 + 86
    for pol, kind in (("HOLD", "red"), ("DEFER", "green")):
        r = po[pol]
        c.text(55, y, pol, 16, bold=True, color=PAL[kind][0])
        _hbar(c, 140, y, 300, r["maxQueue"] / max(1, po["HOLD"]["maxQueue"]), kind, h=20)
        c.text(455, y, f"queue {r['maxQueue']}, wait p95 {r['waitP95Min']} min", 15, color=INK)
        y += 32
    _lines(c, 55, y + 6, [
        f"DEFER let {po['DEFER']['exitsDuringOutage']} cars out and collected "
        f"{_money(po['DEFER']['collectedAfterRecoveryMinor'])} after recovery by the same keys; "
        f"{po['DEFER']['doubleCharges']} double charges either way."], size=15, step=22, width=760)
    sens = {r["policy"]: r for r in fl["sensors"]}
    bug = sens["trust every reading (bug)"]
    fix = sens["debounce 3, ticket wins"]
    _lines(c, 900, y0 + 52, [
        ("Bay sensors (4 h, 180 bays, 0.3% glitches, one stuck sensor):", INK, True),
        (f"trust every reading: {bug['ticketedBaysFreedBySensor']} bays with a car freed, "
         f"{bug['doubleAssignedSpots']} given twice, {bug['falseBlocks']} false blocks.", PAL["red"][0], False),
        (f"debounce 3, ticket wins: 0 freed, 0 given twice, {fix['attendantAlerts']} attendant alert; "
         f"tailgaters blocked in {fix['minutesToBlockTailgaterP50']} min.", PAL["green"][0], False)],
           size=15, step=22, width=840)
    og = fl["offlineGate"]
    kinds = {}
    for r in og["reconciliation"]:
        kinds[r["resolution"]] = kinds.get(r["resolution"], 0) + 1
    _lines(c, 900, y0 + 146, [
        ("Gate offline 26 min, journal replayed on reconnect:", INK, True),
        ", ".join(f"{k} {v}" for k, v in kinds.items()) + ".",
        (f"afterwards: {og['afterwards']['doubleAssignedSpots']} double-assigned bays in the ledger, "
         f"{og['afterwards']['doubleCharges']} double charges;", PAL["green"][0], False),
        (f"{og['afterwards']['baysPrintedOnTwoTickets']} bay printed on two tickets (its lease was cancelled "
         "while the gate was offline).", PAL["red"][0], False)],
           size=15, step=22, width=840)


def scaling() -> Canvas:
    lt = golden(PATTERN, "load_test.json")
    ms = golden(PATTERN, "multi_site_search.json")
    fl = golden(PATTERN, "failures.json")
    c = Canvas(1300, "Running it at scale: rush hour, partitions, stale search, failures",
               "Every number comes from a deterministic run on a virtual clock (seeded); the real HTTP run is "
               "only a correctness check.")
    _rush(c, lt, 130)
    _partitions(c, ms, 520)
    _staleness(c, ms, 520)
    _failures(c, fl, 930)
    legend(c, [("blue", "load"), ("teal", "partitions"), ("green", "fix holds"), ("amber", "partial fix"),
               ("red", "bug, failure")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
