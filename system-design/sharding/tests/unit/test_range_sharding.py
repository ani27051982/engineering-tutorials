"""Unit tests for example 1, range sharding.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import RangeRouter

pytestmark = pytest.mark.unit


@pytest.fixture
def router():
    return RangeRouter(["g", "n", "t"], ["s0", "s1", "s2", "s3"])


@pytest.mark.parametrize(
    "key, shard",
    [("alice", "s0"), ("frank", "s0"), ("g", "s1"), ("mallory", "s1"), ("oscar", "s2"), ("zoe", "s3")],
)
def test_keys_route_to_their_range(router, key, shard):
    assert router.shard_for(key) == shard


def test_range_scan_visits_only_overlapping_shards(router):
    assert router.shards_for_range("b", "f") == ["s0"]
    assert router.shards_for_range("h", "p") == ["s1", "s2"]
    assert router.shards_for_range("a", "n") == ["s0", "s1"]  # "n" is excluded
    assert router.shards_for_range("p", "p") == []


def test_ranges_describe_half_open_intervals(router):
    assert router.ranges() == [(None, "g", "s0"), ("g", "n", "s1"), ("n", "t", "s2"), ("t", None, "s3")]


def test_split_moves_only_the_upper_half_of_one_range(router):
    split = router.split("s1", "k", "s1b")
    assert split.shard_names == ["s0", "s1", "s1b", "s2", "s3"]
    assert split.shard_for("h") == "s1" and split.shard_for("k") == "s1b"
    assert split.shard_for("alice") == router.shard_for("alice")


def test_split_point_must_be_inside_the_range(router):
    with pytest.raises(ValueError):
        router.split("s1", "a", "x")
    with pytest.raises(ValueError):
        router.split("s0", "g", "x")


def test_integer_keys_work_too():
    by_id = RangeRouter([1_000, 2_000], ["old", "mid", "new"])
    assert [by_id.shard_for(k) for k in (5, 1_000, 1_999, 10**9)] == ["old", "mid", "mid", "new"]


@pytest.mark.parametrize(
    "splits, shards",
    [(["a"], ["x"]), (["b", "a"], ["x", "y", "z"]), (["a"], ["x", "x"])],
)
def test_invalid_layouts_are_rejected(splits, shards):
    with pytest.raises(ValueError):
        RangeRouter(splits, shards)
