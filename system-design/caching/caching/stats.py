"""Hit/miss/eviction counters shared by every cache in this tutorial.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import asdict, dataclass


@dataclass
class CacheStats:
    """Counters every cache keeps so that examples can compare policies.

    The hit ratio is the single most important number for a cache: a cache
    with a 50% hit ratio halves database load, one with 99% cuts it 100x.
    """

    hits: int = 0
    misses: int = 0
    evictions: int = 0
    expirations: int = 0

    @property
    def lookups(self) -> int:
        """Total number of ``get`` calls."""
        return self.hits + self.misses

    @property
    def hit_ratio(self) -> float:
        """Fraction of lookups that were hits (0.0 when nothing was looked up)."""
        return self.hits / self.lookups if self.lookups else 0.0

    def as_dict(self) -> dict[str, int]:
        """Plain dict for JSON output (golden files, the HTTP /stats endpoint)."""
        return asdict(self)
