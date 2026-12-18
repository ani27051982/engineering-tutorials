"""The service being scaled: a product catalogue with a read-heavy and a write-heavy endpoint.

* ``GET /products/<id>`` (about 90% of traffic) reads a product: cache, then
  a replica or the primary depending on the read policy.
* ``POST /orders`` (about 10%) reserves stock for one or more products: read,
  check, decrement, write, under a lock so two orders cannot both take the
  last unit (a lost update).

The lock is the whole story of vertical scaling. :class:`StripedLocks` with
``stripes=1`` is one global lock around the catalogue, the way a first version
is usually written: correct, but every order on every core queues behind it,
and on a big box the cores spend their time fighting over it (the retrograde
region of example 1). With ``stripes=64`` each product maps to one of 64 locks
by a stable hash, so orders for different products run in parallel. An order
for several products takes its stripes **in index order**, so two orders
for (A, B) and (B, A) cannot deadlock (``test_multi_product_orders_take_stripes_in_order``).
``stripes=0`` means no lock at all, kept only to show the lost update.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import contextlib
import itertools
import threading
import time
import zlib
from collections.abc import Iterable, Iterator
from dataclasses import dataclass, field

from scaling.cache import LocalCache
from scaling.store import ReplicatedStore


def stripe_of(key: str, stripes: int) -> int:
    """Stripe index of ``key``: CRC-32, the same in every process (never Python's ``hash``)."""
    return zlib.crc32(key.encode()) % stripes if stripes > 1 else 0


class StripedLocks:
    """``stripes`` mutexes; counts acquisitions, contended acquisitions and wait time."""

    def __init__(self, stripes: int) -> None:
        """``stripes=1`` is one global lock; ``0`` is no locking (unsafe, for the demo)."""
        if stripes < 0:
            raise ValueError("stripes must be >= 0")
        self.stripes = stripes
        self._locks = [threading.Lock() for _ in range(stripes)]
        self._stats = threading.Lock()
        self.acquired = 0
        self.contended = 0
        self.wait_s = 0.0

    def indexes(self, keys: Iterable[str]) -> list[int]:
        """The distinct stripes of ``keys``, sorted: the one lock order every caller uses."""
        if self.stripes == 0:
            return []
        return sorted({stripe_of(k, self.stripes) for k in keys})

    @contextlib.contextmanager
    def hold(self, keys: Iterable[str]) -> Iterator[float]:
        """Hold the stripes of ``keys`` (in index order); yields the seconds spent waiting."""
        taken: list[threading.Lock] = []
        waited = 0.0
        contended = 0
        try:
            for i in self.indexes(keys):
                lock = self._locks[i]
                if not lock.acquire(blocking=False):
                    contended += 1
                    started = time.perf_counter()
                    lock.acquire()
                    waited += time.perf_counter() - started
                taken.append(lock)
            with self._stats:
                self.acquired += len(taken)
                self.contended += contended
                self.wait_s += waited
            yield waited
        finally:
            for lock in reversed(taken):
                lock.release()


class OutOfStock(Exception):
    """An order asked for more units than are left; nothing was reserved."""


class UnknownProduct(KeyError):
    """No such product."""


@dataclass
class Order:
    """A placed order."""

    order_id: str
    items: list[tuple[str, int]]
    lsn: int
    lock_wait_ms: float = field(default=0.0)


class Catalog:
    """Products on a :class:`ReplicatedStore`, a node-local cache, and striped locks for orders.

    One instance is one app replica's view. ``work_s`` adds a small CPU-free
    pause inside the critical section of an order (a stand-in for the index
    update and the write round trip) so that lock contention shows in a real
    run even under the GIL.
    """

    def __init__(self, store: ReplicatedStore, stripes: int = 64, cache: LocalCache | None = None,
                 work_s: float = 0.0) -> None:
        """Create the catalogue."""
        self.store = store
        self.locks = StripedLocks(stripes)
        self.cache = cache
        self.work_s = work_s
        self._ids = itertools.count(1)
        self._id_lock = threading.Lock()

    # -- writes ---------------------------------------------------------------
    def put_product(self, product_id: str, name: str, price_cents: int, stock: int) -> int:
        """Create or replace a product; returns the LSN of the write."""
        if price_cents < 0 or stock < 0:
            raise ValueError("price and stock must be >= 0")
        with self.locks.hold([product_id]):
            lsn = self.store.write(product_id, {"id": product_id, "name": name, "price_cents": price_cents,
                                                "stock": stock})
        if self.cache is not None:
            self.cache.invalidate(product_id)
        return lsn

    def place_order(self, items: list[tuple[str, int]]) -> Order:
        """Reserve stock for every item, all or nothing. Raises OutOfStock or UnknownProduct."""
        if not items or any(qty <= 0 for _, qty in items):
            raise ValueError("an order needs items with a positive quantity")
        wanted: dict[str, int] = {}
        for pid, qty in items:
            wanted[pid] = wanted.get(pid, 0) + qty
        with self.locks.hold(wanted) as waited:
            current = {}
            for pid, qty in wanted.items():
                value = self.store.read_primary(pid).value  # writes always read the primary
                if value is None:
                    raise UnknownProduct(pid)
                if value["stock"] < qty:
                    raise OutOfStock(pid)
                current[pid] = value
            if self.work_s:
                time.sleep(self.work_s)
            lsn = 0
            for pid, qty in wanted.items():
                lsn = self.store.write(pid, {**current[pid], "stock": current[pid]["stock"] - qty})
        if self.cache is not None:
            for pid in wanted:
                self.cache.invalidate(pid)
        with self._id_lock:
            order_id = f"ord-{next(self._ids):07d}"
        return Order(order_id, sorted(wanted.items()), lsn, round(waited * 1000, 3))

    # -- reads ----------------------------------------------------------------
    def get_product(self, product_id: str, policy: str = "eventual", min_lsn: int = 0,
                    session: str = "") -> tuple[dict | None, str, int]:
        """``(product, source, lsn)``; source is ``cache``, ``primary`` or ``replica-<i>``.

        The cache is used only for ``eventual`` reads (a cached entry may be up to
        one TTL old, the same promise a replica makes); the other policies go to
        the store so their guarantee holds.
        """
        if policy == "eventual" and self.cache is not None:
            hit = self.cache.get(product_id)
            if hit is not None:
                return hit[1], "cache", hit[0]
        result = self.store.read(product_id, policy, min_lsn, session)
        if policy == "eventual" and self.cache is not None and result.value is not None:
            self.cache.put(product_id, (result.lsn, result.value))
        return result.value, result.source, result.lsn
