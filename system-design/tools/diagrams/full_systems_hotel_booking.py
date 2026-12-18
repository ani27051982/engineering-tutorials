"""Diagrams of system-design/full-systems/hotel-booking (Python 3.12).

architecture: clients and channels, the HTTP API, the booking service (hold, pay, confirm under an
              idempotency key), inventory shards routed by hotel id, the event-fed availability
              cache for search, the payment gateway, the reservations replica for "my bookings",
              the channel manager and the maintenance loop; plus the data model and the API.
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
    c = Canvas(1360, "Hotel booking: strong inventory, eventual search, read-your-writes",
               "full-systems/hotel-booking/ (Python 3.12, sqlite3). The hotel's shard decides every room; "
               "search reads a cache kept a few seconds behind by events.")

    zone(c, 20, 130, 360, 860, "Clients and channels", "gray")
    web = box(c, 45, 180, 335, 290, "Guests", ["web and app: search,", "book, my bookings"], "gray",
              title_size=19, line_size=15)
    ota = box(c, 45, 330, 335, 460, "OTA A, OTA B", ["sell the same rooms", "through the channel", "manager"],
              "gray", title_size=19, line_size=15)
    cm = box(c, 45, 500, 335, 650, "Channel manager", ["central holds: every OTA", "sale is a hold on the shard",
                                                       "(no free sale on a copy)"], "amber", title_size=18,
             line_size=15)
    hotel = box(c, 45, 690, 335, 830, "Hotel front desk", ["no-shows, walks,", "room counts and rates"], "gray",
                title_size=18, line_size=15)
    c.arrow([(ota.cx, ota.y1), (ota.cx, cm.y0)])

    zone(c, 380, 130, 820, 860, "Edge and booking service", "blue")
    api = box(c, 405, 180, 795, 330, "HTTP API (port 18144)", ["/search, /reservations, /holds",
                                                                "/guests/{id}/reservations",
                                                                "X-Request-ID, JSON logs, /metrics"],
              "blue", title_size=19, line_size=15)
    book = box(c, 405, 370, 795, 560, "Booking service", ["1 hold: every night in one transaction",
                                                          "2 pay now, or guarantee the card",
                                                          "3 confirm; on failure release (saga)",
                                                          "cancel by policy; modify = one tx"],
               "blue", title_size=19, line_size=15)
    idem = box(c, 405, 600, 795, 720, "Idempotency store", ["(guest, key) -> answer; 422 on a new",
                                                            "body, 409 while in progress"], "teal",
               title_size=18, line_size=15)
    sweep = box(c, 405, 750, 795, 840, "Maintenance loop", ["expire holds, deliver events, retry refunds"],
                "purple", title_size=17, line_size=14)
    c.arrow([(web.x1, 235), (api.x0, 235)])
    c.arrow([(cm.x1, 575), (380, 575), (380, 300), (api.x0, 300)], "holds", at=(380, 440), label_size=13)
    c.arrow([(api.cx, api.y1), (api.cx, book.y0)])
    c.arrow([(book.cx, book.y1), (book.cx, idem.y0)], both=True)

    zone(c, 840, 130, 1340, 860, "Source of truth: inventory shards", "green")
    hp = sim["partitioning"]["hotels_per_shard_4"]
    for i in range(4):
        y = 180 + i * 120
        box(c, 870, y, 1310, y + 100, f"Shard {i}: one primary", [f"{hp[i]} hotels: room_inventory, reservations",
                                                                  "CHECK reserved <= rooms + allowance"],
            "green", title_size=17, line_size=14)
    c.text(870, 666, "route: CRC32(hotel_id) -> 64 slots -> slot table", 15, bold=True, color=PAL["green"][0])
    c.text(870, 692, "reservation id = <hotel_id>.R0000001 (carries the shard key)", 14, color=QUIET)
    c.text(870, 718, "conditional UPDATE per night, ordered by night", 14, color=QUIET)
    c.text(870, 744, "a hot hotel can be pinned to its own shard", 14, color=QUIET)
    c.arrow([(book.x1, 430), (870, 430)], "hold / confirm", at=(832, 410), label_size=13)
    c.arrow([(hotel.cx, hotel.y1), (hotel.cx, 848), (855, 848), (855, 650), (870, 650)])

    zone(c, 1360, 130, 1780, 860, "Read side and money", "purple")
    bus = box(c, 1385, 180, 1755, 290, "Inventory events", ["every commit: row + version,", "delivered seconds later"],
              "purple", title_size=18, line_size=15)
    cache = box(c, 1385, 320, 1755, 450, "Availability cache", ["(city, night) -> hotel, room type:",
                                                                "[sellable, rate, version]",
                                                                "older versions ignored"],
                "purple", title_size=18, line_size=15)
    rep = box(c, 1385, 480, 1755, 600, "Reservations replica", ["0.5 s behind; my bookings reads it",
                                                                "unless it lags the guest's last write"],
              "teal", title_size=18, line_size=15)
    pay = box(c, 1385, 630, 1755, 760, "Payment gateway", ["charge, guarantee, refund by key", "status query after "
                                                           "a timeout"], "amber", title_size=18, line_size=15)
    c.arrow([(1310, 230), (bus.x0, 230)], "changes", at=(1345, 210), label_size=13)
    c.arrow([(bus.cx, bus.y1), (bus.cx, cache.y0)])
    c.arrow([(1340, 540), (rep.x0, 540)])
    c.arrow([(book.x1, 520), (830, 520), (830, 800), (1570, 800), (1570, pay.y1)], "pay, refund", at=(1200, 800),
            label_size=13)
    c.arrow([(cache.x0, 385), (1350, 385), (1350, 118), (740, 118), (740, api.y0)], "search reads", at=(1050, 118),
            label_size=13)

    zone(c, 20, 880, 1780, 1284, "Data model (sqlite3 per shard) and API", "gray")
    y = 925
    for name in ("room_inventory", "reservations", "hotels", "room_types"):
        t = inv["tables"][name]
        cols = ", ".join(t["columns"])
        c.text(45, y, f"{name}", 16, bold=True, color=PAL["green"][0])
        c.text(230, y, f"key ({', '.join(t['primary_key'])})", 15, bold=True)
        y = _lines(c, 230, y + 24, [cols], size=14, step=20, width=830) + 8
    c.text(45, y + 4, "indexes: " + ", ".join(inv["indexes"]) + "; UNIQUE (guest_id, idem_key)", 15, color=INK)
    plans = inv["query_plans"]
    y2 = 925
    c.text(1110, y2, "Query plans (EXPLAIN QUERY PLAN)", 16, bold=True, color=PAL["blue"][0])
    for q, plan in plans.items():
        y2 += 28
        c.text(1110, y2, q, 14, bold=True)
        for p in plan:
            y2 = _lines(c, 1130, y2 + 20, [p], size=13, step=18, width=630) - 18
    c.text(1110, y2 + 40, "API", 16, bold=True, color=PAL["blue"][0])
    _lines(c, 1110, y2 + 66, ["GET /search, GET /hotels/{id}/availability, POST /reservations (Idempotency-Key), "
                              "POST /holds, POST /reservations/{id}/confirm|cancel|modify, "
                              "GET /guests/{id}/reservations, GET /admin/audit, /health, /metrics"],
           size=14, step=20, width=650)
    legend(c, [("blue", "API and booking"), ("green", "inventory (strong)"), ("purple", "search (eventual)"),
               ("teal", "idempotency, replica"), ("amber", "money and channels"), ("gray", "outside"),
               ("arrow", "call or event")])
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
    c.text(bx + 14, y1 - 200, f"best: allowance {b['allowance']}, net {_money(b['net_cents'])}", 14, bold=True,
           color=PAL["green"][0])
    c.text(bx + 14, y1 - 176, f"{b['expected_walks']} walks per night, P(any walk) {b['p_any_walk']:.0%}", 13,
           color=QUIET)
    c.text(40, y0 - 4, _money(hi), 12, color=QUIET)
    c.text(40, y1 - 16, _money(lo), 12, color=QUIET)
    c.text(x0, y1 + 40, "rooms sold beyond capacity (allowance); line: expected net revenue per night; red "
                        "bars: expected walks", 13, color=QUIET)
    mc = ob["monte_carlo"]
    c.text(40, 1050, f"Monte Carlo through the store: sold {mc['sold']}, the next sale refused by the CHECK; "
                     f"mean walks {mc['mean_walks']} over {mc['nights']:,} nights.", 14, color=INK)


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
    zone(c, 20, 130, 880, 620, "1. Holiday weekend load test (virtual clock, 40 to 160 req/s)", "blue")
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
        y = 690 + i * 56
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
    c.text(40, 1080, "walked = sold on an OTA after the last room went, because its copy was behind", 13,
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
