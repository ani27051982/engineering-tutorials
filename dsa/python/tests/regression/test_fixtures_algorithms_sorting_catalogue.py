"""Regression: the algorithm lists in algorithms/sorting.json match the Python sorting lessons.

Guards against a new name in the fixture that no Python test replays.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from pathlib import Path

import pytest

from tests.support import LANG_DIR, load_fixture

pytestmark = pytest.mark.regression

SORTING = load_fixture("algorithms/sorting.json")
TESTS = Path(__file__).resolve().parent


def _folder(function_name: str) -> str:
    """``tim_sort`` -> ``timsort`` (the catalogue's folder name)."""
    return function_name.replace("_", "")


@pytest.mark.parametrize("name", SORTING["algorithms"])
def test_every_fixture_sort_has_a_lesson_and_a_fixture_test(name: str) -> None:
    assert (LANG_DIR / "algorithms" / "sorting" / _folder(name) / f"{name}.py").is_file()
    assert (TESTS / f"test_fixtures_algorithms_sorting_{_folder(name)}.py").is_file()


def test_stable_and_wide_range_lists_are_subsets_of_algorithms() -> None:
    assert set(SORTING["stable_algorithms"]) <= set(SORTING["algorithms"])
    assert set(SORTING["wide_range_algorithms"]) <= set(SORTING["algorithms"])
    assert "counting_sort" not in SORTING["wide_range_algorithms"]
