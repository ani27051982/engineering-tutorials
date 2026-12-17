"""Unit tests for :mod:`algorithms.searching.ternarysearch`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.searching.ternarysearch import ternary_search

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("items", "peak"),
    [
        ([5], 0),
        ([1, 2], 1),
        ([2, 1], 0),
        ([1, 3, 2], 1),
        ([1, 2, 3, 4, 5], 4),
        ([5, 4, 3, 2, 1], 0),
        ([1, 4, 9, 16, 12, 8, 3], 3),
        ([-10, -5, -1, -7], 2),
    ],
)
def test_finds_the_peak(items: list[int], peak: int) -> None:
    assert ternary_search(items) == peak


def test_empty_list_raises() -> None:
    with pytest.raises(ValueError):
        ternary_search([])


def test_random_unimodal_lists() -> None:
    rng = random.Random(77)  # seeded: failures are reproducible
    for _ in range(300):
        up = sorted(rng.sample(range(-1000, 1000), rng.randint(0, 30)))
        peak_value = (up[-1] if up else 0) + rng.randint(1, 50)
        down = sorted((v for v in rng.sample(range(-1000, peak_value), rng.randint(0, 30))), reverse=True)
        items = up + [peak_value] + down
        assert ternary_search(items) == len(up), items


def test_plateau_breaks_the_precondition_but_stays_deterministic() -> None:
    # Documented limitation: equal third-points discard the peak at index 7.
    assert ternary_search([0, 0, 0, 0, 0, 0, 0, 9, 0]) == 0
