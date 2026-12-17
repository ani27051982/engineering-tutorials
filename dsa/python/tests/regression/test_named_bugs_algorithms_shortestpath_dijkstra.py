"""Named regressions: Dijkstra with big distances and with negative weights.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.dijkstra import dijkstra
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_dijkstra_distance_overflow_32_bit() -> None:
    """Distances above 2^31 must come out exact (64-bit in fixed-width languages)."""
    case = core_named_case("shortestpath", "dijkstra", "distances above 32 bits")
    assert dijkstra(case["n"], case["edges"], case["directed"], case["source"]) == case["distances"]
    assert max(case["distances"]) > 2**31


def test_dijkstra_accepts_negative_weights() -> None:
    """Dijkstra's greedy choice is wrong with negative weights, so they must be rejected."""
    case = core_named_case("shortestpath", "dijkstra", "negative weight is an error")
    with pytest.raises(ValueError):
        dijkstra(case["n"], case["edges"], case["directed"], case["source"])
