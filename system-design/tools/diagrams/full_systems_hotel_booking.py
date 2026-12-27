"""Diagrams of system-design/full-systems/hotel-booking (Python 3.12).

architecture: clients and channels, the HTTP API, the booking service (hold, pay, confirm under an
              idempotency key), inventory shards routed by hotel id, the event-fed availability
              cache for search, the payment gateway, the reservations replica for "my bookings",
              the maintenance loop, and the channel manager (modelled in example 5, not part of
              the server); plus the data model and the API.
algorithms:   (1) a multi-night stay one night at a time against one transaction; (2) the last
              room under contention for four strategies; (3) overbooking: net revenue and walks
              against the allowance; (4) the booking flow as a saga with the cancellation policy.
scaling:      (1) the holiday-weekend load test per configuration (p99, busiest shard);
              (2) a stale search cache failing bookings at confirm time against the event lag;
              (3) the channel manager's oversell window and its fixes; (4) partitioning, a fifth
              shard and pinning the stadium hotels, plus the failure runs.

Every number drawn is read from full-systems/hotel-booking/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "full-systems/hotel-booking"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _money(cents):
    return f"{cents / 100:,.0f}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    inv = golden(PATTERN, "inventory_model.json")
    sim = golden(PATTERN, "load_simulation.json")
    green = PAL["green"][0]
    c = Canvas(1532, "Hotel booking: strong inventory, eventual search, read-your-writes",
               "full-systems/hotel-booking/ (Python 3.12, sqlite3). The hotel's shard decides every room; "
               "search reads a cache kept a few seconds behind by events.")

    zone(c, 20, 160, 270, 1010, "Clients, channels", "gray")
    hotel = box(c, 34, 210, 256, 320, "Hotel front desk", ["no-shows, walks,", "room counts and rates"], "gray",
                title_size=18, line_size=16)
    web = box(c, 34, 370, 256, 480, "Guests", ["web and app: search,", "book, my bookings"], "gray",
              title_size=19, line_size=16)
    ota = box(c, 34, 560, 256, 690, "OTA A, OTA B", ["sell the same rooms", "through the channel", "manager"],
              "gray", title_size=19, line_size=16)
    cm = box(c, 34, 760, 256, 940, "Channel manager", ["central holds: every", "OTA sale is a hold.", "Modelled in example 5,",
                                                       "not in the server"], "gray", title_size=18, line_size=16)

    zone(c, 340, 160, 790, 1010, "Edge and booking service", "blue")
    api = box(c, 354, 210, 776, 490, "HTTP API (port 18144)", [
        "GET /search, GET /hotels/{id}/availability", "POST /reservations (Idempotency-Key)",
        "POST /holds", "POST /reservations/{id}/confirm", "or /cancel or /modify", "GET /guests/{id}/reservations",
        "GET /admin/audit, /health, /metrics", "X-Request-ID, JSON logs"], "blue", title_size=20, line_size=16)
    book = box(c, 354, 540, 776, 780, "Booking service", ["1 hold: every night in one transaction",
                                                          "2 pay now, or guarantee the card",
                                                          "3 confirm; else release and refund",
                                                          "cancel by policy; modify = one tx"],
               "blue", title_size=20, line_size=17)
    idem = box(c, 354, 850, 567, 980, "Idempotency store", ["(guest, key): answer;", "422 on a new body,",
                                                            "409 while in progress"], "teal", title_size=17, line_size=16)
    sweep = box(c, 578, 850, 776, 980, "Maintenance loop", ["expire holds + keys,", "deliver events,", "retry refunds"],
                "blue", title_size=17, line_size=16)

    zone(c, 910, 160, 1730, 580, "Source of truth: conditional UPDATE per night, ordered by night", "green")
    router = box(c, 924, 210, 1716, 325, "Router: CRC32(hotel_id) -> 64 slots -> slot table",
                 ["reservation id = <hotel_id>.R0000001 (carries the shard key)",
                  "a hot hotel can be pinned to its own shard"], "green", title_size=19, line_size=16)
    hp = sim["partitioning"]["hotels_per_shard_4"]
    shards = [box(c, 924 + i * 201, 380, 1113 + i * 201, 560, f"Shard {i}", [
        "one primary (load", f"test: {hp[i]} hotels)", "room_inventory,", "reservations;", "CHECK reserved <=", "rooms + allowance"],
        "green", title_size=18, line_size=16) for i in range(4)]

    zone(c, 910, 640, 1730, 1010, "Read side and money", "purple")
    cache = box(c, 924, 690, 1204, 820, "Availability cache", ["(city, night) -> hotel, room", "type: [sellable, rate, version]",
                                                               "older versions ignored"], "purple", title_size=18, line_size=16)
    bus = box(c, 1262, 690, 1450, 820, "Inventory events", ["every commit: row", "+ version, delivered", "seconds later"],
              "purple", title_size=17, line_size=16)
    rep = box(c, 1492, 690, 1716, 820, "Reservations replica", ["0.5 s behind; not read", "while it lags the",
                                                                "guest's last write"], "purple", title_size=17, line_size=16)
    pay = box(c, 1130, 895, 1550, 995, "Payment gateway", ["charge, guarantee, refund by key",
                                                           "status query after a timeout"], "amber", title_size=18, line_size=16)

    c.arrow([(hotel.x1, 265), (305, 265), (305, 134), (1680, 134), (1680, router.y0)],
            "when a hotel is loaded: room counts, rates, overbooking allowance", at=(990, 134), label_size=17)
    c.arrow([(web.x1, web.cy), (api.x0, web.cy)])
    c.arrow([(ota.cx, ota.y1), (ota.cx, cm.y0)], dash=True)
    c.arrow([(cm.x1, 850), (305, 850), (305, 465), (api.x0, 465)], "holds", at=(305, 640), label_size=16, dash=True)
    c.arrow([(api.cx, api.y1), (api.cx, book.y0)])
    c.arrow([(idem.cx, book.y1), (idem.cx, idem.y0)], both=True)
    c.arrow([(sweep.cx, sweep.y0), (sweep.cx, book.y1)])
    c.arrow([(book.x1, 570), (830, 570), (830, 267), (router.x0, 267)])
    c.text(842, 400, "hold,", 16, color=QUIET)
    c.text(842, 422, "confirm", 16, color=QUIET)
    for s in shards:
        c.arrow([(s.cx, router.y1), (s.cx, s.y0)])
    for s in shards[:3]:
        c.line([(s.cx, s.y1), (s.cx, 610)], dash=True)
    c.line([(shards[0].cx, 610), (shards[3].cx, 610)], dash=True)
    c.arrow([(bus.cx, 610), (bus.cx, bus.y0)], dash=True)
    c.arrow([(shards[3].cx, shards[3].y1), (shards[3].cx, rep.y0)], dash=True)
    c.arrow([(bus.x0, bus.cy), (cache.x1, bus.cy)], dash=True)
    c.arrow([(book.x1, 715), (cache.x0, 715)], "search", at=(850, 715), label_size=16)
    c.arrow([(book.x1, 740), (860, 740), (860, 858), (rep.cx, 858), (rep.cx, rep.y1)], "my bookings", at=(1240, 858), label_size=17)
    c.arrow([(book.x1, 765), (820, 765), (820, 945), (pay.x0, 945)], "pay, refund", at=(1010, 945), label_size=17)
    c.arrow([(shards[3].x1, 470), (1756, 470), (1756, 1045)], color=green, dash=True)

    zone(c, 20, 1045, 1780, 1416, "Data model (sqlite3 per shard)", "green")
    y = 1090
    for name in ("room_inventory", "reservations", "hotels", "room_types"):
        t = inv["tables"][name]
        c.text(45, y, name, 17, bold=True, color=green)
        c.text(215, y, f"key ({', '.join(t['primary_key'])})", 16, bold=True)
        y = _lines(c, 215, y + 24, [", ".join(t["columns"])], size=16, step=22, width=760) + 8
    c.text(45, y, "indexes: " + ", ".join(inv["indexes"]) + "; UNIQUE (guest_id, idem_key)", 16, color=INK)
    c.text(1010, 1090, "Query plans (EXPLAIN QUERY PLAN)", 17, bold=True, color=green)
    y = 1118
    for q, plan in inv["query_plans"].items():
        c.text(1010, y, q, 16, bold=True)
        y = _lines(c, 1030, y + 23, plan, size=16, step=22, width=730) + 6
    legend(c, [("blue", "API and booking"), ("green", "inventory (strong)"), ("purple", "eventual reads"),
               ("teal", "idempotency"), ("amber", "money"), ("gray", "outside"),
               ("arrow", "call"), ("dash", "event, replication or model only"), ("dash-green", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _multi_night(c, inv):
    m = inv["multi_night"]
    zone(c, 20, 130, 880, 560, "1. A three-night stay when Saturday is sold out", "blue")
    days = ["Fri 04-30", "Sat 05-01", "Sun 05-02"]
    for i, (label, key) in enumerate((("one night per transaction (the bug)", "one night per transaction (bug)"),
                                      ("every night in one transaction (the fix)", "every night in one transaction"))):
        r = m[key]
        y = 185 + i * 180
        bad = r["drift_nights"] > 0
        c.text(40, y, label, 17, bold=True, color=PAL["red" if bad else "green"][0])
        for j, d in enumerate(days):
            night = d.split()[1]
            night = "2027-" + night
            if night in r["reserved"]:
                kind, note = "red", "reserved, no booking"
            elif night == r["failed"]:
                kind, note = "gray", "sold out: stop"
            else:
                kind, note = "gray", "untouched" if bad else "rolled back"
            box(c, 40 + j * 275, y + 34, 290 + j * 275, y + 124, d, [note], kind, title_size=17, line_size=14)
        c.text(40, y + 136, f"Friday counter +{r['friday_reserved']}, nights with drift {r['drift_nights']}", 15,
               color=PAL["red"][0] if bad else QUIET, bold=bad)
    chk = inv["check_constraint"]
    c.text(40, 535, f"CHECK at {chk['limit']}: one more increment fails (IntegrityError)", 14, color=QUIET)


def _last_room(c, lr):
    zone(c, 900, 130, 1780, 560, "2. The last rooms: 50 guests want 10 (virtual ms)", "amber")
    rows = [r for r in lr["under_contention"] if r["guests"] == 50]
    worst = max(r["latency_ms"]["p99"] for r in rows)
    c.text(920, 180, "strategy", 15, bold=True)
    c.text(1080, 180, "p99 latency", 15, bold=True)
    c.text(1560, 180, "oversold / trips", 15, bold=True)
    for i, r in enumerate(rows):
        y = 214 + i * 62
        bad = r["oversold"] > 0
        kind = "red" if bad else ("green" if r["strategy"] == "conditional" else "amber")
        c.text(920, y + 6, r["strategy"], 16, bold=True)
        w = max(6, r["latency_ms"]["p99"] / worst * 360)
        c.rect(1080, y, 1080 + w, y + 30, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text(1090 + w, y + 6, f"{r['latency_ms']['p99']:.1f}", 14)
        c.text(1560, y + 6, f"{r['oversold']} / {r['round_trips']}", 15, bold=bad,
               color=PAL["red"][0] if bad else INK)
    big = {r["strategy"]: r for r in lr["under_contention"] if r["guests"] == 200}
    _lines(c, 920, 470, [
        ("Conditional UPDATE: one statement, no retry, the row lock held only for the write.", INK, True),
        f"At 200 guests: optimistic gives up {big['optimistic']['gave_up']} times (p99 "
        f"{big['optimistic']['latency_ms']['p99']:.0f} ms); pessimistic p99 {big['pessimistic']['latency_ms']['p99']:.0f} ms.",
    ], size=14, step=20, width=840)


def _overbooking(c, ob):
    s = ob["setup"]
    zone(c, 20, 580, 880, 1100, f"3. Overbooking {s['capacity']} rooms, {s['no_show_rate']:.0%} no-shows, a walk "
                                f"costs {_money(s['walk_cost_cents'])}", "purple")
    x0, x1, y0, y1 = 110, 840, 640, 960
    curve = ob["curve"]
    lo = min(p["net_cents"] for p in curve)
    hi = max(p["net_cents"] for p in curve)
    top = max(p["allowance"] for p in curve)

    def px(a):
        return x0 + a / top * (x1 - x0)

    def py(v):
        return y1 - (v - lo) / (hi - lo) * (y1 - y0)
    c.line([(x0, y1), (x1, y1)], LIGHT, 2)
    c.line([(x0, y0), (x0, y1)], LIGHT, 2)
    pts = [(px(p["allowance"]), py(p["net_cents"])) for p in curve]
    c.line(pts, PAL["purple"][0], 3.5)
    for p, (x, y) in zip(curve, pts):
        c.circle(x, y, 5, PAL["purple"][0])
        c.text_c(x, y1 + 18, str(p["allowance"]), 13, color=QUIET)
        if p["expected_walks"] >= 0.2:
            h = min(80, p["expected_walks"] * 8)
            c.rect(x - 8, y1 - h, x + 8, y1, 3, PAL["red"][1], PAL["red"][0], 1.5)
    b = ob["best"]
    bx = px(b["allowance"])
    c.line([(bx, y0), (bx, y1)], PAL["green"][0], 2, dash=True)
    c.text(bx + 14, y1 - 130, f"best: allowance {b['allowance']}, net {_money(b['net_cents'])}", 14, bold=True,
           color=PAL["green"][0])
    c.text(bx + 14, y1 - 106, f"{b['expected_walks']} walks per night, P(any walk) {b['p_any_walk']:.0%}", 13,
           color=QUIET)
    c.text(40, y0 - 4, _money(hi), 12, color=QUIET)
    c.text(40, y1 - 16, _money(lo), 12, color=QUIET)
    c.text(x0, y1 + 40, "rooms sold beyond capacity (allowance); line: expected net revenue per night; red "
                        "bars: expected walks", 13, color=QUIET)
    mc = ob["monte_carlo"]
    c.text(40, 1050, f"Monte Carlo through the store: sold {mc['sold']}, the next sale refused by the conditional UPDATE,",
           14, color=INK)
    c.text(40, 1072, f"a raw increment by the CHECK; mean walks {mc['mean_walks']} over {mc['nights']:,} nights.", 14,
           color=INK)


def _flow(c, bf):
    zone(c, 900, 580, 1780, 1100, "4. Booking flow: a saga with an idempotency key", "green")
    steps = [("hold", "all nights, 1 tx"), ("pay", "now or guarantee"), ("confirm", "held -> confirmed")]
    prev = None
    for i, (t, sub) in enumerate(steps):
        b = box(c, 920 + i * 290, 630, 1170 + i * 290, 720, t, [sub], "green", title_size=18, line_size=14)
        if prev:
            c.arrow([(prev.x1, 675), (b.x0, 675)])
        prev = b
    chip(c, 1150, 740, "declined or gateway down: release the hold", "red", size=13, h=28, pad=8)
    chip(c, 920, 740, "hold expires: sweeper", "amber", size=13, h=28, pad=8)
    for i, s in enumerate(bf["steps"]):
        y = 790 + i * 26
        kind = PAL["green"][0] if s["status"] == 201 else PAL["red"][0] if s["status"] >= 400 else INK
        c.text(920, y, s["step"], 13)
        c.text(1290, y, f"{s['status']}{' replayed' if s['replayed'] else ''} {s['result']}", 13, bold=True,
               color=kind)
    y = 790 + len(bf["steps"]) * 26 + 8
    c.text(920, y, "Cancellation (check-in Sun 05-02, one night 160):", 14, bold=True)
    for i, p in enumerate(bf["cancellation_policy"][:6]):
        if i in (3,):
            continue
        k = i if i < 3 else i - 1
        x = 920 + k * 170
        fee = "409" if p["fee_cents"] is None else ("free" if p["fee_cents"] == 0 else f"fee {_money(p['fee_cents'])}")
        c.text(x, y + 26, f"{p['days_before']} days: {fee}", 13, color=QUIET)


def algorithms() -> Canvas:
    inv = golden(PATTERN, "inventory_model.json")
    lr = golden(PATTERN, "last_room.json")
    ob = golden(PATTERN, "overbooking.json")
    bf = golden(PATTERN, "booking_flow.json")
    c = Canvas(1190, "How a booking stays correct: all nights or none, one write, a sized overbook",
               "full-systems/hotel-booking/ (Python 3.12). Numbers from inventory_model.json, last_room.json, "
               "overbooking.json and booking_flow.json.")
    _multi_night(c, inv)
    _last_room(c, lr)
    _overbooking(c, ob)
    _flow(c, bf)
    legend(c, [("green", "correct or fix"), ("red", "bug, oversold or failed"), ("amber", "slower or retried"),
               ("purple", "revenue curve"), ("gray", "untouched or outside"), ("arrow", "next step")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _configs(c, sim):
    zone(c, 20, 130, 880, 620, "1. Holiday weekend load test (virtual clock, 40 to 160 arrivals/s)", "blue")
    runs = sim["runs"]
    worst = max(r["latency_ms"]["p99"] for r in runs)
    for i, r in enumerate(runs):
        y = 180 + i * 104
        busy = r["busiest_shard"]
        kind = "red" if busy >= 0.95 else ("amber" if busy >= 0.4 else "green")
        _lines(c, 40, y, [(r["name"], INK, True)], size=15, step=20, width=820)
        w = max(6, r["latency_ms"]["p99"] / worst * 420)
        c.rect(40, y + 26, 40 + w, y + 52, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text(50 + w, y + 30, f"p99 {r['latency_ms']['p99']:,.0f} ms", 14)
        c.text(40, y + 62, f"busiest shard {busy:.0%}, search p99 {r['search_p99_ms']:,.1f} ms, errors "
                           f"{r['error_rate']:.2%}, oversold {r['over_allowance']}, double {r['double_bookings']}",
               13, color=QUIET)
    c.text(40, 596, "One shard saturates (3.8 s); with 4 the p99 is the payment call inside a booking (80 to 250 ms).",
           13, color=QUIET)


def _stale(c, sc):
    zone(c, 900, 130, 1780, 620, "2. Stale search cache: sold out at confirm time", "purple")
    rows = sc["stale_cache"]
    worst = max(r["sold_out_stale_cache"] for r in rows) or 1
    for i, r in enumerate(rows):
        y = 185 + i * 62
        kind = "green" if r["read_repair"] else ("purple" if r["event_lag_s"] == 0 else "red")
        c.text(920, y + 6, r["name"], 15, bold=True)
        w = max(6, r["sold_out_stale_cache"] / worst * 360)
        c.rect(1160, y, 1160 + w, y + 30, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text(1170 + w, y + 6, f"{r['sold_out_stale_cache']} of {r['reservations']} ({r['stale_share']:.1%})", 14)
    _lines(c, 920, 505, [
        ("The booking itself never trusts the cache: the hold on the shard decides.", INK, True),
        "Read repair writes the shard's answer into the cache when a hold fails, so the next guests stop "
        "clicking the same ghost room.",
    ], size=14, step=20, width=840)


def _channels(c, ch):
    zone(c, 20, 640, 880, 1100, "3. Channel manager: one night, 100 rooms, direct site + 2 OTAs", "amber")
    runs = ch["runs"]
    worst = max(r["walked"] for r in runs) or 1
    for i, r in enumerate(runs):
        y = 690 + i * 54
        kind = "red" if r["walked"] else ("amber" if r["turned_away_with_rooms_left"] else "green")
        c.text(40, y + 6, r["name"], 14, bold=True)
        w = max(6, r["walked"] / worst * 200)
        c.rect(420, y, 420 + w, y + 28, 6, PAL[kind][1], PAL[kind][0], 2)
        note = f"{r['walked']} walked"
        if r["turned_away_with_rooms_left"]:
            note += f", {r['turned_away_with_rooms_left']} refused with rooms left"
        if r["sync_calls"]:
            note += f", {r['sync_calls']} sync calls"
        c.text(430 + w, y + 6, note, 13)
    c.text(40, 1068, "walked = sold on an OTA after the last room went, because its copy was behind", 13,
           color=QUIET)


def _partitioning(c, sim):
    p = sim["partitioning"]
    zone(c, 900, 640, 1780, 1100, "4. Partitioning by hotel id and the failure runs", "green")
    a = p["add_shard"]

    def bars(y, label, counts, hot=()):
        c.text(920, y + 4, label, 14, bold=True)
        for i, n in enumerate(counts):
            x = 1180 + i * 115
            kind = "red" if i in hot else ("green" if i == 4 else "blue")
            c.rect(x, y, x + 100, y + 26, 5, PAL[kind][1], PAL[kind][0], 1.8)
            c.text_c(x + 50, y + 13, str(n), 13)
    bars(690, "4 shards", p["hotels_per_shard_4"], hot=set(p["stadium_shards_4"]))
    bars(730, "add a 5th shard", p["hotels_per_shard_5"])
    bars(770, "pin stadium hotels", p["hotels_per_shard_pinned"])
    c.text(920, 812, f"stadium hotels {', '.join(p['stadium_hotels'])} all hash to shard "
                     f"{p['stadium_shards_4'][0]}; a 5th shard moves {a['slots_moved']} of {p['slots']} slots "
                     f"({a['rows_moved']} rows)", 13, color=QUIET)
    y = 850
    titles = {"duplicate_requests": "double bookings", "payment_timeouts": "double charges",
              "reordered_events": "stale cache entries"}
    keys = {"duplicate_requests": "double_bookings", "payment_timeouts": "double_charges",
            "reordered_events": "cache_stale_entries_after_settle"}
    for k, runs in sim["failures"].items():
        for r in runs:
            v = r[keys[k]]
            c.text(920, y, r["name"], 13)
            chip(c, 1530, y - 4, f"{v} {titles[k]}", "red" if v else "green", size=13, h=26, pad=6)
            y += 34


def scaling() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    sc = golden(PATTERN, "search_cache.json")
    ch = golden(PATTERN, "channels.json")
    c = Canvas(1190, "Hotel booking at scale: shards by hotel, a lagging search cache, channels, failures",
               "full-systems/hotel-booking/ (Python 3.12). Numbers from load_simulation.json, search_cache.json "
               "and channels.json (virtual clocks, deterministic).")
    _configs(c, sim)
    _stale(c, sc)
    _channels(c, ch)
    _partitioning(c, sim)
    legend(c, [("blue", "shard"), ("green", "fix or healthy"), ("amber", "busy or stranded"),
               ("red", "hot, oversold or failed"), ("purple", "cache baseline")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
