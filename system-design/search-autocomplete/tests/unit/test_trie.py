"""Unit: the trie with per-node top-k caches (example 1).

Author: Animesh Kumar Dubey
"""

import random

import pytest

from autocomplete import Trie

pytestmark = pytest.mark.unit

SCORES = {"car": 40, "card": 25, "care": 55, "cart": 70, "cat": 90, "dog": 60, "door": 30}


def brute_top(scores, prefix, k):
    hits = [(q, s) for q, s in scores.items() if q.startswith(prefix) and s > 0]
    return sorted(hits, key=lambda qs: (-qs[1], qs[0]))[:k]


def test_top_returns_ranked_completions_from_the_cache():
    trie = Trie.from_scores(SCORES, k=3)
    assert trie.top("") == [("cat", 90), ("cart", 70), ("dog", 60)]
    assert trie.top("car") == [("cart", 70), ("care", 55), ("car", 40)]
    assert trie.top("do", 1) == [("dog", 60)]
    assert trie.top("x") == []


def test_a_query_is_also_a_completion_of_itself():
    trie = Trie.from_scores({"car": 5, "cart": 1})
    assert trie.top("car") == [("car", 5), ("cart", 1)]


def test_cached_lookup_matches_full_scan_and_costs_only_the_prefix_walk():
    trie = Trie.from_scores(SCORES, k=3)
    for prefix in ["", "c", "ca", "car", "d", "do", "zz"]:
        cached, cost = trie.top_with_cost(prefix)
        scanned, scan_cost = trie.scan(prefix)
        assert cached == scanned == brute_top(SCORES, prefix, 3)
        assert cost <= len(prefix) + 1 <= scan_cost or prefix == "zz"
    assert trie.top_with_cost("")[1] == 1
    assert trie.scan("")[1] == trie.stats()["nodes"]


def test_ties_are_broken_alphabetically():
    trie = Trie.from_scores({"beta": 5, "alpha": 5, "gamma": 5}, k=2)
    assert trie.top("") == [("alpha", 5), ("beta", 5)]


def test_set_score_replaces_and_add_increments():
    trie = Trie(k=2)
    trie.set_score("news", 3)
    assert trie.add("news") == 4 and trie.add("new", 2) == 2
    trie.set_score("news", 1)
    assert trie.top("ne") == [("new", 2), ("news", 1)]
    assert trie.score("news") == 1 and trie.score("ne") == 0 and trie.score("nope") == 0


def test_remove_prunes_nodes_and_updates_caches():
    trie = Trie.from_scores(SCORES, k=3)
    nodes = trie.stats()["nodes"]
    assert trie.remove("door") and not trie.remove("door") and not trie.remove("nothing")
    assert trie.stats()["nodes"] == nodes - 2  # "o" and "r" of "door"; "do" still leads to "dog"
    assert "door" not in trie and len(trie) == 6
    assert trie.top("do") == [("dog", 60)]
    trie.remove("dog")
    assert not trie.has_prefix("d") and trie.top("d") == []


def test_removing_an_inner_query_keeps_longer_ones():
    trie = Trie.from_scores({"car": 9, "cart": 1})
    trie.remove("car")
    assert trie.top("c") == [("cart", 1)] and trie.has_prefix("car")


def test_items_are_alphabetical_and_stats_count_the_caches():
    trie = Trie.from_scores(SCORES, k=3)
    assert [q for q, _ in trie.items()] == sorted(SCORES)
    stats = trie.stats()
    assert stats == {"queries": 7, "nodes": 13, "cached_entries": 23, "k": 3}
    assert sorted(trie.node_strings())[:3] == ["", "c", "ca"]


def test_random_updates_match_brute_force():
    rng = random.Random(5)
    words = ["a", "ab", "abc", "abd", "b", "ba", "bad", "bat", "cab", "cat", "dab"]
    trie, truth = Trie(k=4), {}
    for _ in range(500):
        w = rng.choice(words)
        s = rng.choice([0, 0, 1, 2, 3, 5, 8, 13])
        trie.set_score(w, s)
        truth[w] = s
        p = rng.choice(["", "a", "ab", "b", "ba", "c", "d", "x"])
        assert trie.top(p) == brute_top(truth, p, 4)
    assert len(trie) == sum(1 for s in truth.values() if s)


def test_errors():
    with pytest.raises(ValueError):
        Trie(k=0)
    trie = Trie(k=3)
    with pytest.raises(ValueError):
        trie.set_score("", 1)
    with pytest.raises(ValueError):
        trie.set_score("x", -1)
    with pytest.raises(ValueError):
        trie.set_score("x", 1.5)
    with pytest.raises(ValueError):
        trie.top("x", 4)  # more than the cache holds
    with pytest.raises(ValueError):
        trie.top("x", 0)
