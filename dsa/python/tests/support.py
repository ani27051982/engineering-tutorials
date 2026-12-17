"""Helpers shared by the test suites. Later lessons READ this file; they should not need to edit it.

* :func:`load_fixture` - read a shared golden file by its path relative to
  ``dsa/fixtures/regression``, e.g. ``load_fixture("algorithms/sorting.json")``.
* :func:`op_script_cases` + :func:`run_op_script` - replay data-structure
  operation scripts (``{"name", "ops", "expected"}``) on a fresh object.
* :func:`assert_same` - JSON-strict equality (``True`` is not ``1``).
* :data:`SORT_EDGE_CASES` + :func:`random_int_lists` - inputs every sorting
  lesson's unit test runs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import random
from pathlib import Path
from typing import Any

import pytest

#: The language folder (``dsa/python``).
LANG_DIR = Path(__file__).resolve().parent.parent
#: Shared golden files, read by all six languages: ``dsa/fixtures/regression``.
FIXTURE_DIR = (LANG_DIR / ".." / "fixtures" / "regression").resolve()

#: Fixture marker for "this operation must fail".
ERROR = "error"


def load_fixture(relative_path: str) -> Any:
    """Load a shared fixture by its path relative to ``dsa/fixtures/regression``.

    Example: ``load_fixture("algorithms/sorting.json")`` or
    ``load_fixture("datastructures/stack.json")``. The ``.json`` suffix is required,
    so the call reads exactly like the file name on disk.

    Raises:
        ValueError: if the path is absolute or escapes the fixture folder.
        FileNotFoundError: if the file does not exist.
    """
    path = (FIXTURE_DIR / relative_path).resolve()
    if Path(relative_path).is_absolute() or not path.is_relative_to(FIXTURE_DIR):
        raise ValueError(f"fixture path must be relative to {FIXTURE_DIR}: {relative_path!r}")
    with path.open(encoding="utf-8") as handle:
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


def op_script_cases(relative_path: str, key: str = "cases") -> list[Any]:
    """Return one ``pytest.param(case, id=<case name>)`` per operation script in a fixture file.

    Use with ``@pytest.mark.parametrize("case", op_script_cases("datastructures/stack.json"))``
    and call :func:`run_op_script` in the test body. ``key`` selects the list of
    cases when a file holds several (e.g. one list per variant of a topic).

    Raises:
        AssertionError: if the file has no cases under ``key`` (an empty
            parametrize would silently run nothing).
    """
    cases = load_fixture(relative_path)[key]
    assert cases, f"{relative_path} has no cases under {key!r}"
    return [pytest.param(case, id=case["name"]) for case in cases]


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


#: Small inputs every sorting algorithm must handle: empty, single, reversed,
#: duplicates, negatives, all equal.
SORT_EDGE_CASES: list[list[int]] = [
    [],
    [1],
    [2, 1],
    [1, 2, 3, 4, 5],
    [5, 4, 3, 2, 1],
    [3, 1, 3, 2, 1, 3],
    [0, -5, 12, -1, 7, -5],
    [4, 4, 4, 4],
]


def random_int_lists(seed: int, count: int = 50, low: int = -50, high: int = 50, max_len: int = 60) -> list[list[int]]:
    """Return ``count`` seeded random integer lists (lengths ``0..max_len``, values ``low..high``).

    Seeded, so a failure is reproducible: rerun with the same seed.
    """
    rng = random.Random(seed)
    return [[rng.randint(low, high) for _ in range(rng.randint(0, max_len))] for _ in range(count)]
