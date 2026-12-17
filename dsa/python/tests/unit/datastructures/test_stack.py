"""Unit tests for :class:`datastructures.stack.Stack`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.stack import Stack

pytestmark = pytest.mark.unit


def test_new_stack_is_empty() -> None:
    stack: Stack[int] = Stack()
    assert stack.is_empty() is True
    assert stack.size() == 0


def test_lifo_order() -> None:
    stack: Stack[str] = Stack()
    for ch in "abc":
        stack.push(ch)
    assert stack.peek() == "c"
    assert [stack.pop(), stack.pop(), stack.pop()] == ["c", "b", "a"]
    assert stack.is_empty()


def test_peek_does_not_remove() -> None:
    stack: Stack[int] = Stack()
    stack.push(1)
    assert stack.peek() == 1
    assert stack.size() == 1


def test_pop_and_peek_on_empty_raise() -> None:
    stack: Stack[int] = Stack()
    with pytest.raises(IndexError):
        stack.pop()
    with pytest.raises(IndexError):
        stack.peek()


def test_stack_usable_after_draining() -> None:
    stack: Stack[int] = Stack()
    stack.push(1)
    stack.pop()
    stack.push(2)
    assert stack.peek() == 2
    assert len(stack) == 1
