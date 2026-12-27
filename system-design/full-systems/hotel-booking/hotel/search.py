"""Rates and availability search: a precomputed cache per city and night, refreshed by events.

Searching is most of the traffic (people look at many hotels and dates
before they book one, and travel sites query hotels for their own search
pages), and a search touches **every hotel of a city for every night** of
the stay. Running that on the inventory database means a scatter-gather
over every shard for every keystroke. So search reads a separate index:

* :class:`AvailabilityCache` keeps, per ``(city, night)``, a map from
  ``(hotel_id, room_type)`` to ``[sellable, rate_cents, version]``. A search
  for three nights reads three maps and takes the minimum per room type.
* Every committed change to an inventory row becomes an event (see
  :meth:`hotel.inventory.InventoryStore.drain_changes`) with the row's new
  version; :class:`EventBus` delivers it after a lag (and, to test
  robustness, with jitter that can reorder events).
* The cache applies an event only if its version is newer than what it
  holds, so a late, older event can never overwrite a newer one.

The cache is therefore **eventually consistent**: for ``lag`` seconds after
a booking it can still show a room that is gone. That is acceptable for
search because the booking itself never trusts it: the hold is a
conditional write on the inventory shard, which is the source of truth.
The cost of staleness is a guest who clicks a room and hears "sold out";
:meth:`AvailabilityCache.repair` (read repair) shrinks that window by
writing the shard's answer back into the cache the moment a hold fails.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
import threading

from hotel.model import nights


class EventBus:
    """In-process stand-in for a log or queue: events become visible ``lag_s`` (+ jitter) after publish."""

    def __init__(self, lag_s: float = 0.0, jitter_s: float = 0.0, seed: int = 7) -> None:
        """Deliver every event ``lag_s`` seconds after it was published, plus up to ``jitter_s`` more."""
        self.lag_s = lag_s
        self.jitter_s = jitter_s
        self._rng = random.Random(seed)
        self._heap: list[tuple[float, int, dict]] = []
        self._seq = itertools.count()
        self._lock = threading.Lock()
        self.published = 0
        self.delivered = 0

    def publish(self, events: list[dict], now: float) -> None:
        """Queue events committed at ``now``."""
        with self._lock:
            for ev in events:
                extra = self._rng.uniform(0, self.jitter_s) if self.jitter_s else 0.0
                heapq.heappush(self._heap, (now + self.lag_s + extra, next(self._seq), {**ev, "published_at": now}))
                self.published += 1

    def due(self, now: float) -> list[dict]:
        """Pop every event whose delivery time has come, in delivery order."""
        out: list[dict] = []
        with self._lock:
            while self._heap and self._heap[0][0] <= now:
                out.append(heapq.heappop(self._heap)[2])
            self.delivered += len(out)
        return out

    def next_due(self) -> float | None:
        """When the next event will be delivered (None if nothing is pending)."""
        with self._lock:
            return self._heap[0][0] if self._heap else None

    def oldest_pending_age(self, now: float) -> float:
        """Age of the oldest event not yet delivered (0 when caught up): the cache's staleness bound."""
        with self._lock:
            if not self._heap:
                return 0.0
            return max(0.0, now - min(e[2]["published_at"] for e in self._heap))

    def __len__(self) -> int:
        with self._lock:
            return len(self._heap)


