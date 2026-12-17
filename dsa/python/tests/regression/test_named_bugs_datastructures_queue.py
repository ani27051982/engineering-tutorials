"""Named regressions for the deque (circular buffer, both ends).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.queue.deque import Deque

pytestmark = pytest.mark.regression


def test_deque_push_front_wraps_below_zero() -> None:
    """``head - 1`` must use a floored modulo: with a truncating ``%`` head becomes -1."""
    d: Deque[int] = Deque()
    d.push_front(1)  # head 0 -> 3
    d.push_front(2)  # head 3 -> 2
    assert d.to_list() == [2, 1]
    assert d.capacity() == 4
    assert (d.peek_front(), d.peek_back()) == (2, 1)
    assert d.get(0) == 2 and d.get(1) == 1


def test_deque_grow_while_wrapped_keeps_order() -> None:
    """Growing must unroll the ring in logical order, not copy the raw array."""
    d: Deque[int] = Deque()
    d.push_back(3)
    d.push_back(4)
    d.push_front(2)
    d.push_front(1)  # full and wrapped: buffer [3, 4, 1, 2], head = 2
    d.push_back(5)  # grows
    assert d.capacity() == 8
    assert d.to_list() == [1, 2, 3, 4, 5]
    assert [d.pop_front() for _ in range(5)] == [1, 2, 3, 4, 5]


def test_deque_pop_back_index_uses_head_plus_size_minus_one() -> None:
    """The back element lives at ``(head + size - 1) % capacity``, not ``head + size``."""
    d: Deque[int] = Deque()
    d.push_front(10)  # head wraps to 3
    d.push_back(20)  # lands in slot 0
    d.push_back(30)
    assert d.pop_back() == 30
    assert d.pop_back() == 20
    assert d.pop_back() == 10
    with pytest.raises(IndexError):
        d.pop_back()
