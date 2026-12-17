"""Shared plumbing for the searching fixture tests (CORE part). Not a test module.

``algorithms/searching.json`` holds two kinds of sorted-search cases:

* ``cases`` (pre-expansion): ``{name, array, target, binary_search, lower_bound}``;
  the new sorted searches are checked against the ``binary_search`` field;
* ``sorted_search``: ``{name, array, target, expected, lower_bound}``.

:func:`core_sorted_search_params` merges both into ``(name, array, target, expected)``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from tests.support import load_fixture

SEARCHING = load_fixture("algorithms/searching.json")


def core_sorted_search_params(name: str) -> list[Any]:
    """Return ``pytest.param(case)`` for every sorted-search case that applies to search ``name``.

    Each case is a dict ``{name, array, target, expected}``.

    Raises:
        AssertionError: if ``name`` is not listed in ``sorted_search_algorithms``.
    """
    assert name in SEARCHING["sorted_search_algorithms"], f"{name} not in sorted_search_algorithms"
    params: list[Any] = []
    for case in SEARCHING["cases"]:
        merged = {"name": case["name"], "array": case["array"], "target": case["target"], "expected": case["binary_search"]}
        params.append(pytest.param(merged, id=f"cases:{case['name']}"))
    for case in SEARCHING["sorted_search"]:
        params.append(pytest.param(case, id=f"sorted_search:{case['name']}"))
    return params


def core_cases(key: str) -> list[Any]:
    """Return ``pytest.param(case, id=name)`` for every case under ``key`` (non-empty)."""
    cases = SEARCHING[key]
    assert cases, f"searching.json has no {key}"
    return [pytest.param(c, id=str(c.get("name", c.get("n")))) for c in cases]
