"""Named regressions for the hash tables (separate chaining and linear probing).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.hashtable import ChainingHashTable, LinearProbingHashTable, bucket_index

pytestmark = pytest.mark.regression

TABLES = [ChainingHashTable, LinearProbingHashTable]


def test_probing_remove_leaves_tombstone_not_empty() -> None:
    """In the cluster 1, 9, 17 (all bucket 1), emptying 9's slot would hide 17 from ``get``."""
    table: LinearProbingHashTable[str] = LinearProbingHashTable()
    for key in (1, 9, 17):
        table.put(key, f"v{key}")
    assert table.remove(9)
    assert table.get(17) == "v17"
    assert table.contains(17) and not table.contains(9)
    assert table.tombstones() == 1


def test_probing_tombstones_count_toward_load_factor() -> None:
    """Put/remove churn of fresh keys must never fill every slot (a miss would probe forever)."""
    table: LinearProbingHashTable[int] = LinearProbingHashTable()
    for key in range(1000):
        table.put(key, key)
        table.remove(key)
        # At least a quarter of the slots stay EMPTY, so lookups terminate.
        assert 4 * (table.size() + table.tombstones()) <= 3 * table.capacity()
        assert not table.contains(key + 10_000)
    assert table.capacity() == 8  # only live keys decide the capacity


@pytest.mark.parametrize("table_type", TABLES, ids=["chaining", "probing"])
def test_hash_negative_keys_use_floored_modulo(table_type: type) -> None:
    """``-1 % 8`` must be bucket 7, not -1; -7 collides with 1, 9, 17."""
    assert bucket_index(-1, 8) == 7 and bucket_index(-7, 8) == 1
    table = table_type()
    for key in (-1, -7, 1, 9, -9):
        assert table.put(key, key * 10) is True
    assert [table.get(k) for k in (-1, -7, 1, 9, -9)] == [-10, -70, 10, 90, -90]
    assert table.keys() == [-9, -7, -1, 1, 9]


@pytest.mark.parametrize("table_type", TABLES, ids=["chaining", "probing"])
def test_hash_update_does_not_grow_or_double_count(table_type: type) -> None:
    """Re-putting an existing key replaces the value: size and capacity stay put."""
    table = table_type()
    for key in range(6):  # 6 keys: exactly the 3/4 limit of 8 slots
        table.put(key, key)
    for _ in range(3):
        for key in range(6):
            assert table.put(key, -key) is False
    assert table.size() == 6 and table.capacity() == 8
    assert table.items() == [[k, -k] for k in range(6)]
    assert table.put(6, 6) is True and table.capacity() == 16  # the 7th key grows
