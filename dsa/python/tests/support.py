"""Helpers shared by the test suites: fixture loading and operation-script replay."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

#: The language folder (``dsa/python``).
LANG_DIR = Path(__file__).resolve().parent.parent
#: Shared golden files, read by all six languages: ``../fixtures/regression``.
FIXTURE_DIR = LANG_DIR / ".." / "fixtures" / "regression"

#: Fixture marker for "this operation must fail".
ERROR = "error"


def load_fixture(name: str) -> Any:
    """Load ``../fixtures/regression/<name>.json`` relative to the language folder."""
    with (FIXTURE_DIR / f"{name}.json").open(encoding="utf-8") as handle:
        return json.load(handle)


def assert_same(actual: object, expected: object, context: str = "") -> None:
    """Assert equality, but treat ``True``/``1`` and ``False``/``0`` as different.

    In Python ``True == 1``, so a plain ``==`` would let ``size()`` returning a
    bool slip through. JSON keeps the two apart, and so do we.
    """
    assert actual == expected, f"{context}: got {actual!r}, expected {expected!r}"
    assert _shape(actual) == _shape(expected), f"{context}: type mismatch {actual!r} vs {expected!r}"


def _shape(value: object) -> object:
    """Map a value to a comparable description of its JSON types."""
    if isinstance(value, bool):
        return "bool"
    if isinstance(value, int):
        return "int"
    if isinstance(value, (list, tuple)):
        return [_shape(v) for v in value]
    if value is None:
        return "null"
    return type(value).__name__


def run_op_script(subject: object, ops: list[list[Any]], expected: list[Any], name: str) -> None:
    """Replay a fixture operation script on ``subject`` and check every result.

    ``ops[i]`` is ``[method_name, *args]``. JSON names are already snake_case,
    which is Python's own convention, so they map 1:1 to method names.
    ``expected[i]`` is the return value, ``None`` for mutators, or ``"error"``.
    """
    assert len(ops) == len(expected), f"{name}: malformed fixture"
    for step, (op, want) in enumerate(zip(ops, expected)):
        method, *args = op
        context = f"{name} step {step} {op}"
        bound = getattr(subject, method)
        if want == ERROR:
            # The reference raises IndexError (bad index / empty container) or
            # ValueError (min/max of an empty tree), and so do we.
            with pytest.raises((IndexError, ValueError)):
                bound(*args)
        else:
            assert_same(bound(*args), want, context)
