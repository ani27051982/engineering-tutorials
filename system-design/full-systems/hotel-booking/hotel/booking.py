"""The booking flow: search, hold, pay (now or at the hotel), confirm, cancel, modify, "my bookings".

:class:`BookingService` ties the pieces together and is used both by the
virtual-clock simulations and by the live HTTP service:

1. **Search** reads the availability cache (eventually consistent) or, for
   comparison, the inventory shards (``source="db"``, a scatter-gather).
2. **Hold**: one transaction on the hotel's shard reserves every night of
   the stay and inserts a ``held`` reservation that expires after
   ``hold_ttl_s``. This is where "sold out" is decided, never in search.
3. **Pay**: pay now charges the full amount; pay at the hotel guarantees the
   card. Timeouts are retried with jittered backoff and the *same* key, and
   (by default) a status query first; after the last one the status is always
   asked once more. A decline or an outage **compensates** by releasing the
   hold (the saga's undo step).
4. **Confirm**: ``held`` to ``confirmed``, unless the hold ended meanwhile
   (then the charge is refunded and the answer is 409 ``hold_expired`` or
   ``reservation_cancelled``).

Whenever a hold ends without a confirmation (payment failed, expired,
cancelled), the service looks for a charge made for it and gives it back
(:meth:`BookingService._return_unused_charge`). While the gateway cannot
answer, that check waits in ``pending_money``.

The whole of ``POST /reservations`` runs under an idempotency key
(:mod:`hotel.idempotency`). Cancellations follow :class:`CancellationPolicy`
(free until N days before check-in, then one night); a modification is a
cancel plus a rebook in **one** transaction, so a guest never loses the old
room because the new dates were full. Both write the row's new charged total
in the transaction that changes the booking and then move the difference, and
both start again if the row changed after they read it.

Consistency, per kind of data: inventory is **strong** (one primary per
hotel, conditional writes); search is **eventual** (seconds behind);
"my bookings" is **read-your-writes**: it reads a lagging replica unless
that replica has not yet seen the guest's own last write
(:class:`ReservationReplica`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import logging
import random
import re
import threading
import time
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field

from hotel.idempotency import IdempotencyStore
from hotel.inventory import HoldExpired, InvalidState, KeyReused, NotFound, SoldOut
from hotel.metrics import Registry, log_event
from hotel.model import InvalidStay, days_between, fingerprint, nights
from hotel.payments import Declined, FakePaymentGateway, PaymentTimeout, PaymentUnavailable
from hotel.search import AvailabilityCache, EventBus
from hotel.sharding import ShardedInventory

LOGGER = logging.getLogger("hotel.booking")

_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
PAYMENT_MODES = ("pay_now", "pay_at_hotel")
CHANNELS = ("direct", "ota_a", "ota_b")
MAX_ROOMS = 9


class BadRequest(ValueError):
    """A request that can never succeed as sent (400)."""


@dataclass
class Result:
    """What an operation answers: an HTTP-like status, a JSON body, and whether it was a replay."""

    status: int
    body: dict
    replayed: bool = False
    headers: list[tuple[str, str]] = field(default_factory=list)


@dataclass(frozen=True)
class CancellationPolicy:
    """Free until ``free_until_days`` before check-in; after that, one night; after arrival, too late."""

    free_until_days: int = 3

    def assess(self, today: str, check_in: str, first_night_cents: int) -> tuple[int | None, str]:
        """``(fee in cents, rule)``; rule is ``free``, ``one_night`` or ``stay_started`` (fee None)."""
        days = days_between(today, check_in)
        if days >= self.free_until_days:
            return 0, "free"
        if days >= 0:
            return first_night_cents, "one_night"
        return None, "stay_started"


@dataclass
class BookingConfig:
    """Knobs of the flow (defaults are the live service's)."""

    hold_ttl_s: float = 600.0
    free_cancel_days: int = 3
    payment_retries: int = 3
    payment_backoff_s: float = 0.05
    use_idempotency: bool = True
    status_query: bool = True
    read_repair: bool = True
    replica_lag_s: float = 0.5


@dataclass
class PaymentResult:
    """How a payment went: what was charged, how many calls it took, and the backoff waited."""

    charged_cents: int
    attempts: int
    timeouts: int
    backoff_s: float
    found_by_status_query: bool = False


class ReservationReplica:
    """A read replica of reservations that applies the primary's change log ``lag_s`` late.

    Every write to a reservation gets a log sequence number (LSN). The
    replica has applied every entry up to ``applied_lsn``. A guest's session
    remembers the LSN of its own last write; reading the replica is safe for
    that guest only once ``applied_lsn`` has reached it.
    """

    def __init__(self, lag_s: float = 0.5) -> None:
        """Entries become visible on the replica ``lag_s`` seconds after they were written."""
        self.lag_s = lag_s
        self._log: deque[tuple[int, float, dict]] = deque()
        self._lsn = itertools.count(1)
        self.applied_lsn = 0
        self.rows: dict[str, dict] = {}
        self._lock = threading.Lock()

    def record(self, row: dict, now: float) -> int:
        """Append a write to the log; returns its LSN."""
        with self._lock:
            lsn = next(self._lsn)
            self._log.append((lsn, now, dict(row)))
            return lsn

    def catch_up(self, now: float) -> int:
        """Apply every entry older than the lag; returns the applied LSN."""
        with self._lock:
            while self._log and self._log[0][1] <= now - self.lag_s:
                lsn, _, row = self._log.popleft()
                seen = self.rows.get(row["reservation_id"])
                if seen is None or row["version"] >= seen["version"]:  # two requests may have logged out of order
                    self.rows[row["reservation_id"]] = row
                self.applied_lsn = lsn
            return self.applied_lsn

    def lag(self, now: float) -> float:
        """Age of the oldest entry not yet applied."""
        with self._lock:
            return max(0.0, now - self._log[0][1]) if self._log else 0.0

    def for_guest(self, guest_id: str) -> list[dict]:
        """The guest's reservations as the replica sees them."""
        with self._lock:
            rows = [r for r in self.rows.values() if r["guest_id"] == guest_id]
        return sorted(rows, key=lambda r: (r["check_in"], r["reservation_id"]))


class BookingMetrics:
    """The service's counters and histograms, registered on a :class:`Registry`."""

    def __init__(self, registry: Registry) -> None:
        """Register every series (names start with ``hotel_``)."""
        r = registry
        self.reservations = r.counter("hotel_reservations_total",
                                      "Answers to POST /reservations by result.", ["result"])
        self.holds = r.counter("hotel_holds_total", "Hold attempts on an inventory shard by result.", ["result"])
        self.replays = r.counter("hotel_idempotent_replays_total", "Requests answered from a stored idempotency key.")
        self.cancellations = r.counter("hotel_cancellations_total", "Cancellations by policy rule.", ["rule"])
        self.modifications = r.counter("hotel_modifications_total", "Date changes by result.", ["result"])
        self.searches = r.counter("hotel_search_requests_total", "Searches by source.", ["source"])
        self.stale = r.counter("hotel_stale_search_failures_total",
                               "Holds refused as sold out although the search cache still showed a room.")
        self.expired = r.counter("hotel_holds_expired_total", "Holds released because nobody confirmed them in time.")
        self.payments = r.counter("hotel_payment_calls_total", "Calls to the payment gateway by operation and result.",
                                  ["op", "result"])
        self.compensations = r.counter("hotel_compensations_total",
                                       "Holds released or charges refunded to undo a failed booking.", ["reason"])
        self.reads = r.counter("hotel_my_bookings_reads_total", "GET my bookings by the copy that answered.",
                               ["source"])
        self.reserve_latency = r.histogram("hotel_reserve_duration_seconds",
                                           "POST /reservations: hold, pay and confirm, server side.")
        self.search_latency = r.histogram("hotel_search_duration_seconds", "Search, server side.")


def validate_reservation(body: dict, today: str) -> dict:
    """Check a ``POST /reservations`` body; returns the normalised request or raises :class:`BadRequest`."""
    if not isinstance(body, dict):
        raise BadRequest("body must be a JSON object")
    out: dict = {}
    for k in ("guest_id", "hotel_id", "room_type"):
        v = body.get(k)
        if not isinstance(v, str) or not _ID.fullmatch(v):
            raise BadRequest(f"{k} must be 1 to 64 letters, digits, '.', '_' or '-'")
        out[k] = v
    try:
        stay = nights(body.get("check_in"), body.get("check_out"))
    except InvalidStay as err:
        raise BadRequest(str(err)) from None
    if stay[0] < today:
        raise BadRequest(f"check_in {stay[0]} is in the past (today is {today})")
    out["check_in"], out["check_out"] = body["check_in"], body["check_out"]
    rooms = body.get("rooms", 1)
    if isinstance(rooms, bool) or not isinstance(rooms, int) or not 1 <= rooms <= MAX_ROOMS:
        raise BadRequest(f"rooms must be an integer from 1 to {MAX_ROOMS}")
    out["rooms"] = rooms
    pay = body.get("payment", {"mode": "pay_at_hotel", "card": "tok_visa"})
    if not isinstance(pay, dict) or pay.get("mode") not in PAYMENT_MODES:
        raise BadRequest(f"payment.mode must be one of {', '.join(PAYMENT_MODES)}")
    card = pay.get("card")
    if not isinstance(card, str) or not _ID.fullmatch(card):
        raise BadRequest("payment.card must be a card token such as tok_visa")
    out["payment"] = {"mode": pay["mode"], "card": card}
    channel = body.get("channel", "direct")
    if channel not in CHANNELS:
        raise BadRequest(f"channel must be one of {', '.join(CHANNELS)}")
    out["channel"] = channel
    return out


def public(row: dict) -> dict:
    """The reservation fields a client sees."""
    keys = ("reservation_id", "status", "guest_id", "hotel_id", "room_type", "check_in", "check_out", "rooms",
            "amount_cents", "charged_cents", "fee_cents", "payment_mode", "hold_expires_at", "channel")
    return {k: row.get(k) for k in keys}


class BookingService:
    """Search, hold, pay, confirm, cancel, modify and read reservations."""

    def __init__(self, inventory: ShardedInventory, clock, *, payments: FakePaymentGateway | None = None,
                 idempotency: IdempotencyStore | None = None, cache: AvailabilityCache | None = None,
                 bus: EventBus | None = None, config: BookingConfig | None = None,
                 today: Callable[[], str] | str = "2027-04-20", registry: Registry | None = None,
                 sleep: Callable[[float], None] | None = None, seed: int = 5) -> None:
        """Wire the parts; ``sleep`` is how backoff waits (``time.sleep`` live, a no-op in simulations)."""
        self.inventory = inventory
        self.clock = clock
        self.payments = payments or FakePaymentGateway()
        self.idem = idempotency or IdempotencyStore()
        self.cache = cache
        self.bus = bus
        self.config = config or BookingConfig()
        self._today = today if callable(today) else (lambda d=today: d)
        self.policy = CancellationPolicy(self.config.free_cancel_days)
        self.registry = registry or Registry()
        self.m = BookingMetrics(self.registry)
        self.replica = ReservationReplica(self.config.replica_lag_s)
        self.session_lsn: dict[str, int] = {}
        self.sleep = sleep if sleep is not None else (lambda s: None)
        self._rng = random.Random(seed)
        self._ids = itertools.count(1)
        self._lock = threading.Lock()
        self.pending_money: list[tuple[str, str, Callable[[], dict]]] = []

    # -- plumbing ------------------------------------------------------------------
    def today(self) -> str:
        """The business date (cancellation policy, past check-in dates)."""
        return self._today()

    def new_id(self, hotel_id: str) -> str:
        """``<hotel_id>.R<n>``: the shard key travels inside the id."""
        with self._lock:
            return f"{hotel_id}.R{next(self._ids):07d}"

    def publish(self) -> int:
        """Send committed inventory changes to the search cache's bus; returns how many."""
        changes = self.inventory.drain_changes()
        if self.bus is not None and changes:
            self.bus.publish(changes, self.clock.now())
        return len(changes)

    def pump(self) -> int:
        """Deliver due events to the cache and let the replica catch up; returns events applied."""
        now = self.clock.now()
        n = 0
        if self.bus is not None and self.cache is not None:
            for ev in self.bus.due(now):
                n += self.cache.apply(ev)
        applied = self.replica.catch_up(now)
        with self._lock:  # positions the replica has passed say nothing any more
            self.session_lsn = {g: lsn for g, lsn in self.session_lsn.items() if lsn > applied}
        return n

    def _wrote(self, row: dict) -> None:
        lsn = self.replica.record(row, self.clock.now())
        with self._lock:
            self.session_lsn[row["guest_id"]] = max(lsn, self.session_lsn.get(row["guest_id"], 0))

    # -- search --------------------------------------------------------------------
    def search(self, city: str, check_in: str, check_out: str, rooms: int = 1, source: str = "cache") -> dict:
        """Hotels with rooms for the whole stay. ``source``: ``cache`` (default) or ``db`` (scatter-gather)."""
        started = time.perf_counter()
        nights(check_in, check_out)  # validates
        if source == "cache" and self.cache is not None:
            results, touched = self.cache.search(city, check_in, check_out, rooms)
            out = {"source": "cache", "results": results, "entries_read": touched,
                   "cache_lag_s": round(self.bus.oldest_pending_age(self.clock.now()), 3) if self.bus else 0.0}
        else:
            results, scanned = self.inventory.search_city(city, check_in, check_out, rooms)
            out = {"source": "db", "results": results, "rows_scanned": scanned, "shards_asked": len(scanned)}
        self.m.searches.inc(source=out["source"])
        self.m.search_latency.observe(time.perf_counter() - started)
        return out

    # -- the steps of a booking ----------------------------------------------------------
    def hold(self, req: dict, idem_key: str | None = None, fp: str | None = None) -> tuple[dict, bool]:
        """Step 1: reserve every night and insert a ``held`` reservation; raises :class:`SoldOut`."""
        store = self.inventory.for_hotel(req["hotel_id"])
        now = self.clock.now()
        try:
            row, replayed = store.hold({**req, "reservation_id": self.new_id(req["hotel_id"]), "created_at": now,
                                        "hold_expires_at": now + self.config.hold_ttl_s,
                                        "idem_key": idem_key if self.config.use_idempotency else None,
                                        "fingerprint": fp})
        except SoldOut as err:
            self.m.holds.inc(result=err.reason)
            self._after_sold_out(err)
            raise
        finally:
            self.publish()
        self.m.holds.inc(result="replayed" if replayed else "held")
        if not replayed:
            self._wrote(row)
        return row, replayed

    def _after_sold_out(self, err: SoldOut) -> None:
        """Count a stale search and, with read repair, write the shard's answer into the cache now."""
        if self.cache is None:
            return
        store = self.inventory.for_hotel(err.hotel_id)
        city = store.city_of(err.hotel_id)
        cached = self.cache.entry(city, err.night, err.hotel_id, err.room_type)
        if cached is not None and cached[0] > 0:
            self.m.stale.inc()
        if self.config.read_repair:
            row = store.night_row(err.hotel_id, err.room_type, err.night)
            if row is not None:
                self.cache.repair({"city": city, "hotel_id": err.hotel_id, "room_type": err.room_type,
                                   "night": err.night, "rate_cents": row["rate_cents"], "version": row["version"],
                                   "sellable": row["total_inventory"] + row["overbook_allowance"]
                                   - row["total_reserved"]})

    def pay(self, row: dict, mode: str, card: str) -> PaymentResult:
        """Step 2: charge (pay now) or guarantee the card (pay at the hotel), retrying timeouts safely.

        Raises :class:`Declined` or :class:`PaymentUnavailable`. Retries use the
        same idempotency key, so a charge that went through behind a timeout is
        found (status query) or replayed, never made twice. After the last
        timeout the status is asked once more: the money may have moved. When
        the gateway is down even that stays unknown, and whoever ends the hold
        returns the charge (:meth:`_return_unused_charge`); if it has ended
        already, the caller does.
        """
        rid = row["reservation_id"]
        key = f"{rid}:charge" if mode == "pay_now" else f"{rid}:guarantee"
        attempts = timeouts = 0
        waited = 0.0
        for attempt in range(self.config.payment_retries + 1):
            if attempt and self.config.status_query:
                found = self._status(key)
                if found is not None:
                    self.m.payments.inc(op="status_query", result="found")
                    return PaymentResult(found["amount_cents"], attempts, timeouts, waited, True)
                self.m.payments.inc(op="status_query", result="not_found")
            attempts += 1
            try:
                if mode == "pay_now":
                    rec = self.payments.charge(key, rid, row["amount_cents"], card)
                else:
                    rec = self.payments.guarantee(key, rid, card)
                self.m.payments.inc(op=mode, result="replayed" if rec.get("replayed") else "ok")
                return PaymentResult(rec["amount_cents"], attempts, timeouts, waited)
            except Declined:
                self.m.payments.inc(op=mode, result="declined")
                raise
            except PaymentUnavailable:
                self.m.payments.inc(op=mode, result="unavailable")
                raise
            except PaymentTimeout:
                self.m.payments.inc(op=mode, result="timeout")
                timeouts += 1
                if attempt == self.config.payment_retries:
                    break
                backoff = self._rng.uniform(0, self.config.payment_backoff_s * 2 ** attempt)  # full jitter
                waited += backoff
                self.sleep(backoff)
        found = self._status(key)
        if found is not None:
            self.m.payments.inc(op="status_query", result="found")
            return PaymentResult(found["amount_cents"], attempts, timeouts, waited, True)
        raise PaymentUnavailable(f"payment for {rid} timed out {timeouts} times")

    def _status(self, key: str) -> dict | None:
        """The gateway's record for ``key``, or None; :class:`PaymentUnavailable` if it cannot say."""
        try:
            return self.payments.lookup(key)
        except PaymentUnavailable:
            self.m.payments.inc(op="status_query", result="unavailable")
            raise

    def _return_unused_charge(self, row: dict) -> None:
        """Refund the charge behind a hold that did not become a pay-now booking, if there is one.

        Safe to call twice and from two requests at once: the refund has one key
        per reservation. ``payment_mode`` is only set by the confirmation, so a
        pay-now row (even one cancelled since) has used its charge.
        """
        if row["payment_mode"] == "pay_now":
            return
        rid = row["reservation_id"]

        def give_back() -> dict:
            paid = self._status(f"{rid}:charge")
            return {} if paid is None else self.payments.refund(f"{rid}:refund", rid, paid["amount_cents"])
        try:
            if self._status(f"{rid}:charge") is None:
                return
        except PaymentUnavailable:
            pass  # nobody knows yet: settle() queues the question
        self.settle("refund", f"{rid}:refund", give_back)

    def settle(self, op: str, key: str, call: Callable[[], dict]) -> dict | None:
        """Run a money movement that follows a committed change (refund, fee, price difference).

        The inventory change is already committed, so this must not fail the
        request: timeouts are retried with the same key (after a status query),
        and if the gateway still does not answer, the movement is queued in
        ``pending_money`` for :meth:`retry_pending`. The queue lives in this
        process: a real outbox is a row written in the same transaction.
        """
        for attempt in range(self.config.payment_retries + 1):
            try:
                if attempt:
                    found = self._status(key)
                    if found is not None:
                        self.m.payments.inc(op="status_query", result="found")
                        return found
                rec = call()
                if rec:  # empty: there was nothing to give back
                    self.m.payments.inc(op=op, result="ok")
                return rec
            except PaymentTimeout:
                self.m.payments.inc(op=op, result="timeout")
            except (PaymentUnavailable, Declined) as err:  # a declined fee waits for a person, not for the guest
                self.m.payments.inc(op=op, result="declined" if isinstance(err, Declined) else "unavailable")
                break
        with self._lock:
            self.pending_money.append((op, key, call))
        self.m.payments.inc(op=op, result="queued")
        return None

    def retry_pending(self) -> int:
        """Try the queued money movements again; returns how many are still pending."""
        with self._lock:
            todo = list(self.pending_money)
        done: set[int] = set()
        try:
            for item in todo:
                op, key, call = item
                try:
                    if self._status(key) is None and call():
                        self.m.payments.inc(op=op, result="ok")
                    done.add(id(item))
                except (PaymentTimeout, Declined):
                    continue  # stays in the queue
                except PaymentUnavailable:
                    break  # the gateway is still down: no need to ask it about all the others
        finally:
            with self._lock:
                self.pending_money = [item for item in self.pending_money if id(item) not in done]
                left = len(self.pending_money)
        return left

    def confirm(self, row: dict, mode: str, charged_cents: int) -> dict:
        """Step 3: ``held`` -> ``confirmed``; raises :class:`HoldExpired` if the hold ran out."""
        store = self.inventory.for_reservation(row["reservation_id"])
        try:
            out = store.confirm(row["reservation_id"], mode, charged_cents, self.clock.now())
        except HoldExpired:  # this very call released the rooms
            self.m.expired.inc()
            self._wrote(store.reservation(row["reservation_id"]))
            raise
        finally:
            self.publish()
        self._wrote(out)
        return out

    def _confirm_paid(self, row: dict, mode: str, paid: PaymentResult) -> tuple[dict, str | None]:
        """Confirm after the payment: ``(row, None)``, or ``(row, error code)`` with the charge given back.

        The hold can end while the payment runs: the sweeper or a cancel came
        first, or another confirm with another payment mode did.
        """
        error = None
        try:
            out = self.confirm(row, mode, paid.charged_cents)
        except (HoldExpired, InvalidState):
            out = self.inventory.for_reservation(row["reservation_id"]).reservation(row["reservation_id"])
            error = "hold_expired" if out["status"] == "expired" else f"reservation_{out['status']}"
            self.m.compensations.inc(reason=error)
        # also for a card guarantee: an earlier pay-now attempt may have charged without an answer
        self._return_unused_charge(out)
        return out, error

    def compensate(self, row: dict, reason: str) -> dict:
        """Undo a hold whose payment failed: release every night (the saga's compensating step).

        Returns the row as it is now: still ``confirmed`` if another request
        with the same key paid and confirmed it in the meantime.
        """
        store = self.inventory.for_reservation(row["reservation_id"])
        try:
            # free the key: a retry after a payment outage must book afresh, not replay this cancelled hold
            out = store.release(row["reservation_id"], "cancelled", free_key=True,
                                only_if=lambda r: r["status"] != "confirmed")
        except InvalidState:
            out = store.reservation(row["reservation_id"])
            self._return_unused_charge(out)  # the other request may have confirmed it with another payment mode
            return out
        self.publish()
        self._wrote(out)
        self._return_unused_charge(out)
        self.m.compensations.inc(reason=reason)
        return out

    # -- POST /reservations ------------------------------------------------------------
    def reserve(self, body: dict, idem_key: str | None, request_id: str | None = None) -> Result:
        """Hold, pay and confirm, under an idempotency key. See the module docstring."""
        started = time.perf_counter()
        req = validate_reservation(body, self.today())
        if self.config.use_idempotency and not idem_key:
            raise BadRequest("the Idempotency-Key header is required")
        fp = fingerprint(req)
        scope = req["guest_id"]
        claim = None
        if self.config.use_idempotency:
            state, rec = self.idem.begin(scope, idem_key, fp, self.clock.now())
            if state == "replay":
                self.m.replays.inc()
                self.m.reservations.inc(result="replayed")
                return Result(rec["status"], rec["body"], replayed=True)
            if state == "mismatch":
                self.m.reservations.inc(result="key_reused")
                return self._key_reused(idem_key)
            if state == "in_progress":
                self.m.reservations.inc(result="in_progress")
                return Result(409, {"error": "in_progress", "message": "the same request is still running"},
                              headers=[("Retry-After", "1")])
            claim = rec["claim"]
        try:
            result = self._reserve_steps(req, idem_key, fp)
        except BaseException:
            if self.config.use_idempotency:
                self.idem.abandon(scope, idem_key, claim)
            raise
        if self.config.use_idempotency:
            if result.status in (201, 402, 409):
                self.idem.finish(scope, idem_key, result.status, result.body, claim)
            else:
                self.idem.abandon(scope, idem_key, claim)
        self.m.reserve_latency.observe(time.perf_counter() - started)
        log_event(LOGGER, "reservation", request_id, status=result.status, result=result.body.get("error", "confirmed"),
                  reservation_id=result.body.get("reservation_id"), hotel_id=req["hotel_id"], idem_key=idem_key)
        return result

    @staticmethod
    def _key_reused(idem_key: str | None) -> Result:
        return Result(422, {"error": "idempotency_key_reused",
                            "message": f"key {idem_key} was used with another request body"})

    @staticmethod
    def _no_room(err: SoldOut) -> Result:
        """409 for a full night, 404 for a hotel, room type or night that is not on sale at all."""
        if err.reason == "no_inventory":
            return Result(404, {"error": "not_found", "night": err.night, "message":
                                f"hotel {err.hotel_id} sells no {err.room_type} for the night of {err.night}"})
        return Result(409, {"error": "sold_out", "night": err.night, "hotel_id": err.hotel_id,
                            "room_type": err.room_type})

    def _reserve_steps(self, req: dict, idem_key: str | None, fp: str) -> Result:
        try:
            row, replayed = self.hold(req, idem_key, fp)
        except KeyReused:  # the key was used at POST /holds, for another body
            self.m.reservations.inc(result="key_reused")
            return self._key_reused(idem_key)
        except SoldOut as err:
            res = self._no_room(err)
            self.m.reservations.inc(result=res.body["error"])
            return res
        if replayed and row["status"] == "confirmed":
            self.m.reservations.inc(result="confirmed")
            return Result(201, public(row))
        if replayed and row["status"] != "held":
            self.m.reservations.inc(result=row["status"])
            return Result(409, {"error": f"reservation_{row['status']}", "reservation_id": row["reservation_id"]})
        mode, card = req["payment"]["mode"], req["payment"]["card"]
        try:
            paid = self.pay(row, mode, card)
        except (Declined, PaymentUnavailable) as err:
            reason = "declined" if isinstance(err, Declined) else "payment_unavailable"
            row = self.compensate(row, reason)
            if row["status"] == "confirmed":  # by another request, while this one failed to pay
                self.m.reservations.inc(result="confirmed")
                return Result(201, public(row))
            self.m.reservations.inc(result=reason)
            if reason == "declined":
                return Result(402, {"error": "payment_declined", "reservation_id": row["reservation_id"]})
            return Result(503, {"error": "payment_unavailable", "message": "try again with the same Idempotency-Key"},
                          headers=[("Retry-After", "2")])
        row, error = self._confirm_paid(row, mode, paid)
        self.m.reservations.inc(result=error or "confirmed")
        if error:
            return Result(409, {"error": error, "reservation_id": row["reservation_id"]})
        return Result(201, public(row))

    # -- holds as a separate step (POST /holds, then POST /reservations/{id}/confirm) -----------
    def create_hold(self, body: dict, idem_key: str | None) -> Result:
        """Only the hold (for a checkout page that collects card details while the room is kept)."""
        req = validate_reservation(body, self.today())
        try:
            row, replayed = self.hold(req, idem_key, fingerprint(req))
        except KeyReused:
            return self._key_reused(idem_key)
        except SoldOut as err:
            return self._no_room(err)
        return Result(200 if replayed else 201, public(row), replayed=replayed)

    def confirm_hold(self, reservation_id: str, payment: dict) -> Result:
        """Pay for and confirm a hold made by :meth:`create_hold`. Safe to retry (same payment key)."""
        if not isinstance(payment, dict) or payment.get("mode") not in PAYMENT_MODES \
                or not isinstance(payment.get("card"), str) or not _ID.fullmatch(payment["card"]):
            raise BadRequest("payment must be {\"mode\": \"pay_now\" | \"pay_at_hotel\", \"card\": \"tok_...\"}")
        row = self._find(reservation_id)
        if row is None:
            return Result(404, {"error": "not_found"})
        if row["status"] == "confirmed":
            return Result(200, public(row), replayed=True)
        if row["status"] != "held":
            return Result(409, {"error": f"reservation_{row['status']}"})
        now = self.clock.now()
        if row["hold_expires_at"] <= now:
            if not self._expire(reservation_id, now):
                return self.confirm_hold(reservation_id, payment)  # it ended or was confirmed meanwhile
            self.publish()
            return Result(409, {"error": "hold_expired"})
        try:
            paid = self.pay(row, payment["mode"], payment["card"])
        except Declined:
            return Result(402, {"error": "payment_declined", "message": "the hold is kept until it expires"})
        except PaymentUnavailable:
            row = self._find(reservation_id)
            if row["status"] != "held":  # it ended before the charge was made, so whoever ended it found none
                self._return_unused_charge(row)
            return Result(503, {"error": "payment_unavailable"}, headers=[("Retry-After", "2")])
        row, error = self._confirm_paid(row, payment["mode"], paid)
        return Result(409, {"error": error}) if error else Result(200, public(row))

    def _expire(self, reservation_id: str, now: float) -> bool:
        """Release one hold if it is still a hold and its time is up, and return a charge made for it."""
        store = self.inventory.for_reservation(reservation_id)
        try:
            row = store.release(reservation_id, "expired",
                                only_if=lambda r: r["status"] == "held" and r["hold_expires_at"] <= now)
        except InvalidState:
            return False
        self._wrote(row)
        self.m.expired.inc()
        self._return_unused_charge(row)
        return True

    def expire_holds(self) -> int:
        """Release every hold whose time is up (the sweeper); returns how many."""
        now = self.clock.now()
        n = sum(self._expire(rid, now) for store in self.inventory.stores for rid in store.expiring_holds(now))
        if n:
            self.publish()
        return n

    # -- reads ---------------------------------------------------------------------
    def _find(self, reservation_id: str) -> dict | None:
        try:
            return self.inventory.for_reservation(reservation_id).reservation(reservation_id)
        except (KeyError, NotFound):
            return None

    def get(self, reservation_id: str) -> Result:
        """One reservation, read from its shard's primary."""
        row = self._find(reservation_id)
        return Result(404, {"error": "not_found"}) if row is None else Result(200, public(row))

    def my_bookings(self, guest_id: str, consistency: str = "read_your_writes") -> dict:
        """A guest's reservations: ``primary``, ``replica`` (may miss a fresh booking) or ``read_your_writes``."""
        now = self.clock.now()
        applied = self.replica.catch_up(now)
        if consistency == "primary":
            source = "primary"
        elif consistency == "replica":
            source = "replica"
        elif consistency == "read_your_writes":
            with self._lock:
                need = self.session_lsn.get(guest_id, 0)
            source = "replica" if applied >= need else "primary"
        else:
            raise BadRequest("consistency must be primary, replica or read_your_writes")
        rows = self.inventory.reservations_for_guest(guest_id) if source == "primary" \
            else self.replica.for_guest(guest_id)
        self.m.reads.inc(source=source)
        return {"guest_id": guest_id, "source": source, "replica_lag_s": round(self.replica.lag(now), 3),
                "reservations": [public(r) for r in rows]}

    # -- cancel and modify ---------------------------------------------------------
    def _first_night_cents(self, row: dict) -> int:
        store = self.inventory.for_reservation(row["reservation_id"])
        return store.night_row(row["hotel_id"], row["room_type"], row["check_in"])["rate_cents"] * row["rooms"]

    def cancel(self, reservation_id: str) -> Result:
        """Cancel under the policy: release every night, then refund or charge the fee. Idempotent.

        ``fee_cents`` of the row is the sum of every fee: what earlier late
        changes cost stays paid.
        """
        while True:
            row = self._find(reservation_id)
            if row is None:
                return Result(404, {"error": "not_found"})
            if row["status"] in ("cancelled", "expired"):
                return Result(200, {**public(row), "rule": "already_" + row["status"]}, replayed=True)
            store = self.inventory.for_reservation(reservation_id)
            fee, rule = 0, "free"
            if row["status"] == "confirmed":
                fee, rule = self.policy.assess(self.today(), row["check_in"], self._first_night_cents(row))
                if fee is None:
                    return Result(409, {"error": "stay_started", "message": "the stay has started; ask the hotel"})
            refund = max(0, row["amount_cents"] - fee) if row["payment_mode"] == "pay_now" else 0
            charge = fee if row["payment_mode"] == "pay_at_hotel" else 0
            try:
                out = store.release(reservation_id, "cancelled", fee_cents=row["fee_cents"] + fee,
                                    charged_cents=row["charged_cents"] + charge - refund,
                                    only_if=lambda r, v=row["version"]: r["version"] == v)
                break
            except InvalidState:
                continue  # confirmed, changed or ended since we read it: decide again from the new row
        self.publish()
        self._wrote(out)
        if refund:
            self.settle("refund", f"{reservation_id}:refund",
                        lambda: self.payments.refund(f"{reservation_id}:refund", reservation_id, refund))
        elif charge:
            self.settle("fee", f"{reservation_id}:fee", lambda: self.payments.charge_guaranteed(
                f"{reservation_id}:fee", reservation_id, f"{reservation_id}:guarantee", charge))
        elif row["status"] == "held":
            self._return_unused_charge(out)
        self.m.cancellations.inc(rule=rule)
        return Result(200, {**public(out), "rule": rule, "refund_cents": refund})

    def modify(self, reservation_id: str, check_in: str, check_out: str) -> Result:
        """Change the dates: release the old nights and reserve the new ones in one transaction.

        If any new night is full the answer is 409 and the old booking is
        untouched. Inside the fee window the one-night fee applies (a date
        change is a cancel plus a rebook) and is never given back. Pay-now
        bookings are charged or refunded the price difference.
        """
        try:
            new_nights = nights(check_in, check_out)
        except InvalidStay as err:
            raise BadRequest(str(err)) from None
        while True:
            row = self._find(reservation_id)
            if row is None:
                return Result(404, {"error": "not_found"})
            if row["status"] != "confirmed":
                return Result(409, {"error": f"reservation_{row['status']}"})
            if new_nights[0] < self.today():
                raise BadRequest("the new check_in is in the past")
            fee, rule = self.policy.assess(self.today(), row["check_in"], self._first_night_cents(row))
            if fee is None:
                return Result(409, {"error": "stay_started"})
            store = self.inventory.for_reservation(reservation_id)
            try:
                old, new = store.modify(reservation_id, check_in, check_out, fee, row["version"])
                break
            except InvalidState:
                continue  # changed or cancelled since we read it: decide again from the new row
            except SoldOut as err:
                res = self._no_room(err)
                self.m.modifications.inc(result=res.body["error"])
                if res.status == 409:
                    res.body = {"error": "sold_out", "night": err.night,
                                "message": "the new dates are not available; your booking is unchanged"}
                return res
        self.publish()
        self._wrote(new)
        diff = new["charged_cents"] - old["charged_cents"]  # what this change, and no other, has to move
        if old["payment_mode"] == "pay_now":
            op, key, card_key = "charge", f"{reservation_id}:modify-{new['version']}", f"{reservation_id}:charge"
        else:
            op, key, card_key = "fee", f"{reservation_id}:fee-{new['version']}", f"{reservation_id}:guarantee"
        if diff > 0:
            self.settle(op, key, lambda: self.payments.charge_guaranteed(key, reservation_id, card_key, diff))
        elif diff < 0:
            self.settle("refund", key, lambda: self.payments.refund(key, reservation_id, -diff))
        self.m.modifications.inc(result="changed")
        return Result(200, {**public(new), "rule": rule, "previous": {"check_in": old["check_in"],
                                                                      "check_out": old["check_out"],
                                                                      "amount_cents": old["amount_cents"]}})

    def audit(self) -> dict:
        """Inventory invariants over every shard plus idempotency and payment checks."""
        return {**self.inventory.audit(), "double_charges": self.payments.double_charges(),
                "idempotency_keys": self.idem.count()}
