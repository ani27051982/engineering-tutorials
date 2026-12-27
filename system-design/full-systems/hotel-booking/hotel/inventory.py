"""The inventory store: sqlite3 tables for hotels, room types, per-night inventory and reservations.

Inventory is counted per **hotel, room type and night**, not per physical
room. A guest books "a standard double for the nights of 30 April and
1 May", not "room 412"; the front desk assigns room numbers at check-in.
Counting is what makes the hot path one small ``UPDATE`` per night instead
of a search for a free room, and it is how large hotel chains and online
travel agencies describe their inventory (an allotment of N rooms of a type
per date).

Tables (see :data:`SCHEMA`):

* ``hotels(hotel_id PK, city, name, stars)`` with an index on ``city``;
* ``room_types(hotel_id, room_type) PK``, a description and a base rate;
* ``room_inventory(hotel_id, room_type, night) PK`` with ``total_inventory``,
  ``overbook_allowance``, ``total_reserved``, the night's ``rate_cents`` and a
  ``version``, and the rule that matters most, enforced by the database
  itself: ``CHECK (total_reserved <= total_inventory + overbook_allowance)``;
* ``reservations(reservation_id PK)`` with ``UNIQUE (guest_id, idem_key)``,
  an index on ``(guest_id, check_in)`` for "my bookings" and one on
  ``(status, hold_expires_at)`` for the hold sweeper.

A stay of several nights must reserve **every** night or none:
:meth:`InventoryStore.hold` does all of it inside one transaction, with one
conditional ``UPDATE ... WHERE total_reserved + n <= total_inventory +
overbook_allowance`` per night. :meth:`reserve_nights_one_by_one` is the
classic bug kept for the lesson: each night in its own transaction, so a
sold-out third night leaves the first two reserved by nobody.

Every committed change to an inventory row is captured (like an outbox or
change data capture) and handed to the search cache by
:meth:`drain_changes`, with the row's new version so the cache can ignore
events that arrive out of order.

One store is one shard. It owns one sqlite3 connection (in autocommit mode,
with explicit ``BEGIN IMMEDIATE`` transactions) guarded by a lock, like a
database primary that serialises writes.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sqlite3
import threading
from collections import defaultdict
from collections.abc import Callable, Iterable, Iterator
from contextlib import contextmanager

from hotel.model import add_days, nights, parse_day

SCHEMA = """
CREATE TABLE IF NOT EXISTS hotels (
    hotel_id TEXT PRIMARY KEY,
    city     TEXT NOT NULL,
    name     TEXT NOT NULL,
    stars    INTEGER NOT NULL CHECK (stars BETWEEN 1 AND 5)
);
CREATE INDEX IF NOT EXISTS hotels_by_city ON hotels (city);

CREATE TABLE IF NOT EXISTS room_types (
    hotel_id        TEXT NOT NULL REFERENCES hotels (hotel_id),
    room_type       TEXT NOT NULL,
    name            TEXT NOT NULL,
    max_guests      INTEGER NOT NULL CHECK (max_guests > 0),
    base_rate_cents INTEGER NOT NULL CHECK (base_rate_cents > 0),
    PRIMARY KEY (hotel_id, room_type)
);

CREATE TABLE IF NOT EXISTS room_inventory (
    hotel_id           TEXT NOT NULL,
    room_type          TEXT NOT NULL,
    night              TEXT NOT NULL,
    total_inventory    INTEGER NOT NULL CHECK (total_inventory >= 0),
    overbook_allowance INTEGER NOT NULL DEFAULT 0 CHECK (overbook_allowance >= 0),
    total_reserved     INTEGER NOT NULL DEFAULT 0 CHECK (total_reserved >= 0),
    rate_cents         INTEGER NOT NULL CHECK (rate_cents > 0),
    version            INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (hotel_id, room_type, night),
    CHECK (total_reserved <= total_inventory + overbook_allowance)
) WITHOUT ROWID;

