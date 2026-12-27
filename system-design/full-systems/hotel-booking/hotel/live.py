"""The live service: the booking system on the wall clock, behind :mod:`hotel.http_api`.

What ``make run`` starts:

* 4 inventory shards (sqlite3 in memory, one primary each), hotels placed
  by hotel id; 24 hotels in ``lisbon`` and 16 in ``porto``, each with a
  ``std`` and a ``suite`` room type, nights 2027-04-01 to 2027-06-30;
  the standard rooms allow 5% overbooking.
* the availability cache for search, fed by inventory events that arrive
  ``event_lag_s`` (1 s) after the commit;
* a fake payment gateway, an idempotency store and the reservation replica
  behind "my bookings" (0.5 s behind);
* a background thread that, every ``tick_s``, delivers due events to the
  cache, expires holds older than ``hold_ttl_s``, retries queued refunds and
  deletes idempotency keys older than ``keep_keys_s`` (24 hours).

The business date is fixed at 2027-04-20 so the cancellation policy gives
the same answers on any day the lesson is run. ``POST /admin/faults``
injects payment timeouts, a payment outage or a larger event lag.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging
import random
import threading
from dataclasses import dataclass

from hotel.booking import BookingConfig, BookingService
from hotel.clock import SystemClock
from hotel.idempotency import IdempotencyStore
from hotel.metrics import Registry, log_event
from hotel.payments import FakePaymentGateway
from hotel.search import AvailabilityCache, EventBus, stale_entries
from hotel.sharding import ShardedInventory

LOGGER = logging.getLogger("hotel.live")

CITIES = {"lisbon": ("lis", 24), "porto": ("por", 16)}


@dataclass
class LiveConfig:
    """Settings of the live service (small enough to start in about a second)."""

    shards: int = 4
    first_night: str = "2027-04-01"
    n_nights: int = 91
    today: str = "2027-04-20"
    event_lag_s: float = 1.0
    hold_ttl_s: float = 600.0
    replica_lag_s: float = 0.5
    tick_s: float = 0.05
    keep_keys_s: float = 86_400.0
    seed: int = 7


def hotel_catalogue(seed: int = 7) -> list[dict]:
    """The hotels the live service starts with (deterministic for a seed)."""
    rng = random.Random(seed)
    out = []
    for city, (prefix, count) in CITIES.items():
        for i in range(1, count + 1):
            std_rooms = rng.choice((8, 12, 20, 40, 60))
            out.append({"hotel_id": f"{prefix}-{i:03d}", "city": city, "name": f"{city.title()} Hotel {i}",
                        "stars": rng.choice((3, 4, 4, 5)),
                        "room_types": [
                            {"room_type": "std", "name": "Standard double", "max_guests": 2, "rooms": std_rooms,
                             "base_rate_cents": rng.choice((9_000, 12_000, 15_000, 18_000)), "overbook_pct": 5},
                            {"room_type": "suite", "name": "Suite", "max_guests": 4,
                             "rooms": max(1, std_rooms // 8), "base_rate_cents": 32_000, "overbook_pct": 0}]})
    return out


class LiveService:
    """Everything the HTTP API needs, with a background maintenance thread."""

    def __init__(self, config: LiveConfig | None = None) -> None:
        """Build the shards, load the hotels and warm the search cache (not started yet)."""
        self.config = c = config or LiveConfig()
        self.clock = SystemClock()
        self.registry = Registry()
        self.inventory = ShardedInventory(c.shards)
        for h in hotel_catalogue(c.seed):
            self.inventory.for_hotel(h["hotel_id"]).add_hotel(
                h["hotel_id"], h["city"], h["name"], h["stars"], h["room_types"], c.first_night, c.n_nights)
        self.inventory.drain_changes()
        self.cache = AvailabilityCache(versioned=True)
        self.cache.load(self.inventory.stores)
        self.bus = EventBus(lag_s=c.event_lag_s)
        self.payments = FakePaymentGateway(seed=c.seed)
        self.service = BookingService(
            self.inventory, self.clock, payments=self.payments, idempotency=IdempotencyStore(),
            cache=self.cache, bus=self.bus, today=c.today, registry=self.registry,
            config=BookingConfig(hold_ttl_s=c.hold_ttl_s, replica_lag_s=c.replica_lag_s),
            sleep=self._sleep, seed=c.seed)
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._register_gauges()

    def _sleep(self, seconds: float) -> None:
        self._stop.wait(seconds)

    def _register_gauges(self) -> None:
        r = self.registry
        r.gauge("hotel_cache_lag_seconds", "Age of the oldest inventory event not yet in the search cache.",
                fn=lambda: self.bus.oldest_pending_age(self.clock.now()))
        r.gauge("hotel_cache_pending_events", "Inventory events waiting to reach the search cache.",
                fn=lambda: len(self.bus))
        r.gauge("hotel_replica_lag_seconds", "How far the reservations replica is behind the primaries.",
                fn=lambda: self.service.replica.lag(self.clock.now()))
        r.gauge("hotel_pending_money_movements", "Refunds and fees queued because the gateway did not answer.",
                fn=lambda: len(self.service.pending_money))
        audit = {
            "over_allowance": r.gauge("hotel_nights_over_allowance",
                                      "Inventory rows whose counter is above inventory plus allowance (must be 0)."),
            "drift": r.gauge("hotel_nights_with_drift",
                             "Inventory rows whose counter differs from the active reservations (must be 0)."),
            "sold_beyond_allowance": r.gauge("hotel_room_nights_oversold",
                                             "Rooms sold beyond inventory plus allowance, counted from the "
                                             "reservations (must be 0)."),
        }
        by_status = r.gauge("hotel_reservations_by_status", "Reservations by status, over every shard.", ["status"])

        def refresh() -> None:
            counts = self.inventory.counts_by_status()
            for status in ("held", "confirmed", "cancelled", "expired"):
                by_status.set(counts.get(status, 0), status=status)
            found = self.inventory.audit()  # reads every inventory row: scrape this every minute, not every second
            for key, gauge in audit.items():
                gauge.set(found[key])
        r.before_expose(refresh)

    # -- lifecycle -----------------------------------------------------------------
    def start(self) -> LiveService:
        """Start the maintenance thread (event delivery, hold expiry, refund retries)."""
        if self._thread is None:
            self._thread = threading.Thread(target=self._loop, name="hotel-maintenance", daemon=True)
            self._thread.start()
        return self

    def stop(self) -> None:
        """Stop the maintenance thread."""
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=5)

    def _loop(self) -> None:
        while not self._stop.wait(self.config.tick_s):
            self.tick()

    def tick(self) -> dict:
        """One maintenance round (also called directly by tests)."""
        try:
            applied = self.service.pump()
            expired = self.service.expire_holds()
            pending = self.service.retry_pending() if self.service.pending_money else 0
            self.service.idem.purge(self.clock.now(), self.config.keep_keys_s)
        except Exception as err:  # noqa: BLE001 - the loop must survive one bad round
            log_event(LOGGER, "maintenance_error", None, error=repr(err))
            return {"error": repr(err)}
        if expired:
            log_event(LOGGER, "holds_expired", None, count=expired)
        return {"applied": applied, "expired": expired, "pending_money": pending}

    def settle(self, timeout_s: float = 5.0) -> bool:
        """Wait until the search cache has caught up (no pending events); True if it did."""
        deadline = self.clock.now() + timeout_s
        while self.clock.now() < deadline:
            if len(self.bus) == 0:
                return True
            self._stop.wait(0.02)
        return len(self.bus) == 0

    # -- admin ---------------------------------------------------------------------
    def faults(self) -> dict:
        """The injected faults."""
        return {"payment_timeout_rate": self.payments.timeout_rate, "payment_down": self.payments.down,
                "event_lag_s": self.bus.lag_s}

    def set_faults(self, payment_timeout_rate: float | None = None, payment_down: bool | None = None,
                   event_lag_s: float | None = None) -> dict:
        """Change the faults; ``None`` leaves a setting as it is."""
        if payment_timeout_rate is not None:
            self.payments.timeout_rate = payment_timeout_rate
        if payment_down is not None:
            self.payments.down = payment_down
        if event_lag_s is not None:
            self.bus.lag_s = event_lag_s
        view = self.faults()
        log_event(LOGGER, "faults_changed", None, **view)
        return view

    def audit(self) -> dict:
        """Invariants: oversold nights, counter drift, double charges, stale cache entries."""
        return {**self.service.audit(), "stale_cache_entries": stale_entries(self.cache, self.inventory.stores),
                "pending_events": len(self.bus), "pending_money": len(self.service.pending_money),
                "hotels_per_shard": self.inventory.hotels_per_shard()}
