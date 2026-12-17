"""Shared plumbing for the per-sort fixture tests of ``algorithms/sorting.json`` (CORE part).

Not a test module (no ``test_`` prefix). Each ``test_fixtures_algorithms_sorting_<algorithm>.py``
file uses :func:`core_sorting_params` to get the cases that apply to its sort,
then :func:`core_check_sort_case` / :func:`core_check_stability_case` to run them.

Which keys apply to which sort is read from the fixture itself:
``cases`` and ``extra_cases`` apply to every name in ``algorithms``;
``wide_range_cases`` to every name in ``wide_range_algorithms``;
``stability_cases`` to every name in ``stable_algorithms``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from tests.support import assert_same, load_fixture

SORTING = load_fixture("algorithms/sorting.json")


def core_sorting_params(name: str, keys: tuple[str, ...]) -> list[Any]:
    """Return ``pytest.param((key, case))`` for every case under ``keys`` that applies to sort ``name``.

    Raises:
        AssertionError: if the fixture does not list ``name`` for a requested
            key (the test would otherwise silently run nothing).
    """
    applies_to = {
        "cases": SORTING["algorithms"],
        "extra_cases": SORTING["algorithms"],
        "wide_range_cases": SORTING["wide_range_algorithms"],
        "stability_cases": SORTING["stable_algorithms"],
    }
    params: list[Any] = []
    for key in keys:
        assert name in applies_to[key], f"{name} is not listed for {key} in sorting.json"
        assert SORTING[key], f"sorting.json has no {key}"
        params.extend(pytest.param((key, case), id=f"{key}:{case['name']}") for case in SORTING[key])
    return params


def core_check_sort_case(sort: Callable[[list[int]], list[int]], case: dict[str, Any]) -> None:
    """Run one ``{name, input, expected}`` case: exact result, input not mutated."""
    original = list(case["input"])
    assert_same(sort(case["input"]), case["expected"], case["name"])
    assert case["input"] == original, "sort must not mutate its input"


def core_check_stability_case(sort_by_first: Callable[[list[Any]], list[Any]], case: dict[str, Any]) -> None:
    """Run one ``{name, records, expected}`` case on a sort that orders ``[key, tag]`` by ``key`` only."""
    original = [list(r) for r in case["records"]]
    assert_same(sort_by_first(case["records"]), case["expected"], case["name"])
    assert case["records"] == original, "sort must not mutate its input"


def core_first(record: list[Any]) -> int:
    """Key function for stability records ``[key, tag]``: the integer key only."""
    key = record[0]
    assert isinstance(key, int)
    return key
