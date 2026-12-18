"""Diagrams of system-design/full-systems/ticket-booking (Java 21).

architecture: buyers, bots and offline gate scanners; the edge (waiting room for hot shows,
              per-user limits, priority shedding); the catalogue, the seat map cache with its
              change feed, the hold service partitioned by show (a hot show pinned and split by
              section), the booking saga, the ticket signer, the inventory database sharded by
              region and the payment provider; plus the data model and the API.
algorithms:   (1) five ways to hold a seat under a 10,000 per second rush; (2) the hold expiry
              against a slow payment, with the fix and two bugs; (3) the booking saga and what
              the gate scanner decides offline; (4) the orphan seat rule on one row.
scaling:      (1) the flash sale on a virtual clock, one row per configuration; (2) seats sold
              over time; (3) a hot show on a shared node, its own node and split by section;
              (4) the failure runs (hold node crash, database failover, payment outage).

Every number drawn is read from full-systems/ticket-booking/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "full-systems/ticket-booking"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _n(v):
    return f"{v:,}"


def _ms(v):
    if v >= 100:
        return f"{v:,.0f} ms"
    if v >= 10:
        return f"{v:.1f} ms"
    return f"{v:.2f} ms"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    cat = golden(PATTERN, "seat_map_and_orphans.json")
    part = golden(PATTERN, "partitioning.json")
    load = golden(PATTERN, "load_test.json")
    w = load["workload"]
    c = Canvas(1230, "Ticket booking: strong seat inventory, eventual seat maps, a gate that works offline",
               "full-systems/ticket-booking/ (Java 21). A seat is decided by one hold node and one conditional "
               "write; everything a buyer only looks at may be a second old.")

    zone(c, 20, 130, 330, 860, "Clients", "gray")
    buyers = box(c, 40, 180, 310, 300, "Buyers", ["web and app: browse,", "pick seats, pay"], "gray",
                 title_size=19, line_size=15)
    bots = box(c, 40, 330, 310, 450, "Bots and scalpers", ["many accounts,", "few IP addresses"], "red",
               title_size=18, line_size=15)
    gates = box(c, 40, 640, 310, 820, "Gate scanners", ["verify the signed QR", "offline (Ed25519 key);",
                                                        "sync revocations", "and scans later"], "teal",
                title_size=18, line_size=15)

    zone(c, 350, 130, 760, 860, "Edge", "blue")
    room = box(c, 375, 180, 735, 330, "Waiting room (hot shows)", [f"admit {w['admitPerSec']:,.0f} per second,",
                                                                    f"at most {_n(w['maxActive'])} shopping;",
                                                                    "HMAC admission token per user"],
               "purple", title_size=18, line_size=15)
    api = box(c, 375, 370, 735, 560, "HTTP API (port 18143)", ["per-user token bucket (429)",
                                                                "priority shedding: browse first,",
                                                                "then queue, checkout last (503)",
                                                                "X-Request-Id, JSON logs, /metrics"],
              "blue", title_size=19, line_size=15)
    cache = box(c, 375, 600, 735, 760, "Seat map cache", ["snapshot per show, TTL 1 s;",
                                                           "change feed: GET ...?since=V",
                                                           "(410 when too far behind)"],
                "purple", title_size=18, line_size=15)
    c.arrow([(buyers.x1, 240), (api.x0, 410)])
    c.arrow([(bots.x1, 390), (api.x0, 470)])
    c.arrow([(buyers.x1, 200), (room.x0, 220)], "hot show", at=(343, 178), label_size=13)
    c.arrow([(room.cx, room.y1), (room.cx, api.y0)], "token", at=(620, 350), label_size=13)
    c.arrow([(api.cx, api.y1), (api.cx, cache.y0)], "browse", at=(620, 580), label_size=13)

    zone(c, 780, 130, 1290, 860, "Services", "green")
    catalogue = box(c, 805, 180, 1265, 290, "Catalogue",
                    [f"{len(cat['catalog']['cities'])} cities, {cat['catalog']['venues']} venues, "
                     f"{cat['catalog']['shows']} shows", "read-mostly, cached everywhere"],
                    "gray", title_size=18, line_size=15)
    holds = box(c, 805, 320, 1265, 520, "Hold service", [f"show -> {part['placement']['partitions']} partitions "
                                                         "-> hold nodes",
                                                         "SET seat NX PX 10 min: one owner per seat",
                                                         "orphan rule, 6 seats per person",
                                                         "reaper publishes expiries; replica optional",
                                                         "hot show: own nodes, split by section"],
                  "green", title_size=19, line_size=15)
    saga = box(c, 805, 560, 1265, 740, "Booking saga", ["1 extend the hold for the payment window",
                                                        "2 pay with an idempotency key",
                                                        "3 confirm only if the token still owns",
                                                        "   the seats, else refund",
                                                        "4 issue one signed ticket per seat"],
               "blue", title_size=19, line_size=15)
    signer = box(c, 805, 770, 1265, 845, "Ticket signer", ["Ed25519 over the ticket payload"], "teal",
                 title_size=16, line_size=14)
    c.arrow([(api.x1, 420), (holds.x0, 420)], "hold", at=(758, 400), label_size=13)
    c.arrow([(api.x1, 520), (790, 520), (790, 640), (saga.x0, 640)], "book", at=(758, 540), label_size=13)
    c.arrow([(holds.x0 + 30, holds.y1), (holds.x0 + 30, saga.y0)], both=True)
    c.arrow([(holds.x0, 470), (770, 470), (770, 680), (cache.x1, 680)], "deltas", at=(770, 610),
            label_size=13, dash=True)
    c.arrow([(signer.x0, 808), (gates.x1, 730)], "QR in the app", at=(560, 800), label_size=13)

    zone(c, 1310, 130, 1780, 860, "Source of truth and money", "amber")
    shards = part["placement"]["bookingShardByCity"]
    names = sorted(set(shards.values()))
    for i, s in enumerate(names):
        cities = ", ".join(k for k, v in shards.items() if v == s)
        box(c, 1335, 180 + i * 110, 1755, 270 + i * 110, f"Inventory DB: {s}", [f"cities {cities}; sold seats,",
                                                                               "bookings, tickets, payments"],
            "amber", title_size=16, line_size=14)
    db_y = 180 + len(names) * 110
    c.text(1335, db_y + 4, "conditional write: mark SOLD only WHERE status = 'FREE'", 14, bold=True,
           color=PAL["amber"][0])
    c.text(1335, db_y + 30, "UNIQUE (show_id, seat_id) on tickets", 14, color=QUIET)
    c.text(1335, db_y + 54, "synchronous replica: a failover loses no sale", 14, color=QUIET)
    pay = box(c, 1335, 660, 1755, 800, "Payment provider", ["charge by idempotency key,",
                                                            "status by key after a timeout,", "refund"],
              "amber", title_size=18, line_size=15)
    c.arrow([(saga.x1, 600), (1300, 600), (1300, 300), (1335, 300)], "sold", at=(1300, 450), label_size=13)
    c.arrow([(saga.x1, 720), (pay.x0, 720)], "pay, refund", at=(1300, 700), label_size=13)

    zone(c, 20, 880, 1780, 1150, "Data model (one database per region, keyed by show) and API", "gray")
    tables = [
        ("shows", "key (show_id)", "event_id, venue_id, screen_id, city, starts_at, hot; index (city, starts_at)"),
        ("show_seats", "key (show_id, seat_id)", "status FREE|SOLD, booking_id, version; held seats live "
                                                 "in the hold service, not here"),
        ("bookings", "key (booking_id)", "user_id, show_id, seats, amount, status, hold_token; UNIQUE (user_id, "
                                         "idempotency_key); index (user_id, created_at)"),
        ("payments", "key (payment_id)", "booking_id, idempotency_key UNIQUE, status, amount, provider_ref"),
        ("tickets", "key (ticket_id)", "booking_id, show_id, seat_id, signed payload, revoked; "
                                       "UNIQUE (show_id, seat_id)"),
    ]
    y = 925
    for name, key, cols in tables:
        c.text(45, y, name, 16, bold=True, color=PAL["green"][0])
        c.text(190, y, key, 15, bold=True)
        y = _lines(c, 450, y, [cols], size=14, step=20, width=560) + 10
    c.text(1060, 925, "API", 16, bold=True, color=PAL["blue"][0])
    _lines(c, 1060, 953, [
        "GET /cities, /shows?city=, /shows/{id}, /shows/{id}/seats[?since=V]",
        "POST /waiting-room/{id}/join, GET /waiting-room/{id}/status",
        "POST /holds (201, 409 taken, 422 orphan, 429, 403 no token, 503), DELETE /holds/{token}",
        "POST /bookings with Idempotency-Key (201, 402, 409 refunded, 502), GET /bookings/{id}, "
        "POST /bookings/{id}/cancel",
        "POST /gate/verify, /gate/sync; GET /audit, /health, /metrics",
    ], size=14, step=21, width=690)
    legend(c, [("blue", "API and saga"), ("green", "holds (strong)"), ("purple", "eventual or queued"),
               ("amber", "truth and money"), ("teal", "signed tickets"), ("red", "abuse"), ("arrow", "call"), ("dash", "event")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _strategies(c, sh):
    rush = sh["rush"]
    rate = sh["workload"]["rushRatePerSec"]
    zone(c, 20, 130, 880, 610, f"1. Holding a seat: {rate:,.0f} requests per second for "
                               f"{sh['workload']['seats']:,} seats", "amber")
    c.text(40, 178, "p99 to hold (log scale)", 14, bold=True)
    c.text(560, 178, "what went wrong", 14, bold=True)
    lo, hi = math.log10(0.1), math.log10(max(r["p99Ms"] for r in rush))
    for i, r in enumerate(rush):
        y = 210 + i * 66
        bad = r["timeouts"] or r["deadlocks"]
        kind = "red" if bad else ("amber" if r["lateConflicts"] else "green")
        c.text(40, y, r["strategy"], 15, bold=True)
        wbar = max(6, (math.log10(r["p99Ms"]) - lo) / (hi - lo) * 330)
        c.rect(40, y + 24, 40 + wbar, y + 48, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text(50 + wbar, y + 26, _ms(r["p99Ms"]), 14)
        notes = []
        if r["timeouts"]:
            notes.append(f"{_n(r['timeouts'])} lock timeouts")
        if r["deadlocks"]:
            notes.append(f"{_n(r['deadlocks'])} deadlocks")
        if r["peakPoolWait"] > 100:
            notes.append(f"{_n(r['peakPoolWait'])} waiting for a connection")
        if r["lateConflicts"]:
            notes.append(f"{_n(r['lateConflicts'])} lost at commit, retried")
        if not notes:
            notes.append(f"{r['roundTrips']} round trips per hold")
        _lines(c, 560, y + 24, ["; ".join(notes)], size=13, step=18, color=PAL[kind][0] if bad else QUIET,
               width=300)
    c.text(40, 548, "Every strategy sells each seat once; they differ in who waits and for how long.", 14,
           bold=True, color=INK)
    c.text(40, 574, f"At {sh['workload']['steadyRatePerSec']:,} per second all five stay under "
                    f"{max(r['p99Ms'] for r in sh['steady']):.0f} ms p99.", 13, color=QUIET)


def _race(c, bs):
    zone(c, 900, 130, 1780, 610, "2. The hold expires while Ana's bank is still asking for a code", "purple")
    x0, x1 = 990, 1700

    def px(t):
        return x0 + t / 320 * (x1 - x0)
    y = 205
    c.line([(x0, y), (x1, y)], LIGHT, 3)
    marks = [(0, "Ana holds"), (60, "Ana pays"), (240, "hold lapses"), (270, "Ben holds"), (300, "Ana paid"),
             (320, "Ben paid")]
    for i, (t, label) in enumerate(marks):
        x = px(t)
        c.circle(x, y, 6, PAL["purple"][0])
        c.text_c(x, y - 24 if i % 2 == 0 else y + 26, f"{t} s {label}", 12, color=QUIET)
    c.rect(px(60), y + 46, px(240), y + 56, 4, PAL["purple"][1], PAL["purple"][0], 1.5)
    c.text_c((px(60) + px(240)) / 2, y + 72, "hold extended for the payment window", 12, color=QUIET)
    yy = 310
    for v in bs["expiryRace"]:
        fix = v["variant"].startswith("fix")
        bad = v["seatsSoldTwice"] > 0
        kind = "green" if fix else ("red" if bad else "amber")
        c.text(920, yy, v["variant"], 15, bold=True, color=PAL[kind][0])
        chip(c, 920, yy + 26, f"Ana {v['ana'].split(',')[0]}", kind if not fix else "gray", size=13, h=26, pad=8)
        chip(c, 1140, yy + 26, f"Ben {v['ben'].split(',')[0]}", "green" if fix else "gray", size=13, h=26, pad=8)
        chip(c, 1360, yy + 26, f"seats sold twice: {v['seatsSoldTwice']}", "red" if bad else "green", size=13,
             h=26, pad=8)
        yy += 84
    c.text(920, 568, "The fix: confirm checks the hold token; the database write is conditional as a backstop.",
           13, color=INK, bold=True)


def _saga(c, bs):
    zone(c, 20, 630, 880, 1110, "3. The booking saga and the gate", "blue")
    steps = [("hold", "token, TTL"), ("pay", "idempotency key"), ("confirm", "token owns seats?"),
             ("tickets", "signed QR")]
    prev = None
    for i, (t, sub) in enumerate(steps):
        b = box(c, 40 + i * 210, 680, 220 + i * 210, 760, t, [sub], "blue", title_size=17, line_size=13)
        if prev:
            c.arrow([(prev.x1, 720), (b.x0, 720)])
        prev = b
    chip(c, 40, 776, "declined: release seats", "red", size=13, h=26, pad=8)
    chip(c, 250, 776, "timeout: retry same key", "amber", size=13, h=26, pad=8)
    chip(c, 460, 776, "token lost: refund", "red", size=13, h=26, pad=8)
    t = bs["paymentTimeout"]
    _lines(c, 40, 822, [
        f"A payment timeout retried with the same key: {t['paymentAttempts']} attempts, "
        f"{t['chargesForKey']} charge. Without keys: {t['withoutIdempotencyKeys'].split(', ', 1)[1]}.",
    ], size=13, step=19, width=820)
    c.text(40, 870, "Gate scanner, offline, with only the public key:", 14, bold=True)
    for i, s in enumerate(bs["gate"]["scans"][:8]):
        if ":" not in s or s.startswith("booking") or s.startswith("gates sync"):
            continue
        what, verdict = s.rsplit(": ", 1)
        y = 898 + i * 25
        c.text(40, y, what, 13, color=QUIET)
        kind = "green" if verdict == "ADMIT" else ("amber" if verdict.startswith("g1 ADMIT") else "red")
        c.text(640, y, verdict, 13, bold=True, color=PAL[kind][0])
    c.text(40, 1085, "Two gates that never talked can both admit one screenshot; the sync reports it.", 13,
           color=QUIET)


def _orphans(c, so):
    o = so["orphanRule"]
    zone(c, 900, 630, 1780, 1110, "4. The orphan seat rule on row E", "green")
    taken = {"E5", "E10", "E11"}
    blocks = [(1, 4), (5, 14), (15, 18)]
    x = 930
    pos = {}
    for b0, b1 in blocks:
        for n in range(b0, b1 + 1):
            pos[n] = x
            sid = f"E{n}"
            kind = "gray" if sid in taken else "green"
            c.rect(x, 690, x + 34, 724, 6, PAL[kind][1] if kind == "green" else LIGHT, PAL[kind][0], 1.6)
            c.text_c(x + 17, 707, str(n), 12)
            x += 40
        x += 30
    c.text(930, 738, "grey: taken; aisles between E4 and E5, E14 and E15", 13, color=QUIET)
    for i, case in enumerate(o["cases"]):
        sel, verdict = case.split(" -> ")
        y = 780 + i * 34
        ok = verdict == "allowed"
        c.text(930, y, sel, 14, bold=True)
        c.text(1060, y, verdict, 14, color=PAL["green" if ok else "red"][0], bold=not ok)
    _lines(c, 1330, 780, [
        ("Why", INK, True),
        "A single empty seat between taken ones rarely sells, so the hold service refuses a selection "
        "that would strand one (422). Seats at an aisle or next to a taken seat are fine.",
        "The check runs on the hold node, inside the same step that takes the seats.",
    ], size=13, step=19, width=430)


def algorithms() -> Canvas:
    sh = golden(PATTERN, "seat_holds.json")
    bs = golden(PATTERN, "booking_saga.json")
    so = golden(PATTERN, "seat_map_and_orphans.json")
    c = Canvas(1200, "How a seat is sold once: one owner per hold, a token-checked confirm, a signed ticket",
               "full-systems/ticket-booking/ (Java 21). Numbers from seat_holds.json, booking_saga.json and "
               "seat_map_and_orphans.json (virtual clocks, deterministic).")
    _strategies(c, sh)
    _race(c, bs)
    _saga(c, bs)
    _orphans(c, so)
    legend(c, [("green", "correct or fix"), ("red", "bug, timeout or refused"), ("amber", "slower or retried"),
               ("purple", "timeline"), ("blue", "saga step"), ("gray", "taken or neutral"), ("arrow", "next step")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _flash(c, lt):
    w = lt["workload"]
    zone(c, 20, 130, 1780, 520, f"1. Flash sale: {_n(w['people'])} people and {w['bots']} bots for "
                                f"{_n(w['seats'])} seats (virtual clock)", "blue")
    cols = [(40, "configuration"), (330, "seats sold"), (500, "90% sold at"), (680, "arrival order kept"),
            (900, "bots' share"), (1060, "people shown a gone seat"), (1340, "checkout p99"),
            (1520, "peak requests/s")]
    for x, label in cols:
        c.text(x, 180, label, 14, bold=True)
    res = lt["results"]
    for i, r in enumerate(res):
        y = 216 + i * 56
        last = i == len(res) - 1
        c.text(40, y, r["config"], 15, bold=True, color=PAL["green"][0] if last else INK)
        c.text(330, y, _n(r["seatsSold"]), 15)
        c.text(500, y, f"{r['sold90Sec']:.0f} s", 15)
        okw = r["orderKeptPct"] / 100 * 150
        c.rect(680, y + 2, 680 + okw, y + 20, 5, PAL["green"][1], PAL["green"][0], 1.5)
        c.text(840, y, f"{r['orderKeptPct']:.0f}%", 14)
        c.text(900, y, f"{r['botSeatPct']:.1f}%", 15, color=PAL["red"][0] if r["botSeatPct"] > 5 else INK,
               bold=r["botSeatPct"] > 5)
        c.text(1060, y, _n(r["peopleShownAGoneSeat"]), 15)
        c.text(1340, y, _ms(r["checkoutP99Ms"]), 15, color=PAL["red"][0] if r["checkoutP99Ms"] > 100 else INK,
               bold=r["checkoutP99Ms"] > 100)
        c.text(1520, y, _n(r["peakRequestsPerSec"]), 15)
    c.text(40, 500 - 24, "Each row adds one defence to the row above. Seats sold twice and paid bookings without "
                         "tickets: 0 in every row.", 14, bold=True, color=INK)


def _curves(c, lt):
    zone(c, 20, 540, 880, 1110, "2. Seats sold over time (minutes after the sale opens)", "green")
    marks = lt["timelineMarksSec"]
    res = lt["results"]
    seats = lt["workload"]["seats"]
    x0, x1, y0, y1 = 110, 840, 600, 980
    c.line([(x0, y1), (x1, y1)], LIGHT, 2)
    c.line([(x0, y0), (x0, y1)], LIGHT, 2)
    xs = [0] + marks
    top = math.sqrt(xs[-1])

    def px(t):
        return x0 + math.sqrt(t) / top * (x1 - x0)

    def py(v):
        return y1 - v / seats * (y1 - y0)
    for t in xs:
        c.line([(px(t), y1), (px(t), y1 + 6)], LIGHT, 1.5)
        c.text_c(px(t), y1 + 20, f"{t // 60}:{t % 60:02d}", 12, color=QUIET)
    for v in (0, seats // 2, seats):
        c.text(36, py(v) - 9, f"{v // 1000}k" if v else "0", 12, color=QUIET)
        c.line([(x0, py(v)), (x1, py(v))], (235, 238, 242), 1)
    colours = ["red", "amber", "purple", "blue", "green"]
    for r, col in zip(res, colours):
        pts = [(px(0), py(0))] + [(px(t), py(v)) for t, v in zip(marks, r["soldAt"])]
        c.line(pts, PAL[col][0], 3)
    for i, (r, col) in enumerate(zip(res, colours)):
        y = 1016 + (i // 3) * 28
        x = 40 + (i % 3) * 280
        c.line([(x, y + 9), (x + 30, y + 9)], PAL[col][0], 4)
        c.text(x + 38, y, r["config"], 13, color=QUIET)
    c.text(x0 + 10, y0 - 26, "square-root time axis", 12, color=QUIET)


def _hot(c, part):
    zone(c, 900, 540, 1780, 820, "3. A hot show next to ordinary shows", "amber")
    rows = part["hotShowQueues"]["rows"]
    c.text(920, 588, "placement", 14, bold=True)
    c.text(1240, 588, "hot show p99", 14, bold=True)
    c.text(1430, 588, "other shows p99", 14, bold=True)
    c.text(1620, 588, "node load", 14, bold=True)
    for i, r in enumerate(rows):
        y = 622 + i * 40
        c.text(920, y, r["placement"], 14, bold=True)
        hot_bad = r["hotP99Ms"] > 50
        other_bad = r["otherShowsP99Ms"] > 50
        c.text(1240, y, _ms(r["hotP99Ms"]), 14, color=PAL["red" if hot_bad else "green"][0], bold=True)
        c.text(1430, y, _ms(r["otherShowsP99Ms"]), 14, color=PAL["red" if other_bad else "green"][0], bold=True)
        c.text(1620, y, f"{r['busiestNodeLoad']:.2f}", 14, color=PAL["red"][0] if r["busiestNodeLoad"] > 1 else INK)
    _lines(c, 920, 750, [
        "Pinning protects the other shows; only splitting the hot show by section gives it enough nodes. "
        "A hold may not cross sections then.",
    ], size=13, step=19, width=840)


def _failures(c, fc):
    zone(c, 900, 840, 1780, 1110, "4. Failure runs", "red")
    rows = []
    for r in fc["holdNodeCrash"]:
        rows.append((f"hold node crash, {'with' if r['replica'] else 'no'} replica",
                     f"{r['holdsLost']} holds lost, {r['refunded']} refunded, {r['seatsSoldTwice']} sold twice",
                     r["holdsLost"] > 0))
    for r in fc["databaseFailover"]:
        rows.append((f"database failover, {r['replication'].lower()} replica",
                     f"{r['writesLost']} writes lost, {r['seatsWithTwoValidTickets']} seats with two valid tickets",
                     r["seatsWithTwoValidTickets"] > 0))
    for r in fc["paymentOutage"]["cases"]:
        label = "payment lost before charging" if not r["charged"] else "charged, first answer lost"
        rows.append((label, f"{r['status']}, charged {str(r['charged']).lower()}", False))
    for i, (label, result, bad) in enumerate(rows):
        y = 886 + i * 34
        c.text(920, y, label, 14)
        chip(c, 1300, y - 4, result, "red" if bad else "green", size=13, h=26, pad=8)


def scaling() -> Canvas:
    lt = golden(PATTERN, "load_test.json")
    part = golden(PATTERN, "partitioning.json")
    fc = golden(PATTERN, "failures_and_consistency.json")
    c = Canvas(1200, "Ticket booking at scale: a flash sale, a hot show, failures that must not sell twice",
               "full-systems/ticket-booking/ (Java 21). Numbers from load_test.json, partitioning.json and "
               "failures_and_consistency.json (virtual clocks, deterministic).")
    _flash(c, lt)
    _curves(c, lt)
    _hot(c, part)
    _failures(c, fc)
    legend(c, [("green", "fix or healthy"), ("red", "slow, unfair or lost"), ("amber", "hot show"),
               ("blue", "flash sale"), ("gray", "panel 2: one line colour per configuration")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}