CREATE TABLE IF NOT EXISTS reservations (
    reservation_id  TEXT PRIMARY KEY,
    guest_id        TEXT NOT NULL,
    hotel_id        TEXT NOT NULL,
    room_type       TEXT NOT NULL,
    check_in        TEXT NOT NULL,
    check_out       TEXT NOT NULL,
    rooms           INTEGER NOT NULL CHECK (rooms > 0),
    status          TEXT NOT NULL CHECK (status IN ('held', 'confirmed', 'cancelled', 'expired')),
    payment_mode    TEXT,
    amount_cents    INTEGER NOT NULL,
    charged_cents   INTEGER NOT NULL DEFAULT 0,
    fee_cents       INTEGER NOT NULL DEFAULT 0,
    hold_expires_at REAL,
    created_at      REAL NOT NULL,
    channel         TEXT NOT NULL DEFAULT 'direct',
    idem_key        TEXT,
    fingerprint     TEXT,
    version         INTEGER NOT NULL DEFAULT 0,
    CHECK (check_in < check_out),
    UNIQUE (guest_id, idem_key)
);
CREATE INDEX IF NOT EXISTS reservations_by_guest ON reservations (guest_id, check_in);
CREATE INDEX IF NOT EXISTS reservations_expiring ON reservations (status, hold_expires_at);
"""

#: Reservation statuses that hold inventory.
ACTIVE = ("held", "confirmed")


class SoldOut(Exception):
    """At least one night has no sellable room left (``night`` says which)."""

    def __init__(self, hotel_id: str, room_type: str, night: str, reason: str = "sold_out") -> None:
        super().__init__(f"{hotel_id}/{room_type} has no room for the night of {night} ({reason})")
        self.hotel_id, self.room_type, self.night, self.reason = hotel_id, room_type, night, reason


class NotFound(Exception):
    """No reservation with that id on this shard."""


class InvalidState(Exception):
    """The reservation is not in a state that allows the operation (``status`` says which)."""

    def __init__(self, reservation_id: str, status: str, wanted: str) -> None:
        super().__init__(f"reservation {reservation_id} is {status}; cannot {wanted}")
        self.reservation_id, self.status, self.wanted = reservation_id, status, wanted


class KeyReused(Exception):
    """The guest already used this idempotency key for another request body."""


class HoldExpired(Exception):
    """The hold ran out before it was confirmed; its rooms were released."""


def weekend_rate(night: str, base_cents: int) -> int:
    """Default nightly rate: Friday and Saturday nights cost 25% more."""
    return base_cents * 5 // 4 if parse_day(night).weekday() in (4, 5) else base_cents


class InventoryStore:
    """One shard: hotels, inventory and reservations in one sqlite3 database."""

    def __init__(self, path: str = ":memory:", name: str = "shard-0", busy_timeout_ms: int = 5000) -> None:
        """Open (and create if needed) the database at ``path``."""
        self.name = name
        self.path = path
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute(f"PRAGMA busy_timeout = {int(busy_timeout_ms)}")
        self.lock = threading.RLock()
        self.statements = 0
        self._in_tx = False
        self._touched: set[tuple[str, str, str]] = set()
        self._changes: list[dict] = []
        self._city: dict[str, str] = {}
        with self.lock:
            self.conn.executescript(SCHEMA)

    # -- low level ------------------------------------------------------------
    def _exec(self, sql: str, params: Iterable = ()) -> sqlite3.Cursor:
        self.statements += 1
        return self.conn.execute(sql, tuple(params))

    @contextmanager
    def transaction(self) -> Iterator[None]:
        """``BEGIN IMMEDIATE`` ... ``COMMIT`` (``ROLLBACK`` on any exception), under the shard lock.

        IMMEDIATE takes the write lock at ``BEGIN``, so two transactions on the
        same database never deadlock on a lock upgrade. Changes to inventory
        rows are captured only once the transaction has committed.
        """
        with self.lock:
            if self._in_tx:
                raise RuntimeError("nested transactions are not supported")
            self._exec("BEGIN IMMEDIATE")
            self._in_tx = True
            self._touched = set()
            try:
                yield
            except BaseException:
                self._exec("ROLLBACK")
                self._in_tx = False
                self._touched = set()
                raise
            self._exec("COMMIT")
            self._in_tx = False
            self._capture(self._touched)
            self._touched = set()

    def _capture(self, keys: Iterable[tuple[str, str, str]]) -> None:
        """Turn committed row changes into events for the search cache (not counted as statements)."""
        for hotel_id, room_type, night in sorted(keys):
            row = self.conn.execute(
                "SELECT total_inventory + overbook_allowance - total_reserved AS sellable, rate_cents, version "
                "FROM room_inventory WHERE hotel_id = ? AND room_type = ? AND night = ?",
                (hotel_id, room_type, night)).fetchone()
            if row is not None:
                self._changes.append({"city": self.city_of(hotel_id), "hotel_id": hotel_id, "room_type": room_type,
                                      "night": night, "sellable": row["sellable"], "rate_cents": row["rate_cents"],
                                      "version": row["version"]})

    def drain_changes(self) -> list[dict]:
        """Committed inventory changes since the last call, oldest first."""
        with self.lock:
            out, self._changes = self._changes, []
            return out

    def city_of(self, hotel_id: str) -> str:
        """The hotel's city (cached; hotels do not move between cities)."""
        with self.lock:
            city = self._city.get(hotel_id)
            if city is None:
                row = self.conn.execute("SELECT city FROM hotels WHERE hotel_id = ?", (hotel_id,)).fetchone()
                if row is None:
                    return ""  # not cached: clients can send any number of hotel ids that do not exist
                city = self._city[hotel_id] = row["city"]
            return city

    # -- loading -----------------------------------------------------------------
    def add_hotel(self, hotel_id: str, city: str, name: str, stars: int, room_types: list[dict],
                  first_night: str, n_nights: int, rate_fn: Callable[[str, int], int] = weekend_rate) -> int:
        """Insert a hotel, its room types and one inventory row per room type and night.

        Each room type is ``{"room_type", "name", "max_guests", "rooms", "base_rate_cents",
        "overbook_pct"}``; the overbooking allowance is ``rooms * overbook_pct // 100``.
        Returns the number of inventory rows written.
        """
        days = [add_days(first_night, i) for i in range(n_nights)]
        rows = 0
        with self.transaction():
            self._exec("INSERT INTO hotels (hotel_id, city, name, stars) VALUES (?, ?, ?, ?)",
                       (hotel_id, city, name, stars))
            for rt in room_types:
                self._exec("INSERT INTO room_types (hotel_id, room_type, name, max_guests, base_rate_cents) "
                           "VALUES (?, ?, ?, ?, ?)",
                           (hotel_id, rt["room_type"], rt["name"], rt["max_guests"], rt["base_rate_cents"]))
                allowance = rt["rooms"] * rt.get("overbook_pct", 0) // 100
                self.statements += 1
                self.conn.executemany(
                    "INSERT INTO room_inventory (hotel_id, room_type, night, total_inventory, overbook_allowance, "
                    "rate_cents) VALUES (?, ?, ?, ?, ?, ?)",
                    [(hotel_id, rt["room_type"], d, rt["rooms"], allowance, rate_fn(d, rt["base_rate_cents"]))
                     for d in days])
                rows += len(days)
        self._city[hotel_id] = city
        return rows

    def set_overbooking(self, hotel_id: str, room_type: str, pct: int) -> int:
        """Set the allowance to ``total_inventory * pct // 100`` on every night; returns rows changed.

        Lowering it below what is already reserved fails the CHECK constraint
        for that night, and the whole change rolls back.
        """
        with self.transaction():
            cur = self._exec("UPDATE room_inventory SET overbook_allowance = total_inventory * ? / 100, "
                             "version = version + 1 WHERE hotel_id = ? AND room_type = ?", (pct, hotel_id, room_type))
            self._touch_all(hotel_id, room_type)
            return cur.rowcount

    def _touch_all(self, hotel_id: str, room_type: str) -> None:
        for r in self.conn.execute("SELECT night FROM room_inventory WHERE hotel_id = ? AND room_type = ?",
                                   (hotel_id, room_type)):
            self._touched.add((hotel_id, room_type, r["night"]))

    # -- reading -------------------------------------------------------------------
    def night_row(self, hotel_id: str, room_type: str, night: str) -> dict | None:
        """One inventory row as a dict (None if there is none)."""
        with self.lock:
            row = self._exec("SELECT * FROM room_inventory WHERE hotel_id = ? AND room_type = ? AND night = ?",
                             (hotel_id, room_type, night)).fetchone()
            return dict(row) if row else None

    def hotel_availability(self, hotel_id: str, check_in: str, check_out: str) -> list[dict]:
        """Per room type and night: sellable rooms and the rate (read from this shard: always current)."""
        ns = nights(check_in, check_out)
        with self.lock:
            rows = self._exec(
                "SELECT room_type, night, total_inventory, overbook_allowance, total_reserved, rate_cents, "
                "total_inventory + overbook_allowance - total_reserved AS sellable FROM room_inventory "
                "WHERE hotel_id = ? AND night >= ? AND night <= ? ORDER BY room_type, night",
                (hotel_id, ns[0], ns[-1])).fetchall()
        return [dict(r) for r in rows]

    def search_city(self, city: str, check_in: str, check_out: str, rooms: int = 1) -> tuple[list[dict], int]:
        """Hotels in ``city`` with ``rooms`` sellable on every night: (results, inventory rows scanned).

        This is the search without a cache: it reads every inventory row of
        every hotel of the city for those nights. On a store sharded by hotel
        it has to run on every shard (scatter-gather).
        """
        ns = nights(check_in, check_out)
        with self.lock:
            rows = self._exec(
                "SELECT i.hotel_id, i.room_type, COUNT(*) AS n, "
                "MIN(i.total_inventory + i.overbook_allowance - i.total_reserved) AS available, "
                "SUM(i.rate_cents) AS stay_rate_cents "
                "FROM hotels h JOIN room_inventory i ON i.hotel_id = h.hotel_id "
                "WHERE h.city = ? AND i.night >= ? AND i.night <= ? "
                "GROUP BY i.hotel_id, i.room_type ORDER BY i.hotel_id, i.room_type",
                (city, ns[0], ns[-1])).fetchall()
        scanned = sum(r["n"] for r in rows)
        out = [{"hotel_id": r["hotel_id"], "room_type": r["room_type"], "available": r["available"],
                "total_cents": r["stay_rate_cents"] * rooms}
               for r in rows if r["n"] == len(ns) and r["available"] >= rooms]
        return out, scanned

    def reservation(self, reservation_id: str) -> dict:
        """One reservation (primary read); :class:`NotFound` if it is not on this shard."""
        with self.lock:
            row = self._exec("SELECT * FROM reservations WHERE reservation_id = ?", (reservation_id,)).fetchone()
        if row is None:
            raise NotFound(reservation_id)
        return dict(row)

    def reservations_for_guest(self, guest_id: str) -> list[dict]:
        """A guest's reservations on this shard, by check-in date (uses ``reservations_by_guest``)."""
        with self.lock:
            rows = self._exec("SELECT * FROM reservations WHERE guest_id = ? ORDER BY check_in, reservation_id",
                              (guest_id,)).fetchall()
        return [dict(r) for r in rows]

    def explain(self, sql: str, params: Iterable = ()) -> list[str]:
        """``EXPLAIN QUERY PLAN`` lines for ``sql`` (to show which index a query uses)."""
        with self.lock:
            return [r["detail"] for r in self.conn.execute("EXPLAIN QUERY PLAN " + sql, tuple(params))]

    # -- the multi-night reservation ---------------------------------------------
    def _reserve_in_tx(self, hotel_id: str, room_type: str, ns: list[str], rooms: int) -> list[int]:
        """Reserve ``rooms`` on every night (inside an open transaction); returns the nightly rates.

        One conditional UPDATE per night, in date order (so two stays always
        lock their rows in the same order). Any night with no room raises
        :class:`SoldOut` and the caller's transaction rolls everything back.
        """
        for night in ns:
            cur = self._exec(
                "UPDATE room_inventory SET total_reserved = total_reserved + ?, version = version + 1 "
                "WHERE hotel_id = ? AND room_type = ? AND night = ? "
                "AND total_reserved + ? <= total_inventory + overbook_allowance",
                (rooms, hotel_id, room_type, night, rooms))
            if cur.rowcount != 1:
                exists = self._exec("SELECT 1 FROM room_inventory WHERE hotel_id = ? AND room_type = ? AND night = ?",
                                    (hotel_id, room_type, night)).fetchone()
                raise SoldOut(hotel_id, room_type, night, "sold_out" if exists else "no_inventory")
            self._touched.add((hotel_id, room_type, night))
        rates = self._exec("SELECT rate_cents FROM room_inventory WHERE hotel_id = ? AND room_type = ? "
                           "AND night >= ? AND night <= ? ORDER BY night",
                           (hotel_id, room_type, ns[0], ns[-1])).fetchall()
        return [r["rate_cents"] for r in rates]

    def _release_in_tx(self, hotel_id: str, room_type: str, ns: list[str], rooms: int) -> None:
        for night in ns:
            self._exec("UPDATE room_inventory SET total_reserved = total_reserved - ?, version = version + 1 "
                       "WHERE hotel_id = ? AND room_type = ? AND night = ?", (rooms, hotel_id, room_type, night))
            self._touched.add((hotel_id, room_type, night))

    def reserve_nights_one_by_one(self, hotel_id: str, room_type: str, check_in: str, check_out: str,
                                  rooms: int = 1) -> dict:
        """THE BUG, kept for the lesson: each night in its own transaction, no rollback.

        Returns ``{"reserved": [...nights reserved...], "failed": night or None}``.
        When a later night is sold out the earlier nights stay reserved, but
        no reservation row covers them: rooms leak until someone notices
        (``audit()`` reports them as drift).
        """
        done: list[str] = []
        for night in nights(check_in, check_out):
            try:
                with self.transaction():
                    self._reserve_in_tx(hotel_id, room_type, [night], rooms)
            except SoldOut:
                return {"reserved": done, "failed": night}
            done.append(night)
        return {"reserved": done, "failed": None}

    def reserve_nights_atomic(self, hotel_id: str, room_type: str, check_in: str, check_out: str,
                              rooms: int = 1) -> list[int]:
        """Every night or none, in one transaction; returns the nightly rates or raises :class:`SoldOut`."""
        ns = nights(check_in, check_out)
        with self.transaction():
            return self._reserve_in_tx(hotel_id, room_type, ns, rooms)

    def release_nights(self, hotel_id: str, room_type: str, check_in: str, check_out: str, rooms: int = 1) -> None:
        """Give ``rooms`` back on every night of the stay (one transaction)."""
        with self.transaction():
            self._release_in_tx(hotel_id, room_type, nights(check_in, check_out), rooms)

    # -- reservation lifecycle -----------------------------------------------------
    def hold(self, r: dict) -> tuple[dict, bool]:
        """Reserve the nights and insert a ``held`` reservation, atomically: (row, replayed).

        ``r`` has ``reservation_id, guest_id, hotel_id, room_type, check_in,
        check_out, rooms, hold_expires_at, created_at`` and optionally
        ``idem_key, fingerprint, channel``. If the guest already has a
        reservation with this idempotency key, that row is returned
        (``replayed`` True) and nothing is reserved again: the
        ``UNIQUE (guest_id, idem_key)`` constraint is the last line of defence
        against a double booking, even if two copies of a request get past
        the idempotency store at the same moment. If that row was made for
        another body (another fingerprint), :class:`KeyReused` is raised.
        """
        ns = nights(r["check_in"], r["check_out"])
        with self.transaction():
            if r.get("idem_key"):
                row = self._exec("SELECT * FROM reservations WHERE guest_id = ? AND idem_key = ?",
                                 (r["guest_id"], r["idem_key"])).fetchone()
                if row is not None:
                    if row["fingerprint"] != r.get("fingerprint"):
                        raise KeyReused(r["idem_key"])
                    return dict(row), True
            rates = self._reserve_in_tx(r["hotel_id"], r["room_type"], ns, r["rooms"])
            amount = sum(rates) * r["rooms"]
            self._exec(
                "INSERT INTO reservations (reservation_id, guest_id, hotel_id, room_type, check_in, check_out, rooms, "
                "status, amount_cents, hold_expires_at, created_at, channel, idem_key, fingerprint) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, 'held', ?, ?, ?, ?, ?, ?)",
                (r["reservation_id"], r["guest_id"], r["hotel_id"], r["room_type"], r["check_in"], r["check_out"],
                 r["rooms"], amount, r["hold_expires_at"], r["created_at"], r.get("channel", "direct"),
                 r.get("idem_key"), r.get("fingerprint")))
            row = self._exec("SELECT * FROM reservations WHERE reservation_id = ?", (r["reservation_id"],)).fetchone()
            return dict(row), False

    def confirm(self, reservation_id: str, payment_mode: str, charged_cents: int, now: float) -> dict:
        """``held`` -> ``confirmed``. Idempotent on a confirmed row; :class:`HoldExpired` if too late."""
        expired = False
        with self.transaction():
            row = self._row(reservation_id)
            if row["status"] == "confirmed":
                return row
            if row["status"] != "held":
                raise InvalidState(reservation_id, row["status"], "confirm")
            if row["hold_expires_at"] is not None and row["hold_expires_at"] <= now:
                self._release_in_tx(row["hotel_id"], row["room_type"], nights(row["check_in"], row["check_out"]),
                                    row["rooms"])
                self._exec("UPDATE reservations SET status = 'expired', version = version + 1 "
                           "WHERE reservation_id = ?", (reservation_id,))
                expired = True
            else:
                self._exec("UPDATE reservations SET status = 'confirmed', payment_mode = ?, charged_cents = ?, "
                           "hold_expires_at = NULL, version = version + 1 WHERE reservation_id = ?",
                           (payment_mode, charged_cents, reservation_id))
            row = self._row(reservation_id)
        if expired:
            raise HoldExpired(reservation_id)
        return row

    def release(self, reservation_id: str, status: str, fee_cents: int | None = None,
                charged_cents: int | None = None, free_key: bool = False,
                only_if: Callable[[dict], bool] | None = None) -> dict:
        """Cancel or expire: give every night back and set ``status``, in one transaction.

        Idempotent: releasing a cancelled or expired reservation returns it unchanged.
        ``fee_cents`` and ``charged_cents`` are the new totals of the row (left as they are when None).
        ``free_key`` clears the row's idempotency key (a compensated hold), so a
        retry with the same key books afresh instead of replaying a cancelled row.
        ``only_if`` gets the row as it is inside the transaction; if it says no,
        nothing changes and :class:`InvalidState` is raised. A caller that decided
        on a row it read earlier needs it: the row may have been confirmed since.
        """
        if status not in ("cancelled", "expired"):
            raise ValueError(status)
        with self.transaction():
            row = self._row(reservation_id)
            if only_if is not None and not only_if(row):
                raise InvalidState(reservation_id, row["status"], "release")
            if row["status"] in ("cancelled", "expired"):
                if free_key:
                    self._exec("UPDATE reservations SET idem_key = NULL WHERE reservation_id = ?", (reservation_id,))
                return row
            self._release_in_tx(row["hotel_id"], row["room_type"], nights(row["check_in"], row["check_out"]),
                                row["rooms"])
            self._exec("UPDATE reservations SET status = ?, fee_cents = ?, charged_cents = ?, hold_expires_at = NULL, "
                       "idem_key = CASE WHEN ? THEN NULL ELSE idem_key END, version = version + 1 "
                       "WHERE reservation_id = ?",
                       (status, row["fee_cents"] if fee_cents is None else fee_cents,
                        row["charged_cents"] if charged_cents is None else charged_cents, free_key, reservation_id))
            return self._row(reservation_id)

    def modify(self, reservation_id: str, check_in: str, check_out: str, fee_cents: int = 0,
               version: int | None = None) -> tuple[dict, dict]:
        """Change the dates as cancel + rebook **in one transaction**: (old row, new row).

        The old nights are released and the new nights reserved together; if
        any new night is sold out, :class:`SoldOut` is raised and the old
        booking is exactly as it was (nights shared by both stays are never
        given up, so a full hotel can still move a guest by one night).

        The new totals are written in the same transaction: ``fee_cents`` is
        added to the row's fees, and ``charged_cents`` moves by the fee plus,
        for a pay-now booking, the price difference. The money to move is then
        ``new - old``, so changes that follow each other can never both start
        from the same old total. ``version`` is the row version the caller
        decided on: if the row has changed since, :class:`InvalidState`.
        """
        new_nights = nights(check_in, check_out)
        with self.transaction():
            old = self._row(reservation_id)
            if old["status"] not in ACTIVE or (version is not None and old["version"] != version):
                raise InvalidState(reservation_id, old["status"], "modify")
            self._release_in_tx(old["hotel_id"], old["room_type"], nights(old["check_in"], old["check_out"]),
                                old["rooms"])
            rates = self._reserve_in_tx(old["hotel_id"], old["room_type"], new_nights, old["rooms"])
            amount = sum(rates) * old["rooms"]
            owed = fee_cents + (amount - old["amount_cents"] if old["payment_mode"] == "pay_now" else 0)
            self._exec("UPDATE reservations SET check_in = ?, check_out = ?, amount_cents = ?, "
                       "fee_cents = fee_cents + ?, charged_cents = charged_cents + ?, version = version + 1 "
                       "WHERE reservation_id = ?", (check_in, check_out, amount, fee_cents, owed, reservation_id))
            new = self._row(reservation_id)
        return old, new

    def expiring_holds(self, now: float) -> list[str]:
        """Ids of holds whose time is up (uses the ``reservations_expiring`` index)."""
        with self.lock:
            rows = self._exec("SELECT reservation_id FROM reservations WHERE status = 'held' "
                              "AND hold_expires_at <= ? ORDER BY hold_expires_at, reservation_id", (now,)).fetchall()
        return [r["reservation_id"] for r in rows]

    def _row(self, reservation_id: str) -> dict:
        row = self._exec("SELECT * FROM reservations WHERE reservation_id = ?", (reservation_id,)).fetchone()
        if row is None:
            raise NotFound(reservation_id)
        return dict(row)

    # -- single-night primitives for the concurrency comparison ---------------
    def read_night(self, hotel_id: str, room_type: str, night: str) -> dict:
        """``SELECT total_reserved, version ...``: the read half of read-check-write."""
        with self.lock:
            row = self._exec("SELECT total_inventory, overbook_allowance, total_reserved, version FROM room_inventory "
                             "WHERE hotel_id = ? AND room_type = ? AND night = ?",
                             (hotel_id, room_type, night)).fetchone()
        return dict(row)

    def write_reserved_blind(self, hotel_id: str, room_type: str, night: str, value: int) -> None:
        """``UPDATE ... SET total_reserved = ?``: no condition (the lost-update bug when not under a lock)."""
        with self.transaction():
            self._exec("UPDATE room_inventory SET total_reserved = ?, version = version + 1 "
                       "WHERE hotel_id = ? AND room_type = ? AND night = ?", (value, hotel_id, room_type, night))
            self._touched.add((hotel_id, room_type, night))

    def write_reserved_if_version(self, hotel_id: str, room_type: str, night: str, value: int, version: int) -> bool:
        """Optimistic write: ``... WHERE version = ?``; False if someone wrote in between."""
        with self.transaction():
            cur = self._exec("UPDATE room_inventory SET total_reserved = ?, version = version + 1 "
                             "WHERE hotel_id = ? AND room_type = ? AND night = ? AND version = ?",
                             (value, hotel_id, room_type, night, version))
            if cur.rowcount == 1:
                self._touched.add((hotel_id, room_type, night))
            return cur.rowcount == 1

    def increment_if_available(self, hotel_id: str, room_type: str, night: str, rooms: int = 1) -> bool:
        """Conditional write in one statement: ``... WHERE total_reserved + n <= total + allowance``."""
        try:
            with self.transaction():
                self._reserve_in_tx(hotel_id, room_type, [night], rooms)
            return True
        except SoldOut:
            return False

    def reserve_pessimistic(self, hotel_id: str, room_type: str, night: str, rooms: int = 1) -> bool:
        """Lock, read, check, write, commit. sqlite3 has no row locks: ``BEGIN IMMEDIATE`` locks the database.

        A server database would use ``SELECT ... FOR UPDATE`` on the row; the
        shape (hold the lock across the read, the decision and the write) is
        the same, and so is the cost: the lock is held for a whole round trip.
        """
        with self.transaction():
            row = self._exec("SELECT total_inventory + overbook_allowance - total_reserved AS sellable "
                             "FROM room_inventory WHERE hotel_id = ? AND room_type = ? AND night = ?",
                             (hotel_id, room_type, night)).fetchone()
            if row is None or row["sellable"] < rooms:
                return False
            self._exec("UPDATE room_inventory SET total_reserved = total_reserved + ?, version = version + 1 "
                       "WHERE hotel_id = ? AND room_type = ? AND night = ?", (rooms, hotel_id, room_type, night))
            self._touched.add((hotel_id, room_type, night))
            return True

    def raw_increment(self, hotel_id: str, room_type: str, night: str, rooms: int = 1) -> None:
        """``UPDATE ... SET total_reserved = total_reserved + n`` with no condition: the CHECK constraint decides."""
        with self.transaction():
            self._exec("UPDATE room_inventory SET total_reserved = total_reserved + ?, version = version + 1 "
                       "WHERE hotel_id = ? AND room_type = ? AND night = ?", (rooms, hotel_id, room_type, night))
            self._touched.add((hotel_id, room_type, night))

    # -- invariants ----------------------------------------------------------------
    def audit(self) -> dict:
        """Check the two inventory invariants on every row of this shard.

        * ``over_allowance``: nights with ``total_reserved > total_inventory +
          overbook_allowance`` (the CHECK constraint makes this 0; a lost
          update can still sell more than the counter says, which is drift);
        * ``drift``: nights whose ``total_reserved`` differs from the rooms of
          the active (held or confirmed) reservations covering that night.
        """
        with self.lock:
            inv = self.conn.execute("SELECT hotel_id, room_type, night, total_inventory, overbook_allowance, "
                                    "total_reserved FROM room_inventory").fetchall()
            res = self.conn.execute("SELECT hotel_id, room_type, check_in, check_out, rooms FROM reservations "
                                    "WHERE status IN ('held', 'confirmed')").fetchall()
        expected: dict[tuple[str, str, str], int] = defaultdict(int)
        for r in res:
            for night in nights(r["check_in"], r["check_out"]):
                expected[(r["hotel_id"], r["room_type"], night)] += r["rooms"]
        over = sum(1 for r in inv if r["total_reserved"] > r["total_inventory"] + r["overbook_allowance"])
        drift_rows = [(r["hotel_id"], r["room_type"], r["night"], r["total_reserved"],
                       expected.get((r["hotel_id"], r["room_type"], r["night"]), 0))
                      for r in inv if r["total_reserved"] != expected.get((r["hotel_id"], r["room_type"], r["night"]), 0)]
        sold_beyond = sum(max(0, exp - (r["total_inventory"] + r["overbook_allowance"]))
                          for r in inv for exp in [expected.get((r["hotel_id"], r["room_type"], r["night"]), 0)])
        return {"nights": len(inv), "reserved_room_nights": sum(r["total_reserved"] for r in inv),
                "over_allowance": over, "drift": len(drift_rows), "drift_rows": drift_rows[:10],
                "sold_beyond_allowance": sold_beyond, "active_reservations": len(res)}

    def counts_by_status(self) -> dict[str, int]:
        """Reservations by status on this shard."""
        with self.lock:
            rows = self.conn.execute("SELECT status, COUNT(*) AS n FROM reservations GROUP BY status").fetchall()
        return {r["status"]: r["n"] for r in rows}

    # -- moving hotels between shards ----------------------------------------------
    def export_hotel(self, hotel_id: str) -> dict:
        """Every row that belongs to one hotel (for a rebalance)."""
        with self.lock:
            return {table: [dict(r) for r in self.conn.execute(f"SELECT * FROM {table} WHERE hotel_id = ?",
                                                                (hotel_id,))]
                    for table in ("hotels", "room_types", "room_inventory", "reservations")}

    def import_hotel(self, rows: dict) -> int:
        """Insert rows exported by :meth:`export_hotel`; returns how many."""
        n = 0
        with self.transaction():
            for table in ("hotels", "room_types", "room_inventory", "reservations"):
                for r in rows[table]:
                    cols = list(r)
                    self._exec(f"INSERT INTO {table} ({', '.join(cols)}) VALUES ({', '.join('?' * len(cols))})",
                               [r[c] for c in cols])
                    n += 1
        if rows["hotels"]:
            self._city[rows["hotels"][0]["hotel_id"]] = rows["hotels"][0]["city"]
        return n

    def delete_hotel(self, hotel_id: str) -> None:
        """Remove one hotel's rows (after they were copied to another shard)."""
        with self.transaction():
            for table in ("reservations", "room_inventory", "room_types", "hotels"):
                self._exec(f"DELETE FROM {table} WHERE hotel_id = ?", (hotel_id,))
        self._city.pop(hotel_id, None)

    def hotel_ids(self) -> list[str]:
        """Every hotel on this shard."""
        with self.lock:
            return [r["hotel_id"] for r in self.conn.execute("SELECT hotel_id FROM hotels ORDER BY hotel_id")]

    def close(self) -> None:
        """Close the connection."""
        with self.lock:
            self.conn.close()
