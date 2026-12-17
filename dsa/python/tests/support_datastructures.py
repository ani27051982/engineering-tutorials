"""Test helpers owned by the data-structure lessons (the DS part); read-only for everyone else.

:func:`tests.support.run_op_script` treats ``"error"`` as ``IndexError`` or
``ValueError``. Two of the newer data structures fail the way Python's own
mappings do, with ``KeyError`` (``ChainingHashTable.get`` of a missing key,
like ``dict[key]``; ``BinaryTree.lca`` of a value that is not in the tree), so
this module provides :func:`replay_ds_script`, which accepts those three error
types. It also offers :func:`function_cases` for the function-style fixtures
(``string.json``, ``matrix.json`` and ``binarytree.json`` key
``from_level_order``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from tests.support import ERROR, assert_same, load_fixture

#: Exceptions that mean "this operation failed as the contract says it should".
DS_EXPECTED_FAILURES: tuple[type[Exception], ...] = (IndexError, KeyError, ValueError)


def replay_ds_script(subject: object, ops: list[list[Any]], expected: list[Any], name: str) -> None:
    """Replay a fixture operation script on ``subject``, checking every result JSON-strictly.

    ``"error"`` must raise ``IndexError``, ``KeyError`` or ``ValueError``; a
    failed operation must leave the object usable, which the following steps
    of the script then prove.
    """
    assert len(ops) == len(expected), f"{name}: malformed fixture"
    for step, (op, want) in enumerate(zip(ops, expected)):
        method, *args = op
        context = f"{name} step {step} {op}"
        bound = getattr(subject, method)
        if want == ERROR:
            with pytest.raises(DS_EXPECTED_FAILURES):
                bound(*args)
        else:
            assert_same(bound(*args), want, context)


def function_cases(relative_path: str, key: str) -> list[Any]:
    """Return one ``pytest.param(case, id=<name>)`` per function case under ``key``.

    Raises:
        AssertionError: if the key holds no cases (an empty parametrize runs nothing).
    """
    cases = load_fixture(relative_path)[key]
    assert cases, f"{relative_path} has no cases under {key!r}"
    return [pytest.param(case, id=case.get("name", f"{key}-{i}")) for i, case in enumerate(cases)]


def check_function_case(call: Callable[[], Any], expected: Any, context: str) -> None:
    """Run ``call()`` and compare with ``expected`` (or expect a failure for ``"error"``)."""
    if expected == ERROR:
        with pytest.raises(DS_EXPECTED_FAILURES):
            call()
    else:
        assert_same(call(), expected, context)
