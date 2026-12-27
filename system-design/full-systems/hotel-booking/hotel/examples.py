"""The six worked examples. Each returns plain data (stored in ``tests/regression/golden/``).

1. :func:`inventory_model`: the tables, keys and indexes; the CHECK
   constraint; the partial multi-night booking bug and its fix.
2. :func:`last_room` (in :mod:`hotel.contention`): two guests, one room,
   four concurrency strategies, then measured under contention.
3. :func:`overbooking` (in :mod:`hotel.overbooking`): revenue against walks.
4. :func:`search_cache`: search cost on the shards and on the cache, a
   stale cache failing bookings at confirm time, reordered events, and
   read-your-writes for "my bookings".
5. :func:`channels` (in :mod:`hotel.channels`): the oversell window and its fixes.
6. :func:`booking_flow`: hold, pay now or at the hotel, idempotency keys,
   compensation, hold expiry, the cancellation policy, date changes.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools

from hotel.booking import BookingConfig, BookingService
from hotel.channels import channels_example
from hotel.clock import FakeClock
from hotel.contention import last_room as _last_room
from hotel.inventory import InventoryStore, SoldOut
from hotel.model import days_between
from hotel.overbooking import overbooking_example
from hotel.payments import FakePaymentGateway
from hotel.search import AvailabilityCache, EventBus
from hotel.sharding import ShardedInventory
from hotel.simulation import SimConfig, build_world, run

STD = {"room_type": "std", "name": "Standard double", "max_guests": 2, "base_rate_cents": 16_000}


def _hotel(store: InventoryStore, hotel_id: str = "lis-007", rooms: int = 10, pct: int = 0, city: str = "lisbon",
           first: str = "2027-04-29", n: int = 5) -> None:
    store.add_hotel(hotel_id, city, "Hotel Alfama", 4, [{**STD, "rooms": rooms, "overbook_pct": pct}], first, n)


def _days(a: str, b: str) -> int:
    return days_between(a, b)


def _fill(store: InventoryStore, check_in: str, check_out: str, n: int, prefix: str = "other") -> None:
    """Sell ``n`` rooms to other guests (real reservations, so the audit stays clean)."""
    for i in range(n):
        rid = f"lis-007.X{prefix}{check_in}{i}"
        store.hold({"reservation_id": rid, "guest_id": f"{prefix}-{i}", "hotel_id": "lis-007", "room_type": "std",
                    "check_in": check_in, "check_out": check_out, "rooms": 1, "hold_expires_at": None,
                    "created_at": 0.0})
        store.confirm(rid, "pay_at_hotel", 0, 0.0)


# ---------------------------------------------------------------------------
# 1. the data model
# ---------------------------------------------------------------------------
def inventory_model() -> dict:
    store = InventoryStore()
    _hotel(store, rooms=10, pct=10)
    tables = {}
    for t in ("hotels", "room_types", "room_inventory", "reservations"):
        cols = store.conn.execute(f"PRAGMA table_info({t})").fetchall()
        tables[t] = {"columns": [c["name"] for c in cols],
                     "primary_key": [c["name"] for c in sorted(cols, key=lambda c: c["pk"]) if c["pk"]]}
    indexes = [r["name"] for r in store.conn.execute(
        "SELECT name FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_autoindex%' ORDER BY name")]
    plans = {
        "hold: UPDATE one night": store.explain(
            "UPDATE room_inventory SET total_reserved = total_reserved + 1 WHERE hotel_id = ? AND room_type = ? "
            "AND night = ? AND total_reserved + 1 <= total_inventory + overbook_allowance",
            ("lis-007", "std", "2027-04-30")),
        "search: one city, three nights": store.explain(
            "SELECT i.hotel_id FROM hotels h JOIN room_inventory i ON i.hotel_id = h.hotel_id "
            "WHERE h.city = ? AND i.night >= ? AND i.night <= ?", ("lisbon", "2027-04-30", "2027-05-02")),
        "my bookings": store.explain("SELECT * FROM reservations WHERE guest_id = ? ORDER BY check_in", ("g1",)),
        "hold sweeper": store.explain("SELECT reservation_id FROM reservations WHERE status = 'held' "
                                      "AND hold_expires_at <= ?", (0,)),
    }
    row = store.night_row("lis-007", "std", "2027-04-30")
    store.raw_increment("lis-007", "std", "2027-04-30", 11)  # up to the limit: 10 rooms + 1 allowed
    try:
        store.raw_increment("lis-007", "std", "2027-04-30", 1)
        check = "accepted (bug)"
    except Exception as err:  # noqa: BLE001
        check = f"{type(err).__name__}: {err}"

    def partial(fixed: bool) -> dict:
        s = InventoryStore()
        _hotel(s, rooms=2)
        _fill(s, "2027-05-01", "2027-05-02", 2)  # Saturday is sold out
        if fixed:
            try:
                s.reserve_nights_atomic("lis-007", "std", "2027-04-30", "2027-05-03")
                out = {"reserved": "all"}
            except SoldOut as err:
                out = {"reserved": [], "failed": err.night}
        else:
            out = s.reserve_nights_one_by_one("lis-007", "std", "2027-04-30", "2027-05-03")
        a = s.audit()
        out.update({"friday_reserved": s.night_row("lis-007", "std", "2027-04-30")["total_reserved"],
                    "drift_nights": a["drift"]})
        return out

    return {"tables": tables, "indexes": indexes, "query_plans": plans,
            "row_example": {k: row[k] for k in ("hotel_id", "room_type", "night", "total_inventory",
                                                "overbook_allowance", "total_reserved", "rate_cents", "version")},
            "check_constraint": {"limit": 11, "next_increment": check},
            "multi_night": {"stay": "2027-04-30 to 2027-05-03 (Fri, Sat, Sun), Saturday sold out",
                            "one night per transaction (bug)": partial(False),
                            "every night in one transaction": partial(True)}}


# ---------------------------------------------------------------------------
# 2 and 3 live in their own modules
# ---------------------------------------------------------------------------
def last_room() -> dict:
    return _last_room()


def overbooking() -> dict:
    return overbooking_example()


# ---------------------------------------------------------------------------
# 4. search, cache staleness, read-your-writes
# ---------------------------------------------------------------------------
def search_cache() -> dict:
    stay = ("2027-04-30", "2027-05-03")
    cost = []
    for shards in (1, 4):
        inv = ShardedInventory(shards)
        build_world(inv)
        res, scanned = inv.search_city("lisbon", *stay)
        cost.append({"where": f"inventory DB, {shards} shard{'s' if shards > 1 else ''}", "results": len(res),
                     "shards_asked": len(scanned), "rows_read": sum(scanned), "rows_per_shard": scanned})
    cache = AvailabilityCache()
    cache.load(inv.stores)
    res, touched = cache.search("lisbon", *stay)
    cost.append({"where": "availability cache (city, night)", "results": len(res), "shards_asked": 0,
                 "rows_read": touched, "rows_per_shard": []})

    short = dict(duration_s=30.0, ramp=(5.0, 8.0, 22.0, 25.0), event_window=(6.0, 24.0), peak_rate=120.0,
                 duplicate_rate=0.0, payment_timeout_rate=0.0)
    lag_runs = []
    for lag, repair in ((0.0, False), (2.0, False), (10.0, False), (60.0, False), (10.0, True)):
        r = run(SimConfig(f"lag {lag:g} s" + (", read repair" if repair else ""), event_lag_s=lag,
                          read_repair=repair, **short))
        c = r["counts"]
        lag_runs.append({"name": r["name"], "event_lag_s": lag, "read_repair": repair, "reservations": c["reservations"],
                         "confirmed": c["confirmed"], "sold_out": c["sold_out"],
                         "sold_out_stale_cache": c["sold_out_stale_cache"],
                         "stale_share": round(c["sold_out_stale_cache"] / max(1, c["reservations"]), 4)})

    # reordered events: version 2 arrives before version 1
    events = [{"city": "lisbon", "hotel_id": "lis-007", "room_type": "std", "night": "2027-05-01", "sellable": 1,
               "rate_cents": 20_000, "version": 1},
              {"city": "lisbon", "hotel_id": "lis-007", "room_type": "std", "night": "2027-05-01", "sellable": 0,
               "rate_cents": 20_000, "version": 2}]
    reorder = {}
    for versioned in (True, False):
        c = AvailabilityCache(versioned=versioned)
        c.apply(events[1])
        c.apply(events[0])
        reorder["versioned" if versioned else "last write wins"] = {
            "delivered": "version 2 (0 left), then version 1 (1 left)",
            "cache_shows": c.entry("lisbon", "2027-05-01", "lis-007", "std")[0], "truth": 0}

    # read-your-writes for my bookings
    clock = FakeClock(100.0)
    inv = ShardedInventory(2)
    _hotel(inv.for_hotel("lis-007"))
    svc = BookingService(inv, clock, config=BookingConfig(replica_lag_s=0.5))
    body = {"guest_id": "ana", "hotel_id": "lis-007", "room_type": "std", "check_in": "2027-04-30",
            "check_out": "2027-05-02", "payment": {"mode": "pay_at_hotel", "card": "tok_visa"}}
    booked = svc.reserve(body, "ryw-1")
    ryw = []
    for dt in (0.0, 0.2, 0.6):
        clock.set(100.0 + dt)
        for mode in ("replica", "read_your_writes"):
            out = svc.my_bookings("ana", mode)
            ryw.append({"t_after_booking_s": dt, "consistency": mode, "answered_by": out["source"],
                        "bookings_seen": len(out["reservations"])})
    return {"search_cost": cost, "stale_cache": lag_runs, "reordered_events": reorder,
            "read_your_writes": {"reservation": booked.body["reservation_id"], "replica_lag_s": 0.5, "reads": ryw}}


# ---------------------------------------------------------------------------
# 5
# ---------------------------------------------------------------------------
def channels() -> dict:
    return channels_example()


# ---------------------------------------------------------------------------
# 6. the booking flow
# ---------------------------------------------------------------------------
def booking_flow() -> dict:
    clock = FakeClock(0.0)
    today = {"d": "2027-04-20"}
    inv = ShardedInventory(4)
    _hotel(inv.for_hotel("lis-007"), rooms=4, n=7)
    pay = FakePaymentGateway(seed=3)
    svc = BookingService(inv, clock, payments=pay, today=lambda: today["d"],
                         config=BookingConfig(hold_ttl_s=600.0, free_cancel_days=3))

    def body(guest: str, mode: str = "pay_now", card: str = "tok_visa", ci: str = "2027-04-30",
             co: str = "2027-05-02", rooms: int = 1) -> dict:
        return {"guest_id": guest, "hotel_id": "lis-007", "room_type": "std", "check_in": ci, "check_out": co,
                "rooms": rooms, "payment": {"mode": mode, "card": card}}

    def sellable(night: str = "2027-04-30") -> int:
        r = inv.for_hotel("lis-007").night_row("lis-007", "std", night)
        return r["total_inventory"] + r["overbook_allowance"] - r["total_reserved"]

    steps = []

    def step(what: str, res) -> dict:
        b = res.body
        steps.append({"step": what, "status": res.status, "replayed": res.replayed,
                      "result": b.get("error") or b.get("status"), "reservation": b.get("reservation_id"),
                      "amount_cents": b.get("amount_cents"), "charged_cents": b.get("charged_cents"),
                      "sellable_friday_after": sellable()})
        return b

    a = step("ana: pay now, key k-ana", svc.reserve(body("ana"), "k-ana"))
    step("ana: same request again (client retry)", svc.reserve(body("ana"), "k-ana"))
    step("ana: same key, 2 rooms (another body)", svc.reserve(body("ana", rooms=2), "k-ana"))
    b = step("ben: pay at the hotel (card guaranteed)", svc.reserve(body("ben", "pay_at_hotel"), "k-ben"))
    step("cleo: card declined (hold released)", svc.reserve(body("cleo", card="tok_declined"), "k-cleo"))
    held, _ = svc.hold(body("dan"), None)
    pay.fail_next(1, processed=True)  # the charge goes through, the answer is lost
    paid = svc.pay(held, "pay_now", "tok_visa")
    svc.confirm(held, "pay_now", paid.charged_cents)
    blind = FakePaymentGateway(idempotent=False)
    blind_svc = BookingService(inv, clock, payments=blind, today=lambda: today["d"],
                               config=BookingConfig(status_query=False))
    blind_svc._ids = itertools.count(900)  # its own id range, same database
    held2, _ = blind_svc.hold(body("dora", ci="2027-05-01", co="2027-05-02"), None)
    blind.fail_next(1, processed=True)
    blind_svc.pay(held2, "pay_now", "tok_visa")
    timeout = {"status_query_and_same_key": {
                   "attempts": paid.attempts, "timeouts": paid.timeouts,
                   "found_by_status_query": paid.found_by_status_query,
                   "charges": sum(1 for r in pay.records if r["ref"] == held["reservation_id"]),
                   "charged_cents": pay.net_for(held["reservation_id"])},
               "blind_retry_gateway_without_keys": {
                   "charges": sum(1 for r in blind.records if r["ref"] == held2["reservation_id"]),
                   "charged_cents": blind.net_for(held2["reservation_id"]),
                   "amount_cents": held2["amount_cents"], "double_charges": blind.double_charges()}}
    blind_svc.compensate(held2, "example")  # clean up: gives the room and one of the two charges back
    step("eva: the last room", svc.reserve(body("eva"), "k-eva"))
    step("fay: the same stay, nothing left", svc.reserve(body("fay"), "k-fay"))

    # a hold that nobody confirms
    expiry_store_before = sellable("2027-05-02")
    h = svc.create_hold(body("finn", ci="2027-05-02", co="2027-05-03"), "k-finn").body
    during = sellable("2027-05-02")
    clock.advance(601)
    swept = svc.expire_holds()
    late = svc.confirm_hold(h["reservation_id"], {"mode": "pay_now", "card": "tok_visa"})
    expiry = {"sellable_before": expiry_store_before, "while_held": during, "swept": swept,
              "sellable_after_sweep": sellable("2027-05-02"), "late_confirm": late.status,
              "late_confirm_error": late.body.get("error")}

    # cancellation policy: one-night stays on Sunday 2 May, each cancelled on a different day
    policy = []
    for i, (d, mode) in enumerate((("2027-04-20", "pay_now"), ("2027-04-29", "pay_now"), ("2027-04-30", "pay_now"),
                                   ("2027-04-30", "pay_at_hotel"), ("2027-05-02", "pay_now"),
                                   ("2027-05-03", "pay_now"))):
        today["d"] = "2027-04-20"
        who = f"guest-{i + 1}"
        made = svc.reserve(body(who, mode, ci="2027-05-02", co="2027-05-03"), f"k-{who}").body
        today["d"] = d
        res = svc.cancel(made["reservation_id"])
        out = res.body
        policy.append({"cancelled_on": d, "check_in": "2027-05-02", "payment": mode,
                       "days_before": _days(d, "2027-05-02"),
                       "status": res.status, "rule": out.get("rule") or out.get("error"),
                       "paid_cents": made["charged_cents"], "fee_cents": out.get("fee_cents"),
                       "refund_cents": out.get("refund_cents", 0),
                       "net_charged_cents": pay.net_for(made["reservation_id"])})
    today["d"] = "2027-04-20"

    # modifications: a confirmed Sunday night, made longer, then moved onto a full night
    mod = []
    r = svc.reserve(body("lea", ci="2027-05-02", co="2027-05-03"), "k-lea").body
    res = svc.modify(r["reservation_id"], "2027-05-02", "2027-05-04")
    mod.append({"change": "lea: Sun -> Sun and Mon", "status": res.status, "result": res.body.get("error")
                or "changed", "amount_cents": res.body.get("amount_cents"),
                "booking_after": "2027-05-02 to 2027-05-04, confirmed",
                "net_charged_cents": pay.net_for(r["reservation_id"])})
    _fill(inv.for_hotel("lis-007"), "2027-05-04", "2027-05-05", sellable("2027-05-04"))  # Tuesday sells out
    res = svc.modify(r["reservation_id"], "2027-05-03", "2027-05-05")
    row = inv.for_reservation(r["reservation_id"]).reservation(r["reservation_id"])
    mod.append({"change": "lea: move to Mon and Tue (Tuesday full)", "status": res.status,
                "result": res.body.get("error"), "amount_cents": row["amount_cents"],
                "booking_after": f"{row['check_in']} to {row['check_out']}, {row['status']}",
                "net_charged_cents": pay.net_for(r["reservation_id"])})

    # the bug: a date change as two separate operations, in a one-room hotel; Sunday is free
    def one_room() -> InventoryStore:
        st = InventoryStore()
        _hotel(st, rooms=1)
        st.hold({"reservation_id": "lis-007.R1", "guest_id": "mia", "hotel_id": "lis-007", "room_type": "std",
                 "check_in": "2027-04-30", "check_out": "2027-05-02", "rooms": 1, "hold_expires_at": None,
                 "created_at": 0.0})
        st.confirm("lis-007.R1", "pay_at_hotel", 0, 0.0)
        return st

    s2 = one_room()
    s2.release("lis-007.R1", "cancelled")                                    # 1: cancel Fri and Sat
    _fill(s2, "2027-05-01", "2027-05-02", 1, "max")                          # max books Saturday meanwhile
    try:
        s2.reserve_nights_atomic("lis-007", "std", "2027-05-01", "2027-05-03")  # 2: book Sat and Sun
        second = "booked"
    except SoldOut as err:
        second = f"sold out ({err.night})"
    mod.append({"change": "mia, bug: cancel Fri+Sat, then book Sat+Sun (two operations)", "status": None,
                "result": f"Saturday taken in between, new dates {second}", "amount_cents": None,
                "booking_after": "none: the old booking is already cancelled", "net_charged_cents": None})
    s3 = one_room()
    s3.modify("lis-007.R1", "2027-05-01", "2027-05-03")
    _fill_ok = True
    try:
        _fill(s3, "2027-05-01", "2027-05-02", 1, "max")
    except SoldOut:
        _fill_ok = False
    row = s3.reservation("lis-007.R1")
    mod.append({"change": "mia, fix: the same change in one transaction", "status": 200,
                "result": "changed; max then finds Saturday " + ("free (bug)" if _fill_ok else "sold out"),
                "amount_cents": row["amount_cents"], "booking_after": f"{row['check_in']} to {row['check_out']}, "
                f"{row['status']}", "net_charged_cents": None})
    return {"steps": steps, "payment_timeout": timeout, "hold_expiry": expiry, "cancellation_policy": policy,
            "policy": {"free_until_days_before": 3, "then": "one night"}, "modifications": mod,
            "audit": svc.audit(), "ben": {"payment_mode": b["payment_mode"], "charged_cents": b["charged_cents"]}}