class AvailabilityCache:
    """Search index: per (city, night), sellable rooms and rate of every hotel and room type."""

    def __init__(self, versioned: bool = True) -> None:
        """``versioned=False`` is the bug kept for the lesson: apply every event, even an older one."""
        self.versioned = versioned
        self._data: dict[tuple[str, str], dict[tuple[str, str], list[int]]] = {}
        self._lock = threading.Lock()
        self.applied = 0
        self.ignored_stale = 0
        self.repairs = 0

    def load(self, stores) -> int:
        """Full rebuild from the inventory stores. Returns rows.

        The live service does this once, at start. In production run it (or a comparison with
        :func:`stale_entries`) on a schedule too, as the safety net for an event that was lost.
        """
        n = 0
        with self._lock:
            self._data.clear()
            for store in stores:
                with store.lock:
                    rows = store.conn.execute(
                        "SELECT h.city, i.hotel_id, i.room_type, i.night, "
                        "i.total_inventory + i.overbook_allowance - i.total_reserved AS sellable, i.rate_cents, "
                        "i.version FROM room_inventory i JOIN hotels h ON h.hotel_id = i.hotel_id").fetchall()
                for r in rows:
                    self._data.setdefault((r["city"], r["night"]), {})[(r["hotel_id"], r["room_type"])] = [
                        r["sellable"], r["rate_cents"], r["version"]]
                    n += 1
        return n

    def apply(self, ev: dict) -> bool:
        """Apply one inventory event; False if it was older than what the cache already has."""
        key = (ev["hotel_id"], ev["room_type"])
        with self._lock:
            night_map = self._data.setdefault((ev["city"], ev["night"]), {})
            cur = night_map.get(key)
            if self.versioned and cur is not None and ev["version"] <= cur[2]:
                self.ignored_stale += 1
                return False
            night_map[key] = [ev["sellable"], ev["rate_cents"], ev["version"]]
            self.applied += 1
            return True

    def repair(self, ev: dict) -> bool:
        """Read repair: write a value just read from the shard (a failed hold's answer) straight in."""
        self.repairs += 1
        return self.apply(ev)

    def entry(self, city: str, night: str, hotel_id: str, room_type: str) -> list[int] | None:
        """``[sellable, rate_cents, version]`` or None."""
        with self._lock:
            cur = self._data.get((city, night), {}).get((hotel_id, room_type))
            return list(cur) if cur else None

    def sellable(self, city: str, hotel_id: str, room_type: str, check_in: str, check_out: str) -> int:
        """What the cache believes is sellable for the whole stay (the minimum over its nights)."""
        values = [self.entry(city, n, hotel_id, room_type) for n in nights(check_in, check_out)]
        return min((v[0] for v in values if v), default=0) if all(values) else 0

    def search(self, city: str, check_in: str, check_out: str, rooms: int = 1) -> tuple[list[dict], int]:
        """Hotels with ``rooms`` sellable on every night: (results sorted by price, entries read)."""
        ns = nights(check_in, check_out)
        with self._lock:
            maps = [self._data.get((city, n), {}) for n in ns]
            touched = sum(len(m) for m in maps)
            first = maps[0]
            out = []
            for key in first:
                vals = [m.get(key) for m in maps]
                if not all(vals):
                    continue
                available = min(v[0] for v in vals)
                if available >= rooms:
                    out.append({"hotel_id": key[0], "room_type": key[1], "available": available,
                                "total_cents": sum(v[1] for v in vals) * rooms})
        out.sort(key=lambda r: (r["total_cents"], r["hotel_id"], r["room_type"]))
        return out, touched

    def snapshot(self) -> dict[tuple[str, str, str, str], int]:
        """Every entry's sellable value (for comparing the cache with the truth in tests)."""
        with self._lock:
            return {(c, n, h, t): v[0] for (c, n), m in self._data.items() for (h, t), v in m.items()}

    def entries(self) -> int:
        """How many (city, night, hotel, room type) entries the cache holds."""
        with self._lock:
            return sum(len(m) for m in self._data.values())


def stale_entries(cache: AvailabilityCache, stores) -> int:
    """Entries whose sellable value differs from the inventory shards (0 once the cache has caught up)."""
    truth: dict[tuple[str, str, str, str], int] = {}
    for store in stores:
        with store.lock:
            for r in store.conn.execute(
                    "SELECT h.city, i.night, i.hotel_id, i.room_type, "
                    "i.total_inventory + i.overbook_allowance - i.total_reserved AS sellable "
                    "FROM room_inventory i JOIN hotels h ON h.hotel_id = i.hotel_id"):
                truth[(r["city"], r["night"], r["hotel_id"], r["room_type"])] = r["sellable"]
    snap = cache.snapshot()
    return sum(1 for k, v in truth.items() if snap.get(k) != v)
