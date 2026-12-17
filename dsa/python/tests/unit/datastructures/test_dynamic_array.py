"""Unit tests for :class:`datastructures.array.DynamicArray`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.array import DynamicArray

pytestmark = pytest.mark.unit


def make(*values: int) -> DynamicArray[int]:
    arr: DynamicArray[int] = DynamicArray()
    for v in values:
        arr.push(v)
    return arr


def test_new_array_is_empty_with_capacity_four() -> None:
    arr: DynamicArray[int] = DynamicArray()
    assert arr.size() == 0
    assert arr.capacity() == 4
    assert arr.to_list() == []


def test_push_and_get_preserve_order() -> None:
    arr = make(10, 20, 30)
    assert [arr.get(i) for i in range(3)] == [10, 20, 30]
    assert len(arr) == 3
    assert list(arr) == [10, 20, 30]


@pytest.mark.parametrize(("pushes", "capacity"), [(4, 4), (5, 8), (8, 8), (9, 16), (17, 32)])
def test_capacity_doubles_only_when_full(pushes: int, capacity: int) -> None:
    arr = make(*range(pushes))
    assert arr.capacity() == capacity
    assert arr.to_list() == list(range(pushes))


def test_capacity_never_shrinks() -> None:
    arr = make(*range(9))
    while arr.size():
        arr.remove(0)
    assert arr.capacity() == 16


def test_set_replaces_value() -> None:
    arr = make(1, 2, 3)
    arr.set(1, 99)
    assert arr.to_list() == [1, 99, 3]


@pytest.mark.parametrize(("index", "expected"), [(0, [7, 1, 2, 3]), (1, [1, 7, 2, 3]), (3, [1, 2, 3, 7])])
def test_insert_at_front_middle_and_end(index: int, expected: list[int]) -> None:
    arr = make(1, 2, 3)
    arr.insert(index, 7)
    assert arr.to_list() == expected


def test_insert_into_full_array_grows() -> None:
    arr = make(1, 2, 3, 4)
    arr.insert(2, 9)
    assert arr.capacity() == 8
    assert arr.to_list() == [1, 2, 9, 3, 4]


def test_remove_returns_value_and_shifts_left() -> None:
    arr = make(1, 2, 3, 4)
    assert arr.remove(1) == 2
    assert arr.to_list() == [1, 3, 4]
    assert arr.size() == 3


def test_index_of_returns_first_match_or_minus_one() -> None:
    arr = make(5, 6, 5)
    assert arr.index_of(5) == 0
    assert arr.index_of(6) == 1
    assert arr.index_of(42) == -1


@pytest.mark.parametrize("index", [-1, 3, 100])
def test_get_set_remove_out_of_range_raise(index: int) -> None:
    arr = make(1, 2, 3)
    with pytest.raises(IndexError):
        arr.get(index)
    with pytest.raises(IndexError):
        arr.set(index, 0)
    with pytest.raises(IndexError):
        arr.remove(index)


@pytest.mark.parametrize("index", [-1, 4])
def test_insert_out_of_range_raises(index: int) -> None:
    arr = make(1, 2, 3)
    with pytest.raises(IndexError):
        arr.insert(index, 0)
    assert arr.to_list() == [1, 2, 3]


def test_to_list_is_a_copy() -> None:
    arr = make(1, 2)
    snapshot = arr.to_list()
    snapshot.append(3)
    assert arr.to_list() == [1, 2]
