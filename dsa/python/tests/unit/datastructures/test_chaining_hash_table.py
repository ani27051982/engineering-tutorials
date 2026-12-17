"""Unit tests for :class:`datastructures.hashtable.ChainingHashTable`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.hashtable import ChainingHashTable, bucket_index

pytestmark = pytest.mark.unit


def test_new_table() -> None:
    table: ChainingHashTable[str] = ChainingHashTable()
    assert table.size() == 0 and table.is_empty() and table.capacity() == 8
    assert table.keys() == [] and table.items() == []


def test_get_missing_key_raises_key_error() -> None:
    table: ChainingHashTable[str] = ChainingHashTable()
    with pytest.raises(KeyError):
        table.get(1)
    table.put(1, "a")
    with pytest.raises(KeyError):
        table.get(9)  # same bucket, different key


def test_put_get_update_remove() -> None:
    table: ChainingHashTable[str] = ChainingHashTable()
    assert table.put(3, "x") is True
    assert table.put(3, "y") is False
    assert table.get(3) == "y" and table.size() == 1
    assert table.remove(3) is True and table.remove(3) is False
    assert not table.contains(3) and table.is_empty()


def test_colliding_keys_share_a_chain() -> None:
    table: ChainingHashTable[int] = ChainingHashTable()
    for key in (1, 9, 17, -7):
        assert bucket_index(key, 8) == 1
        table.put(key, key)
    assert table.size() == 4 and table.capacity() == 8
    assert len(table._buckets[1]) == 4
    assert table.remove(9)
    assert [table.get(k) for k in (1, 17, -7)] == [1, 17, -7]


def test_resize_at_load_factor_three_quarters() -> None:
    table: ChainingHashTable[int] = ChainingHashTable()
    for key in range(6):
        table.put(key, key)
    assert table.capacity() == 8  # 6 / 8 == 3/4 is allowed
    table.put(6, 6)
    assert table.capacity() == 16
    for key in range(7, 13):
        table.put(key, key)
    assert table.capacity() == 32  # 13 keys > 12 = 3/4 of 16
    assert table.items() == [[k, k] for k in range(13)]


def test_remove_never_shrinks() -> None:
    table: ChainingHashTable[int] = ChainingHashTable()
    for key in range(20):
        table.put(key, key)
    capacity = table.capacity()
    for key in range(20):
        table.remove(key)
    assert table.capacity() == capacity and table.is_empty()


def test_keys_and_items_are_sorted() -> None:
    table: ChainingHashTable[str] = ChainingHashTable()
    for key in (5, -3, 12, 0):
        table.put(key, str(key))
    assert table.keys() == [-3, 0, 5, 12]
    assert table.items() == [[-3, "-3"], [0, "0"], [5, "5"], [12, "12"]]
