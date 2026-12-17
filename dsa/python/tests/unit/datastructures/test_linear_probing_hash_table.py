"""Unit tests for :class:`datastructures.hashtable.LinearProbingHashTable`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.hashtable import LinearProbingHashTable

pytestmark = pytest.mark.unit


def test_new_table() -> None:
    table: LinearProbingHashTable[int] = LinearProbingHashTable()
    assert table.size() == 0 and table.is_empty() and table.capacity() == 8 and table.tombstones() == 0


def test_get_missing_key_raises_key_error() -> None:
    table: LinearProbingHashTable[int] = LinearProbingHashTable()
    with pytest.raises(KeyError):
        table.get(0)


def test_collisions_probe_to_the_next_slots() -> None:
    table: LinearProbingHashTable[str] = LinearProbingHashTable()
    for key in (1, 9, 17):
        table.put(key, str(key))
    assert [slot[0] if isinstance(slot, tuple) else slot for slot in table._slots[1:4]] == [1, 9, 17]


def test_tombstone_is_reused_by_put() -> None:
    table: LinearProbingHashTable[str] = LinearProbingHashTable()
    for key in (1, 9, 17):
        table.put(key, "v")
    table.remove(9)
    assert table.tombstones() == 1
    table.put(25, "new")  # bucket 1: probes past 1, reuses 9's tombstone
    assert table.tombstones() == 0
    assert table._slots[2] == (25, "new")
    assert table.get(17) == "v" and table.get(25) == "new"


def test_update_after_tombstone_does_not_duplicate() -> None:
    table: LinearProbingHashTable[str] = LinearProbingHashTable()
    for key in (1, 9, 17):
        table.put(key, "old")
    table.remove(1)
    assert table.put(17, "new") is False  # 17 lies beyond the tombstone: update in place
    assert table.size() == 2 and table.keys() == [9, 17] and table.get(17) == "new"


def test_rebuild_at_same_capacity_clears_tombstones() -> None:
    table: LinearProbingHashTable[int] = LinearProbingHashTable()
    for key in range(6):
        table.put(key, key)
    for key in range(3):
        table.remove(key)
    assert table.tombstones() == 3
    table.put(100, 100)  # 4 * (3 + 3 + 1) > 24: rebuild; 4 * 4 <= 24: same capacity
    assert table.capacity() == 8 and table.tombstones() == 0
    assert table.keys() == [3, 4, 5, 100]


def test_random_operations_match_dict() -> None:
    rng = random.Random(3)
    table: LinearProbingHashTable[int] = LinearProbingHashTable()
    model: dict[int, int] = {}
    for step in range(3000):
        key = rng.randint(-40, 40)
        if rng.random() < 0.6:
            assert table.put(key, step) is (key not in model)
            model[key] = step
        else:
            assert table.remove(key) is (model.pop(key, None) is not None)
        assert 4 * (table.size() + table.tombstones()) <= 3 * table.capacity()
    assert table.items() == [[k, model[k]] for k in sorted(model)]
