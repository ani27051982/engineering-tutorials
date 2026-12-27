"""The deterministic load test: a holiday weekend demand spike on a virtual clock.

A discrete-event simulation drives the **real** code (the sharded sqlite3
inventory, the booking service with its idempotency store and payment
retries, the availability cache and its event bus) with a modelled
workload; only time is modelled. Same numbers on every machine.

The world: one city, 100 hotels with a standard and a suite room type,
the nights of Friday 30 April to Sunday 2 May 2027 (a long weekend), 5%
overbooking on standard rooms. Three large hotels next to a stadium are the
event's hot hotels; with four shards, all three hash to the same shard.

The workload, 60 seconds: 40 arrivals/s, ramping from 10 s to 15 s up to
160 arrivals/s, held until 45 s, back to 40 by 50 s. An arrival is a city
search (60%), a hotel page that reads exact availability from the hotel's
shard (10%), a booking session (24%: a search, a few seconds of thinking,
then ``POST /reservations``: hold, payment, confirm), a cancellation (4%) or
a date change (2%). From 12 s to 48 s, half of the booking sessions and
60% of the hotel pages are for the three stadium hotels. Payments take 80
to 250 ms and 2% of them time out after 1 s; 3% of booking requests are
sent twice by the client (a retry after its own timeout).

Cost model (per shard, one database primary that serialises its work,
FIFO): 1 ms per statement plus 0.01 ms per inventory row scanned. A hold is
``nights + 4`` statements, a confirmation 4, a cancellation ``nights + 4``,
a date change ``2 x nights + 4``, a hotel page 1 plus its rows, a city
search on the database 1 statement **per shard** plus the rows that shard
scans. The search cache tier has 4 servers at 0.3 ms plus 0.001 ms per
entry read. A request that waited more than 2 s for a shard is shed (503).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
from dataclasses import asdict, dataclass, field

from hotel.booking import BookingConfig, BookingService
from hotel.clock import FakeClock
from hotel.inventory import SoldOut
from hotel.metrics import Histogram
from hotel.model import fingerprint, nights
from hotel.payments import Declined, FakePaymentGateway, PaymentUnavailable
from hotel.search import AvailabilityCache, EventBus, stale_entries
from hotel.sharding import ShardedInventory, slot_of

CITY = "lisbon"
FIRST_NIGHT = "2027-04-29"
LOADED_NIGHTS = 5
TODAY = "2027-04-20"
STAYS = [("2027-04-30", "2027-05-02"), ("2027-04-30", "2027-05-03"), ("2027-05-01", "2027-05-03"),
         ("2027-04-30", "2027-05-01"), ("2027-05-01", "2027-05-02"), ("2027-05-02", "2027-05-03")]
STAY_WEIGHTS = [30, 25, 15, 12, 12, 6]


@dataclass
class SimConfig:
    """One run of the holiday-weekend load test."""

    name: str
    shards: int = 4
    search: str = "cache"  # "db" (scatter-gather on the shards) or "cache"
    event_lag_s: float = 2.0
    event_jitter_s: float = 0.0
    versioned_cache: bool = True
    read_repair: bool = False
    spread_hot: bool = False
    use_idempotency: bool = True
    gateway_idempotent: bool = True
    status_query: bool = True
    duration_s: float = 60.0
    base_rate: float = 40.0
    peak_rate: float = 160.0
    ramp: tuple = (10.0, 15.0, 45.0, 50.0)
    event_window: tuple = (12.0, 48.0)
    mix: dict = field(default_factory=lambda: {"search": 0.60, "page": 0.10, "book": 0.24, "cancel": 0.04,
                                               "modify": 0.02})
    hot_book_share: float = 0.5
    hot_page_share: float = 0.6
    think_s: tuple = (1.0, 4.0)
    payment_ms: tuple = (80.0, 250.0)
    payment_timeout_rate: float = 0.02
    payment_timeout_s: float = 1.0
    duplicate_rate: float = 0.03
    duplicate_after_s: float = 1.5
    deadline_s: float = 2.0
    stmt_ms: float = 1.0
    row_ms: float = 0.01
    cache_servers: int = 4
    cache_ms: float = 0.3
    cache_entry_ms: float = 0.001
    hotels: int = 100
    seed: int = 42


def rate_at(cfg: SimConfig, t: float) -> float:
    """Arrivals per second at time ``t`` (a booking makes two requests): base, ramp up, peak, ramp down, base."""
    r0, r1, r2, r3 = cfg.ramp
    if t < r0 or t >= r3:
        return cfg.base_rate
    if t < r1:
        return cfg.base_rate + (cfg.peak_rate - cfg.base_rate) * (t - r0) / (r1 - r0)
    if t < r2:
        return cfg.peak_rate
    return cfg.peak_rate - (cfg.peak_rate - cfg.base_rate) * (t - r2) / (r3 - r2)


def stadium_hotels(n_hotels: int = 100, shards: int = 4, want: int = 3) -> list[str]:
    """The first ``want`` hotel ids that hash to the same shard (as bad luck would have it)."""
    by_shard: dict[int, list[str]] = {}
    for i in range(n_hotels):
        h = f"lis-{i:03d}"
        by_shard.setdefault(slot_of(h) % shards, []).append(h)
        if len(by_shard[slot_of(h) % shards]) == want:
            return by_shard[slot_of(h) % shards]
    raise RuntimeError("not enough hotels")


def build_world(inventory: ShardedInventory, n_hotels: int = 100, seed: int = 9) -> dict:
    """Load the city: hotels, room types and five nights of inventory. Returns a summary."""
    rng = random.Random(seed)
    hot = set(stadium_hotels(n_hotels))
    rows = 0
    for i in range(n_hotels):
        h = f"lis-{i:03d}"
        std = 150 if h in hot else rng.randint(6, 30)
        base = rng.randrange(9_000, 30_001, 500)
        rts = [{"room_type": "std", "name": "Standard double", "max_guests": 2, "rooms": std,
                "base_rate_cents": base, "overbook_pct": 5},
               {"room_type": "suite", "name": "Suite", "max_guests": 4, "rooms": rng.randint(1, 5),
                "base_rate_cents": base * 11 // 5, "overbook_pct": 0}]
        rows += inventory.for_hotel(h).add_hotel(h, CITY, f"Hotel {i:03d}", rng.randint(2, 5), rts, FIRST_NIGHT,
                                                 LOADED_NIGHTS)
    inventory.drain_changes()
    return {"hotels": n_hotels, "inventory_rows": rows, "stadium_hotels": sorted(hot)}


class _Server:
    """A FIFO server (one shard primary, or one search-cache node) with busy-time accounting."""

    def __init__(self) -> None:
        self.free_at = 0.0
        self.busy: list[tuple[float, float]] = []

    def admit(self, t: float, cost_s: float, deadline_s: float) -> float | None:
        """Finish time, or None if the request would wait longer than the deadline (shed)."""
        start = max(t, self.free_at)
        if start - t > deadline_s:
            return None
        self.free_at = start + cost_s
        self.busy.append((start, self.free_at))
        return self.free_at

    def utilisation(self, a: float, b: float) -> float:
        """Busy share of the window [a, b]."""
        return sum(max(0.0, min(e, b) - max(s, a)) for s, e in self.busy) / (b - a)


class _Run:
    def __init__(self, cfg: SimConfig) -> None:
        self.cfg = cfg
        self.rng = random.Random(cfg.seed)
        self.clock = FakeClock(0.0)
        self.inventory = ShardedInventory(cfg.shards)
        self.world = build_world(self.inventory, cfg.hotels)
        self.hot = self.world["stadium_hotels"]
        if cfg.spread_hot:
            for i, h in enumerate(self.hot):
                self.inventory.pin(h, i % cfg.shards)
            self.inventory.drain_changes()
        self.cache = AvailabilityCache(versioned=cfg.versioned_cache)
        self.bus = EventBus(cfg.event_lag_s, cfg.event_jitter_s, seed=cfg.seed)
        if cfg.search == "cache":
            self.cache.load(self.inventory.stores)
        self.payments = FakePaymentGateway(seed=cfg.seed, timeout_rate=cfg.payment_timeout_rate,
                                           idempotent=cfg.gateway_idempotent)
        self.svc = BookingService(
            self.inventory, self.clock, payments=self.payments, cache=self.cache if cfg.search == "cache" else None,
            bus=self.bus if cfg.search == "cache" else None, today=TODAY, seed=cfg.seed,
            config=BookingConfig(use_idempotency=cfg.use_idempotency, status_query=cfg.status_query,
                                 read_repair=cfg.read_repair, payment_retries=3, payment_backoff_s=0.05))
        self.shards = [_Server() for _ in self.inventory.stores]
        self.cache_nodes = [_Server() for _ in range(cfg.cache_servers)]
        self.heap: list = []
        self.seq = itertools.count()
        self.lat_all = Histogram("all", "all", window=None)
        self.lat_res = Histogram("res", "res", window=None)
        self.lat_search = Histogram("search", "search", window=None)
        self.c = dict.fromkeys(("requests", "errors", "searches", "pages", "reservations", "confirmed", "sold_out",
                                "sold_out_stale_cache", "sold_out_while_thinking", "no_results", "cancels",
                                "modifies", "modified", "modify_sold_out", "replays", "in_progress", "duplicates_sent",
                                "shed", "declined", "payment_unavailable"), 0)
        self.confirmed: list[str] = []
        self.sessions: dict[str, list[str]] = {}
        self.guest_ids = itertools.count(1)

    # -- costs ---------------------------------------------------------------------
    def stmts(self, n: float, rows: int = 0) -> float:
        return (n * self.cfg.stmt_ms + rows * self.cfg.row_ms) / 1000

    def shard_of(self, hotel_id: str) -> int:
        return self.inventory.shard_index(hotel_id)

    def on_shard(self, hotel_id: str, t: float, cost: float) -> float | None:
        done = self.shards[self.shard_of(hotel_id)].admit(t, cost, self.cfg.deadline_s)
        if done is None:
            self.c["shed"] += 1
        return done

    def finish(self, t0: float, t1: float | None, error: bool = False, kind: str = "") -> None:
        self.c["requests"] += 1
        if t1 is None or error:
            self.c["errors"] += 1
            return
        self.lat_all.observe(t1 - t0)
        if kind == "res":
            self.lat_res.observe(t1 - t0)
        elif kind == "search":
            self.lat_search.observe(t1 - t0)

    # -- requests ------------------------------------------------------------------
    def do_search(self, t: float, stay: tuple[str, str]) -> tuple[float | None, list[dict]]:
        out = self.svc.search(CITY, stay[0], stay[1], 1, source=self.cfg.search)
        self.c["searches"] += 1
        if out["source"] == "cache":
            node = min(self.cache_nodes, key=lambda n: n.free_at)
            cost = (self.cfg.cache_ms + out["entries_read"] * self.cfg.cache_entry_ms) / 1000
            done = node.admit(t, cost, self.cfg.deadline_s)
        else:
            done = t
            for i, rows in enumerate(out["rows_scanned"]):
                d = self.shards[i].admit(t, self.stmts(1, rows), self.cfg.deadline_s)
                if d is None:
                    self.c["shed"] += 1
                    done = None
                elif done is not None:
                    done = max(done, d)
        self.finish(t, done, kind="search")
        return done, out["results"]

    def do_page(self, t: float, hotel_id: str, stay: tuple[str, str]) -> None:
        rows = self.inventory.for_hotel(hotel_id).hotel_availability(hotel_id, *stay)
        self.c["pages"] += 1
        self.finish(t, self.on_shard(hotel_id, t, self.stmts(1, len(rows))))

    def pick(self, t: float, results: list[dict], rng: random.Random) -> dict | None:
        wants_hot = rng.random() < self.cfg.hot_book_share
        nth = rng.randrange(10)
        if not results:
            return None
        a, b = self.cfg.event_window
        if a <= t < b and wants_hot:
            hot = [r for r in results if r["hotel_id"] in self.hot and r["room_type"] == "std"]
            if hot:
                return hot[0]
        return results[min(nth, len(results) - 1)]

    def start_booking(self, t: float, rng: random.Random) -> None:
        stay = rng.choices(STAYS, STAY_WEIGHTS)[0]
        think = rng.uniform(*self.cfg.think_s)
        mode = "pay_now" if rng.random() < 0.6 else "pay_at_hotel"
        dup = rng.random() < self.cfg.duplicate_rate
        done, results = self.do_search(t, stay)
        if done is None:
            return
        choice = self.pick(t, results, rng)
        if choice is None:
            self.c["no_results"] += 1
            return
        truth = min(r["sellable"] for r in self.inventory.for_hotel(choice["hotel_id"]).hotel_availability(
            choice["hotel_id"], *stay) if r["room_type"] == choice["room_type"])
        guest = f"g{next(self.guest_ids):06d}"
        body = {"guest_id": guest, "hotel_id": choice["hotel_id"], "room_type": choice["room_type"],
                "check_in": stay[0], "check_out": stay[1], "rooms": 1, "channel": "direct",
                "payment": {"mode": mode, "card": "tok_visa"}}
        key = f"k-{guest}"
        at = done + think
        self.push(at, "reserve", (body, key, truth > 0, at))
        if dup:
            self.c["duplicates_sent"] += 1
            self.push(at + self.cfg.duplicate_after_s, "reserve", (body, key, True, at + self.cfg.duplicate_after_s))

    def reserve(self, t: float, body: dict, key: str, shown_true: bool, t0: float) -> None:
        cfg, svc = self.cfg, self.svc
        req = dict(body)
        fp = fingerprint(req)
        if cfg.use_idempotency:
            state, rec = svc.idem.begin(req["guest_id"], key, fp, t)
            if state == "replay":
                self.c["replays"] += 1
                self.finish(t0, t + 0.001, kind="res")
                return
            if state == "in_progress":
                self.c["in_progress"] += 1  # the client waits a second and asks again
                self.push(t + 1.0, "reserve", (body, key, shown_true, t0))
                return
        self.c["reservations"] += 1
        n = len(nights(req["check_in"], req["check_out"]))
        done = self.on_shard(req["hotel_id"], t, self.stmts(n + 4))
        if done is None:
            if cfg.use_idempotency:
                svc.idem.abandon(req["guest_id"], key)
            self.finish(t0, None)
            return
        try:
            row, _ = svc.hold(req, key, fp)
        except SoldOut:
            self.c["sold_out"] += 1
            self.c["sold_out_stale_cache" if not shown_true else "sold_out_while_thinking"] += 1
            if cfg.use_idempotency:
                svc.idem.finish(req["guest_id"], key, 409, {"error": "sold_out"})
            self.finish(t0, done, kind="res")
            return
        self.sessions.setdefault(key, []).append(row["reservation_id"])
        self.push(done, "pay", (row, req, key, t0))

    def pay(self, t: float, row: dict, req: dict, key: str, t0: float) -> None:
        cfg = self.cfg
        mode = req["payment"]["mode"]
        try:
            paid = self.svc.pay(row, mode, req["payment"]["card"])
        except (Declined, PaymentUnavailable) as err:
            self.svc.compensate(row, "declined" if isinstance(err, Declined) else "payment_unavailable")
            self.c["declined" if isinstance(err, Declined) else "payment_unavailable"] += 1
            if cfg.use_idempotency:
                self.svc.idem.abandon(req["guest_id"], key)
            self.finish(t0, None)
            return
        call = self.rng.uniform(*cfg.payment_ms) / 1000
        spent = paid.timeouts * cfg.payment_timeout_s + (paid.attempts - paid.timeouts) * call + paid.backoff_s
        self.push(t + spent, "confirm", (row, req, key, t0, paid.charged_cents))

    def confirm(self, t: float, row: dict, req: dict, key: str, t0: float, charged: int) -> None:
        done = self.on_shard(req["hotel_id"], t, self.stmts(4))
        if done is None:  # the client gives up; the hold stays until it expires
            self.finish(t0, None)
            return
        out = self.svc.confirm(row, req["payment"]["mode"], charged)
        self.c["confirmed"] += 1
        self.confirmed.append(out["reservation_id"])
        if self.cfg.use_idempotency:
            self.svc.idem.finish(req["guest_id"], key, 201, {"reservation_id": out["reservation_id"]})
        self.finish(t0, done, kind="res")

    def cancel_or_modify(self, t: float, kind: str, rng: random.Random) -> None:
        pick = rng.random()
        alt = rng.random()
        if not self.confirmed:
            return
        rid = self.confirmed.pop(int(pick * len(self.confirmed)))
        row = self.inventory.for_reservation(rid).reservation(rid)
        n = len(nights(row["check_in"], row["check_out"]))
        if kind == "cancel":
            done = self.on_shard(row["hotel_id"], t, self.stmts(n + 4))
            if done is not None:
                self.svc.cancel(rid)
                self.c["cancels"] += 1
        else:
            done = self.on_shard(row["hotel_id"], t, self.stmts(2 * n + 4))
            if done is not None:
                others = [s for s in STAYS if s != (row["check_in"], row["check_out"])]
                res = self.svc.modify(rid, *others[int(alt * len(others))])
                self.c["modifies"] += 1
                self.c["modified" if res.status == 200 else "modify_sold_out"] += 1
                self.confirmed.append(rid)
        self.finish(t, done)

    # -- the loop --------------------------------------------------------------------
    def push(self, t: float, kind: str, payload) -> None:
        heapq.heappush(self.heap, (t, next(self.seq), kind, payload))

    def run(self) -> dict:
        cfg = self.cfg
        t = 0.0
        kinds = list(cfg.mix)
        weights = [cfg.mix[k] for k in kinds]
        n = 0
        while True:
            t += self.rng.expovariate(rate_at(cfg, t))
            if t >= cfg.duration_s:
                break
            n += 1
            # every arrival gets its own generator, so the workload is identical in every configuration
            self.push(t, "arrival", (self.rng.choices(kinds, weights)[0], random.Random(cfg.seed * 1_000_003 + n)))
        while self.heap:
            t, _, kind, p = heapq.heappop(self.heap)
            self.clock.set(max(t, self.clock.now()))
            self.svc.pump()
            if kind == "arrival":
                what, rng = p
                if what == "search":
                    self.do_search(t, rng.choices(STAYS, STAY_WEIGHTS)[0])
                elif what == "page":
                    a, b = cfg.event_window
                    hot = a <= t < b and rng.random() < cfg.hot_page_share
                    h = rng.choice(self.hot) if hot else f"lis-{rng.randrange(cfg.hotels):03d}"
                    self.do_page(t, h, rng.choices(STAYS, STAY_WEIGHTS)[0])
                elif what == "book":
                    self.start_booking(t, rng)
                else:
                    self.cancel_or_modify(t, what, rng)
            elif kind == "reserve":
                self.reserve(t, *p)
            elif kind == "pay":
                self.pay(t, *p)
            elif kind == "confirm":
                self.confirm(t, *p)
        # let the cache catch up, then compare it with the shards
        nxt = self.bus.next_due()
        while nxt is not None:
            self.clock.set(max(nxt, self.clock.now()))
            self.svc.pump()
            nxt = self.bus.next_due()
        return self.report()

    def report(self) -> dict:
        cfg = self.cfg
        a, b = cfg.ramp[1], cfg.ramp[2]
        util = [round(s.utilisation(a, b), 3) for s in self.shards]
        audit = self.inventory.audit()
        double = sum(1 for ids in self.sessions.values()
                     if sum(1 for rid in ids if self.inventory.for_reservation(rid).reservation(rid)["status"]
                            in ("held", "confirmed")) > 1)
        c = self.c
        ms = {k: round(v * 1000, 1) for k, v in self.lat_all.percentiles().items()}
        horizon = max(cfg.duration_s, 1e-9)
        return {
            "name": cfg.name,
            "config": {k: v for k, v in asdict(cfg).items() if k in (
                "shards", "search", "event_lag_s", "event_jitter_s", "versioned_cache", "read_repair", "spread_hot",
                "use_idempotency", "gateway_idempotent", "status_query", "payment_timeout_rate", "duplicate_rate",
                "duration_s", "peak_rate")},
            "requests": c["requests"], "throughput_per_s": round(c["requests"] / horizon, 1),
            "errors": c["errors"], "error_rate": round(c["errors"] / max(1, c["requests"]), 4),
            "latency_ms": ms,
            "reservation_latency_ms": {k: round(v * 1000, 1) for k, v in self.lat_res.percentiles().items()},
            "search_p99_ms": round(self.lat_search.quantile(0.99) * 1000, 1),
            "counts": dict(c),
            "shard_utilisation_at_peak": util, "busiest_shard": round(max(util), 3),
            "double_bookings": double, "double_charges": self.payments.double_charges(),
            "over_allowance": audit["over_allowance"], "drift": audit["drift"],
            "cache_stale_entries_after_settle": stale_entries(self.cache, self.inventory.stores)
            if cfg.search == "cache" else None,
        }


def run(cfg: SimConfig) -> dict:
    """Run one configuration; returns its report."""
    return _Run(cfg).run()


def configurations() -> list[SimConfig]:
    """The four main configurations of the load test."""
    return [
        SimConfig("1 shard, search on the inventory DB", shards=1, search="db"),
        SimConfig("4 shards, search on the inventory DB", shards=4, search="db"),
        SimConfig("4 shards, availability cache (2 s lag)", shards=4, search="cache"),
        SimConfig("4 shards, cache + read repair + hot hotels spread", shards=4, search="cache", read_repair=True,
                  spread_hot=True),
    ]


def failure_configurations() -> dict[str, list[SimConfig]]:
    """Each failure with and without its mitigation (shorter runs, same world)."""
    short = dict(duration_s=30.0, ramp=(5.0, 8.0, 22.0, 25.0), event_window=(6.0, 24.0), peak_rate=120.0)
    return {
        "duplicate_requests": [
            SimConfig("10% sent twice, idempotency keys", duplicate_rate=0.10, **short),
            SimConfig("10% sent twice, no idempotency keys", duplicate_rate=0.10, use_idempotency=False, **short)],
        "payment_timeouts": [
            SimConfig("10% timeouts, status query + keyed retry", payment_timeout_rate=0.10, **short),
            SimConfig("10% timeouts, blind retry, gateway without keys", payment_timeout_rate=0.10,
                      status_query=False, gateway_idempotent=False, **short)],
        "reordered_events": [
            SimConfig("events reordered (jitter 3 s), versioned cache", event_jitter_s=3.0, **short),
            SimConfig("events reordered (jitter 3 s), no version check", event_jitter_s=3.0, versioned_cache=False,
                      **short)],
    }


def partitioning() -> dict:
    """Routing, a rebalance from 4 to 5 shards and pinning the stadium hotels, on the same world."""
    inv = ShardedInventory(4)
    world = build_world(inv)
    before = inv.hotels_per_shard()
    hot = world["stadium_hotels"]
    hot_shards = [inv.shard_index(h) for h in hot]
    total_before = inv.audit()["nights"]
    added = inv.add_shard()
    after = inv.hotels_per_shard()
    pins = [inv.pin(h, i) for i, h in enumerate(hot)]
    final = inv.hotels_per_shard()
    return {"slots": 64, "hotels_per_shard_4": before, "stadium_hotels": hot, "stadium_shards_4": hot_shards,
            "add_shard": added, "hotels_per_shard_5": after, "pins": pins, "hotels_per_shard_pinned": final,
            "inventory_rows_before": total_before, "inventory_rows_after": inv.audit()["nights"]}


def run_all() -> dict:
    """Everything ``make load-test`` prints (and ``load_simulation.json`` stores)."""
    cfg = SimConfig("setup")
    return {
        "setup": {"hotels": cfg.hotels, "city": CITY, "nights": nights("2027-04-30", "2027-05-03"),
                  "duration_s": cfg.duration_s, "base_rate": cfg.base_rate, "peak_rate": cfg.peak_rate,
                  "mix": cfg.mix, "stmt_ms": cfg.stmt_ms, "row_ms": cfg.row_ms, "deadline_s": cfg.deadline_s,
                  "payment_timeout_rate": cfg.payment_timeout_rate, "duplicate_rate": cfg.duplicate_rate,
                  "stadium_hotels": stadium_hotels(cfg.hotels)},
        "runs": [run(c) for c in configurations()],
        "failures": {k: [run(c) for c in v] for k, v in failure_configurations().items()},
        "partitioning": partitioning(),
    }
