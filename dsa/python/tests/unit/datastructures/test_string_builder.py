"""Unit tests for :class:`datastructures.string.StringBuilder`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.string import StringBuilder

pytestmark = pytest.mark.unit


def test_new_builder() -> None:
    sb = StringBuilder()
    assert sb.length() == 0 and sb.capacity() == 16 and sb.to_string() == ""


def test_append_grows_by_doubling() -> None:
    sb = StringBuilder()
    sb.append("x" * 16)
    assert sb.capacity() == 16
    sb.append("y")
    assert sb.capacity() == 32
    sb.append("z" * 100)  # 117 needed: 32 -> 64 -> 128
    assert sb.capacity() == 128 and sb.length() == 117


def test_insert_delete_char_at() -> None:
    sb = StringBuilder()
    sb.append("helloworld")
    sb.insert(5, ", ")
    sb.insert(0, ">")
    sb.insert(sb.length(), "!")
    assert sb.to_string() == ">hello, world!"
    assert sb.char_at(1) == "h"
    sb.delete(0, 1)
    sb.delete(5, 7)
    assert sb.to_string() == "helloworld!"
    sb.delete(3, 3)  # empty range is fine
    assert str(sb) == "helloworld!"


@pytest.mark.parametrize("index", [-1, 4])
def test_bad_insert_index_raises(index: int) -> None:
    sb = StringBuilder()
    sb.append("abc")
    with pytest.raises(IndexError):
        sb.insert(index, "x")
    assert sb.to_string() == "abc"


@pytest.mark.parametrize(("start", "end"), [(-1, 1), (2, 1), (0, 4)])
def test_bad_delete_range_raises(start: int, end: int) -> None:
    sb = StringBuilder()
    sb.append("abc")
    with pytest.raises(IndexError):
        sb.delete(start, end)
    assert sb.to_string() == "abc"


@pytest.mark.parametrize("index", [-1, 3])
def test_bad_char_at_raises(index: int) -> None:
    sb = StringBuilder()
    sb.append("abc")
    with pytest.raises(IndexError):
        sb.char_at(index)


def test_reverse_and_clear_keeps_capacity() -> None:
    sb = StringBuilder()
    sb.append("abcdefghijklmnopqrstuvwxyz")
    sb.reverse()
    assert sb.to_string() == "zyxwvutsrqponmlkjihgfedcba"
    sb.clear()
    assert sb.length() == 0 and sb.capacity() == 32 and sb.to_string() == ""
    sb.append("ok")
    assert sb.to_string() == "ok"


def test_random_operations_match_str() -> None:
    rng = random.Random(10)
    sb = StringBuilder()
    model = ""
    for _ in range(500):
        op = rng.randrange(4)
        text = "".join(rng.choice("abc") for _ in range(rng.randint(0, 5)))
        if op == 0:
            sb.append(text)
            model += text
        elif op == 1:
            i = rng.randint(0, len(model))
            sb.insert(i, text)
            model = model[:i] + text + model[i:]
        elif op == 2:
            start = rng.randint(0, len(model))
            end = rng.randint(start, len(model))
            sb.delete(start, end)
            model = model[:start] + model[end:]
        else:
            sb.reverse()
            model = model[::-1]
        assert sb.to_string() == model and sb.capacity() >= sb.length()
