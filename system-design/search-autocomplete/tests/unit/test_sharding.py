"""Unit: prefix-range shards and the router (example 5).

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete import (
    PrefixRangeRouter,
    Trie,
    balanced_boundaries,
    equal_letter_boundaries,
    prefix_overlaps,
    shard_loads,
)

pytestmark = pytest.mark.unit

WORDS = {"apple": 10, "banana": 20, "mango": 30, "melon": 5, "music": 50, "news": 40, "speed test": 60,
         "spotify": 45, "weather": 90, "zoom": 15}


@pytest.mark.parametrize("prefix, lo, hi, expected", [
    ("m", "", "m", False),     # every "m..." string is >= "m"
    ("m", "", "me", True),     # "ma..." is below "me"
    ("m", "me", None, True),
    ("me", "mu", None, False),
    ("mu", "me", "n", True),
    ("s", "sp", "t", True),    # lo starts with the prefix
    ("sa", "sp", "t", False),  # lo is larger inside the prefix
    ("", "x", None, True),
])
def test_prefix_overlaps(prefix, lo, hi, expected):
    assert prefix_overlaps(prefix, lo, hi) is expected


def test_every_query_lands_on_exactly_one_shard_and_routing_finds_it():
    router = PrefixRangeRouter(["", "m", "me", "s"], k=5)
    router.load(WORDS)
    assert sum(len(s.trie) for s in router.shards) == len(WORDS)
    assert [router.shard_for_query(q) for q in ["apple", "mango", "melon", "music", "zoom"]] == [0, 1, 2, 2, 3]
    for q in WORDS:
        for i in range(len(q) + 1):
            assert router.shard_for_query(q) in router.shards_for_prefix(q[:i])


def test_prefix_inside_one_range_asks_one_shard_and_straddling_prefix_asks_several():
    router = PrefixRangeRouter(["", "m", "me", "s"], k=5)
    router.load(WORDS)
    assert router.shards_for_prefix("n") == [2]
    assert router.shards_for_prefix("m") == [1, 2]
    assert router.shards_for_prefix("") == [0, 1, 2, 3]
    got, shards = router.suggest("m", 3, fuzzy=False)
    assert shards == [1, 2] and [s.query for s in got] == ["music", "mango", "melon"]
    assert [s.requests for s in router.shards] == [0, 1, 1, 0]


def test_sharded_answers_equal_a_single_trie():
    router = PrefixRangeRouter(["", "f", "mu", "sp", "w"], k=5)
    router.load(WORDS)
    single = Trie.from_scores(WORDS, k=5)
    for p in ["", "a", "m", "me", "s", "sp", "w", "x"]:
        got, _ = router.suggest(p, 5, fuzzy=False)
        assert [(s.query, s.score) for s in got] == single.top(p)


def test_fuzzy_lookups_go_to_every_shard():
    router = PrefixRangeRouter(["", "m", "w"], k=5)
    router.load(WORDS)
    got, shards = router.suggest("veather", 5)
    assert shards == [0, 1, 2] and got[0].query == "weather" and got[0].fuzzy
    assert router.suggest("ve", 5)[1] == [1]  # too short to correct: routed by range only


def test_equal_letter_boundaries():
    assert equal_letter_boundaries(1) == [""]
    assert equal_letter_boundaries(4) == ["", "g", "n", "t"]
    with pytest.raises(ValueError):
        equal_letter_boundaries(0)


def test_balanced_boundaries_split_by_weight():
    b = balanced_boundaries(WORDS, 3)
    assert b[0] == "" and b == sorted(b) and len(set(b)) == 3
    router = PrefixRangeRouter(b)
    router.load(WORDS)
    weights = [sum(s for _, s in shard.trie.items()) for shard in router.shards]
    assert max(weights) <= 2 * sum(WORDS.values()) // 3


def test_balanced_boundaries_are_short_prefixes():
    assert balanced_boundaries({"speed": 1, "spotify": 1}, 2) == ["", "spo"]
    with pytest.raises(ValueError):
        balanced_boundaries({"a": 1}, 2)


def test_shard_loads_counts_fan_out():
    router = PrefixRangeRouter(["", "m", "me"])
    load = shard_loads(router, ["a", "m", "mu", ""])
    assert load["per_shard"] == [2, 2, 3] and load["fanned_out"] == 2 and load["requests"] == 4


def test_shard_loads_with_typo_search_counts_what_the_router_really_sends():
    router = PrefixRangeRouter(["", "m", "me"], k=5)
    router.load(WORDS)
    stream = ["a", "mu", "mus", "musi", ""]
    load = shard_loads(router, stream, fuzzy=True)
    for p in stream:
        router.suggest(p)
    assert load["per_shard"] == [s.requests for s in router.shards] == [4, 3, 4]
    assert load["fanned_out"] == 3  # "a" and "mu" are too short to correct: one shard each


def test_router_validation():
    with pytest.raises(ValueError):
        PrefixRangeRouter([])
    with pytest.raises(ValueError):
        PrefixRangeRouter(["a"])
    with pytest.raises(ValueError):
        PrefixRangeRouter(["", "m", "m"])
