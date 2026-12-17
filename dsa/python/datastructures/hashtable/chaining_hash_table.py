"""Hash table with separate chaining: every bucket holds a small list of entries.

A hash table turns a key into an array index (its *bucket*) so that ``get`` and
``put`` touch only one bucket instead of searching everything. Different keys
can land in the same bucket (a *collision*); with separate chaining the bucket
simply keeps a list ("chain") of all its entries and scans it.

Bucket function: ``bucket(key, capacity) = key % capacity`` with Python's
**floored** modulo, so ``bucket(-1, 8) == 7``. Using the identity as the hash
is deliberate: it makes collisions predictable (1, 9, 17 and -7 all collide at
capacity 8), so the lesson and its tests can create them on purpose.

Load factor: the table keeps ``size / capacity <= 3/4``. When adding a new key
would break that, the capacity doubles and every entry is re-bucketed, which
keeps chains short on average.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Generic, TypeVar

V = TypeVar("V")

#: Capacity of a new table.
INITIAL_CAPACITY = 8
#: Maximum load factor 3/4 as an integer fraction, so the check is exact.
LOAD_NUMERATOR, LOAD_DENOMINATOR = 3, 4


def bucket_index(key: int, capacity: int) -> int:
    """Return the bucket of ``key``: ``key`` floor-mod ``capacity`` (always in ``[0, capacity)``).

    Python's ``%`` is floored already. In Java, JavaScript or Go write
    ``((key % cap) + cap) % cap``, because their ``-1 % 8`` is ``-1``.
    """
    return key % capacity


@dataclass
class _Entry(Generic[V]):
    """One key/value pair in a chain. Mutable, so an update can change ``value`` in place."""

    key: int
    value: V


class ChainingHashTable(Generic[V]):
    """Map from ``int`` keys to values, using separate chaining.

    Invariants:

    * every entry ``(k, v)`` sits in chain ``bucket_index(k, capacity)``;
    * no key appears twice;
    * ``4 * size <= 3 * capacity`` (load factor at most 3/4).

    Complexity: ``put``, ``get``, ``contains``, ``remove`` O(1) expected
    (chains stay short), O(n) worst case (everything in one chain); a resize is
    O(n) but happens after Θ(n) inserts, so ``put`` is amortised O(1);
    ``keys``/``items`` O(n log n) because they sort.
    """

    def __init__(self) -> None:
        """Create an empty table with 8 buckets."""
        self._buckets: list[list[_Entry[V]]] = [[] for _ in range(INITIAL_CAPACITY)]
        self._size = 0

    def put(self, key: int, value: V) -> bool:
        """Insert or update ``key``. Amortised O(1) expected.

        An update changes the value in place and never resizes.

        Returns:
            ``True`` if ``key`` was new, ``False`` if an existing value was replaced.
        """
        chain = self._buckets[bucket_index(key, len(self._buckets))]
        for entry in chain:
            if entry.key == key:
                entry.value = value
                return False
        # A new key: grow first if one more entry would exceed the load factor,
        # then append to the (possibly new) chain.
        if LOAD_DENOMINATOR * (self._size + 1) > LOAD_NUMERATOR * len(self._buckets):
            self._resize(2 * len(self._buckets))
            chain = self._buckets[bucket_index(key, len(self._buckets))]
        chain.append(_Entry(key, value))
        self._size += 1
        return True

    def get(self, key: int) -> V:
        """Return the value stored for ``key``. O(1) expected.

        Raises:
            KeyError: if ``key`` is absent (like ``dict[key]``).
        """
        for entry in self._buckets[bucket_index(key, len(self._buckets))]:
            if entry.key == key:
                return entry.value
        raise KeyError(key)

    def contains(self, key: int) -> bool:
        """Return ``True`` if ``key`` is stored. O(1) expected."""
        return any(entry.key == key for entry in self._buckets[bucket_index(key, len(self._buckets))])

    def remove(self, key: int) -> bool:
        """Delete ``key`` from its chain. O(1) expected. The table never shrinks.

        Returns:
            ``True`` if the key was removed, ``False`` if it was absent.
        """
        chain = self._buckets[bucket_index(key, len(self._buckets))]
        for position, entry in enumerate(chain):
            if entry.key == key:
                del chain[position]
                self._size -= 1
                return True
        return False

    def size(self) -> int:
        """Return the number of stored keys. O(1)."""
        return self._size

    def is_empty(self) -> bool:
        """Return ``True`` when no key is stored. O(1)."""
        return self._size == 0

    def capacity(self) -> int:
        """Return the number of buckets. O(1)."""
        return len(self._buckets)

    def keys(self) -> list[int]:
        """Return every key, sorted ascending (bucket order is not meaningful). O(n log n)."""
        return sorted(key for key, _ in self._entries())

    def items(self) -> list[list[int | V]]:
        """Return ``[[key, value], ...]`` sorted by key. O(n log n)."""
        return [[key, value] for key, value in sorted(self._entries(), key=lambda kv: kv[0])]

    def __len__(self) -> int:
        """Support ``len(table)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view: the items in key order and the capacity."""
        return f"ChainingHashTable({self.items()!r}, capacity={self.capacity()})"

    def _entries(self) -> Iterator[tuple[int, V]]:
        """Yield every ``(key, value)`` in bucket order (an internal detail)."""
        for chain in self._buckets:
            for entry in chain:
                yield entry.key, entry.value

    def _resize(self, new_capacity: int) -> None:
        """Re-bucket every entry into ``new_capacity`` chains. O(n).

        Every key must be re-hashed: ``key % capacity`` changes with the capacity.
        Old buckets are visited 0..cap-1, each chain front to back.
        """
        old = self._buckets
        self._buckets = [[] for _ in range(new_capacity)]
        for chain in old:
            for entry in chain:
                self._buckets[bucket_index(entry.key, new_capacity)].append(entry)


def main() -> None:
    """Show collisions, updates, growth and removal, then the linear-probing table.

    Run from ``dsa/python``::

        python3 -m datastructures.hashtable.chaining_hash_table
    """
    # Imported here so that importing this module never pulls in the variant.
    from datastructures.hashtable.linear_probing_hash_table import (
        LinearProbingHashTable,
    )

    print("== Hash table with separate chaining ==")
    table: ChainingHashTable[str] = ChainingHashTable()
    # 1, 9 and 17 all land in bucket 1 at capacity 8: they share one chain.
    for key, value in ((1, "one"), (9, "nine"), (17, "seventeen")):
        table.put(key, value)
    print(
        f"put 1, 9, 17 -> buckets {[bucket_index(k, table.capacity()) for k in (1, 9, 17)]}, "
        f"size {table.size()}"
    )
    print(f"get(9) -> {table.get(9)!r}")
    print(f"put(9, 'NINE') -> {table.put(9, 'NINE')} (an existing key was updated, not added)")
    print(f"bucket_index(-1, 8) -> {bucket_index(-1, 8)} (floored modulo keeps negatives in range)")
    # The seventh key would push the load factor past 3/4, so the table doubles.
    for key in range(2, 6):
        table.put(key, f"v{key}")
    print(f"put 2..5 -> size {table.size()}, capacity {table.capacity()}")
    print(f"remove(1) -> {table.remove(1)}, contains(1) -> {table.contains(1)}, keys() {table.keys()}")
    try:
        table.get(42)
    except KeyError as error:
        print(f"get(42) -> error: KeyError {error}")

    print("== Hash table with linear probing ==")
    probing: LinearProbingHashTable[str] = LinearProbingHashTable()
    for key, value in ((1, "one"), (9, "nine"), (17, "seventeen")):
        probing.put(key, value)
    print(f"put 1, 9, 17 -> items {probing.items()} (collisions move to the next free slot)")
    # Removing leaves a tombstone so that 17 can still be found past the gap.
    print(
        f"remove(9) -> {probing.remove(9)}, tombstones() {probing.tombstones()}, "
        f"get(17) -> {probing.get(17)!r}"
    )
    try:
        probing.get(9)
    except KeyError as error:
        print(f"get(9) after remove -> error: KeyError {error}")


if __name__ == "__main__":
    main()
