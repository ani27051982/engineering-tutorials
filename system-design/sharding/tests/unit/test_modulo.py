"""Unit tests for example 2, hash mod N.

Author: Animesh Kumar Dubey
"""

from collections import Counter

import pytest

from sharding import ModuloRouter, movement_report, stable_hash

pytestmark = pytest.mark.unit


def test_routes_by_hash_modulo_shard_count():
    router = ModuloRouter(["a", "b", "c"])
    for key in ("x", "y", 42):
        assert router.shard_for(key) == ["a", "b", "c"][stable_hash(key) % 3]


def test_spreads_keys_evenly():
    router = ModuloRouter(["a", "b", "c", "d"])
    counts = Counter(router.shard_for(f"k{i}") for i in range(8_000))
    assert all(1_800 < c < 2_200 for c in counts.values())


def test_adding_a_shard_moves_most_keys():
    keys = [f"k{i}" for i in range(5_000)]
    old = ModuloRouter(["a", "b", "c", "d"])
    report = movement_report(keys, old, old.with_shards(["a", "b", "c", "d", "e"]))
    assert 75 < report.percent_moved < 85  # theory: 4/5 = 80%


@pytest.mark.parametrize("shards", [[], ["a", "a"]])
def test_rejects_bad_shard_lists(shards):
    with pytest.raises(ValueError):
        ModuloRouter(shards)
