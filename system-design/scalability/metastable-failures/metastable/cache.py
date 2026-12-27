"""The price cache: a time to live, old values for bad days, and a floor against prices from the past.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections import Counter
from dataclasses import dataclass

from metastable.database import Row


@dataclass(slots=True)
class Entry:
    """One product in the cache. ``row`` is None for a product that does not exist."""

    row: Row | None
    fresh_until: float


class PriceCache:
    """Product to row, in the memory of the price service."""

    def __init__(self, ttl: float, keep_old: float, seed: int = 1, most: int = 100_000) -> None:
        """``keep_old`` is how long an entry may be used after its time, when the caller asks for old ones.

        ``most`` entries fit. Without a limit, somebody who asks for products that do not exist fills the memory.
        """
        self.most = most
        self.ttl = ttl
        self.keep_old = keep_old
        self._entries: dict[str, Entry] = {}
        self._floor: dict[str, int] = {}
        self._random = random.Random(seed)
        self.asked: Counter[str] = Counter()  #: who is popular; it survives a flush

    def fresh(self, product: str, now: float) -> Entry | None:
        """The entry, if it may be used without a second thought."""
        if product in self.asked:  # only products that exist; see fill
            self.asked[product] += 1
        entry = self._entries.get(product)
        return entry if entry is not None and now < entry.fresh_until else None

    def has(self, product: str, now: float) -> bool:
        """Whether a fresh entry is there, without counting the question."""
        entry = self._entries.get(product)
        return entry is not None and now < entry.fresh_until

    def old(self, product: str, now: float) -> Entry | None:
        """The entry, if it is not too old for a bad day."""
        entry = self._entries.get(product)
        return entry if entry is not None and now < entry.fresh_until + self.keep_old else None

    def fill(self, product: str, row: Row | None, now: float) -> bool:
        """Keep a row. False if the product has been written since the row was read."""
        if row is not None and row.version < self._floor.get(product, 0):
            return False
        # Up to a tenth shorter for some: entries that came together must not leave together.
        ttl = self.ttl * (1 - 0.1 * self._random.random())
        self._entries.pop(product, None)  # so that the order of the entries is the order of their age
        self._entries[product] = Entry(row, now + ttl)
        if len(self._entries) > self.most:
            del self._entries[next(iter(self._entries))]
        if row is not None and product not in self.asked:
            self.asked[product] = 1
        return True

    def forget(self, product: str, version: int) -> None:
        """The product was written. Rows older than ``version`` are not taken any more, however late they come."""
        self._entries.pop(product, None)
        self._floor[product] = version

    def flush(self, share: float = 1.0) -> int:
        """Lose this share of the entries, picked at random; returns how many. Popularity and floors stay."""
        names = sorted(self._entries)
        lost = self._random.sample(names, round(len(names) * share))
        for name in lost:
            del self._entries[name]
        return len(lost)

    def most_asked(self, count: int) -> list[str]:
        """The most popular products, for warming."""
        return [name for name, _ in self.asked.most_common(count)]

    def warm_share(self, now: float) -> float:
        """The share of all questions so far that the cache could answer now. This is what recovery watches."""
        total = sum(self.asked.values())
        return sum(n for name, n in self.asked.items() if self.has(name, now)) / total if total else 0.0
