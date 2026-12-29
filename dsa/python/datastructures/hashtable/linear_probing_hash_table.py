"""Hash table with open addressing and linear probing.

All entries live directly in one array of slots. A key goes to its home slot
``bucket(key) = key % capacity`` (floored modulo); if that slot is taken, it
tries ``+1``, ``+2``, ... (wrapping around) until it finds room. Lookups follow
the same *probe sequence* and stop at the first EMPTY slot, because an insert
would have used that slot.

That stopping rule is why deletion is subtle: emptying a slot in the middle of
a cluster would cut the probe sequence of every key stored after it. So
``remove`` leaves a **TOMBSTONE**: lookups walk past it, inserts may reuse it.
Tombstones occupy slots, so they count toward the load factor; otherwise a
put/remove churn could fill every slot with tombstones and a miss would probe
forever. A rebuild (re-inserting the live entries into a fresh array) clears
them.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Generic, TypeVar, cast

from datastructures.hashtable.chaining_hash_table import (
    INITIAL_CAPACITY,
    LOAD_DENOMINATOR,
    LOAD_NUMERATOR,
    bucket_index,
)

V = TypeVar("V")


class _Tombstone:
    """Marker left in a slot whose entry was removed ("deleted, keep probing")."""

    def __repr__(self) -> str:
        """Show as ``TOMBSTONE`` in debug output."""
        return "TOMBSTONE"


#: The single tombstone marker. ``None`` in a slot means EMPTY.
TOMBSTONE = _Tombstone()


class LinearProbingHashTable(Generic[V]):
    """Map from ``int`` keys to values, using open addressing with linear probing.

    Each slot is EMPTY (``None``), ``TOMBSTONE``, or a ``(key, value)`` pair.

    Invariants:

    * a stored key sits on its probe sequence ``bucket(k), bucket(k)+1, ...``
      with no EMPTY slot between its home slot and itself;
    * ``4 * (size + tombstones) <= 3 * capacity``, so at least a quarter of the
      slots are EMPTY and every probe terminates;
    * the capacity depends only on the largest number of live keys so far (same as
      chaining; it never shrinks).

    Complexity: ``put``, ``get``, ``contains``, ``remove`` O(1) expected, O(n)
    worst case; a rebuild is O(n), amortised O(1) per put; ``keys``/``items``
    O(n log n) because they sort.
    """

    def __init__(self) -> None:
        """Create an empty table with 8 slots."""
        self._slots: list[tuple[int, V] | _Tombstone | None] = [None] * INITIAL_CAPACITY
        self._size = 0
        self._tombstones = 0

    def put(self, key: int, value: V) -> bool:
        """Insert or update ``key``. Amortised O(1) expected.

        1. Probe until EMPTY or ``key``, remembering the first tombstone seen.
           Found ``key``: replace the value, return ``False``.
        2. New key and ``4 * (size + tombstones + 1) > 3 * capacity``: rebuild,
           doubling only if the LIVE keys need it (otherwise the rebuild just
           clears tombstones), then store the key in its first EMPTY slot.
        3. Otherwise reuse the first tombstone seen, or else the EMPTY slot.

        Returns:
            ``True`` if ``key`` was new, ``False`` if its value was replaced.
        """
        capacity = len(self._slots)
        first_tombstone: int | None = None
        index = bucket_index(key, capacity)
        while True:
            slot = self._slots[index]
            if slot is None:
                break
            if slot is TOMBSTONE:
                if first_tombstone is None:
                    first_tombstone = index
            elif cast("tuple[int, V]", slot)[0] == key:
                self._slots[index] = (key, value)
                return False
            index = (index + 1) % capacity

        if LOAD_DENOMINATOR * (self._size + self._tombstones + 1) > LOAD_NUMERATOR * capacity:
            grow = LOAD_DENOMINATOR * (self._size + 1) > LOAD_NUMERATOR * capacity
            self._rebuild(2 * capacity if grow else capacity)
            self._place(key, value)
        elif first_tombstone is not None:
            self._slots[first_tombstone] = (key, value)
            self._tombstones -= 1
        else:
            self._slots[index] = (key, value)
        self._size += 1
        return True

    def get(self, key: int) -> V:
        """Return the value stored for ``key``. O(1) expected.

        Raises:
            KeyError: if ``key`` is absent.
        """
        index = self._find_slot(key)
        if index is None:
            raise KeyError(key)
        return cast("tuple[int, V]", self._slots[index])[1]

    def contains(self, key: int) -> bool:
        """Return ``True`` if ``key`` is stored. O(1) expected."""
        return self._find_slot(key) is not None

    def remove(self, key: int) -> bool:
        """Delete ``key`` by turning its slot into a TOMBSTONE (never EMPTY). O(1) expected.

        Returns:
            ``True`` if the key was removed, ``False`` if it was absent.
        """
        index = self._find_slot(key)
        if index is None:
            return False
        self._slots[index] = TOMBSTONE
        self._size -= 1
        self._tombstones += 1
        return True

    def size(self) -> int:
        """Return the number of live keys. O(1)."""
        return self._size

    def is_empty(self) -> bool:
        """Return ``True`` when no key is stored. O(1)."""
        return self._size == 0

    def capacity(self) -> int:
        """Return the number of slots. O(1)."""
        return len(self._slots)

    def tombstones(self) -> int:
        """Return how many slots currently hold a tombstone (teaching helper). O(1)."""
        return self._tombstones

    def keys(self) -> list[int]:
        """Return every key, sorted ascending. O(n log n)."""
        return sorted(key for key, _ in self._live())

    def items(self) -> list[list[int | V]]:
        """Return ``[[key, value], ...]`` sorted by key. O(n log n)."""
        return [[key, value] for key, value in sorted(self._live(), key=lambda kv: kv[0])]

    def __len__(self) -> int:
        """Support ``len(table)``."""
        return self._size

    def __repr__(self) -> str:
        """Debug view: the items in key order and the capacity."""
        return f"LinearProbingHashTable({self.items()!r}, capacity={self.capacity()})"

    def _find_slot(self, key: int) -> int | None:
        """Return the slot holding ``key``, or ``None``. Walks past tombstones, stops at EMPTY."""
        capacity = len(self._slots)
        index = bucket_index(key, capacity)
        for _ in range(capacity):  # bounded anyway; the EMPTY-slot invariant ends it sooner
            slot = self._slots[index]
            if slot is None:
                return None
            if slot is not TOMBSTONE and cast("tuple[int, V]", slot)[0] == key:
                return index
            index = (index + 1) % capacity
        return None

    def _live(self) -> list[tuple[int, V]]:
        """Return the live entries in slot order."""
        return [cast("tuple[int, V]", s) for s in self._slots if s is not None and s is not TOMBSTONE]

    def _place(self, key: int, value: V) -> None:
        """Store a key known to be absent in the first EMPTY slot of its probe sequence."""
        capacity = len(self._slots)
        index = bucket_index(key, capacity)
        while self._slots[index] is not None:
            index = (index + 1) % capacity
        self._slots[index] = (key, value)

    def _rebuild(self, new_capacity: int) -> None:
        """Re-insert the live entries (old slots 0..cap-1) into an all-EMPTY array. O(n)."""
        live = self._live()
        self._slots = [None] * new_capacity
        self._tombstones = 0
        for key, value in live:
            self._place(key, value)
