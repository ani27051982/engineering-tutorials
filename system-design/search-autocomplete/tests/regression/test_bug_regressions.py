"""Named regressions: each test is a bug that is easy to (re)introduce in an autocomplete system.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from autocomplete import (
    DAY_MS,
    AutocompleteService,
    FakeClock,
    FrequencyAggregator,
    PrefixRangeRouter,
    Suggester,
    Trie,
    balanced_boundaries,
    prefixes_within_one_edit,
)

pytestmark = pytest.mark.regression

T0 = 1_767_571_200_000


def test_topk_cache_updated_when_score_decreases():
    """Bug: on update, each node's cached list was patched in place. A demoted
    query stayed at the top of its ancestors' lists, and the query that should
    replace it (in a sibling subtree, never in that list) could not appear."""
    trie = Trie.from_scores({"cat": 90, "cart": 70, "dog": 60}, k=2)
    trie.set_score("cat", 10)
    assert trie.top("") == [("cart", 70), ("dog", 60)]
    assert trie.top("ca") == [("cart", 70), ("cat", 10)]


def test_removed_query_disappears_from_every_ancestor_cache():
    """Bug: deleting a blocked query only cleared its own node; the root and
    every prefix node kept suggesting it until the next full rebuild."""
    trie = Trie.from_scores({"bad word": 99, "bad weather": 5, "banana": 7}, k=3)
    trie.remove("bad word")
    for prefix in ["", "b", "ba", "bad", "bad w"]:
        assert "bad word" not in [q for q, _ in trie.top(prefix)]


def test_ties_break_alphabetically_for_stable_suggestions():
    """Bug: equal scores came back in insertion (or hash) order, so the list
    flickered between keystrokes and between servers built in another order."""
    a = Trie.from_scores({"zoo": 5, "zebra": 5, "zinc": 5}, k=3)
    b = Trie(k=3)
    for q in ["zinc", "zoo", "zebra"]:
        b.set_score(q, 5)
    assert a.top("z") == b.top("z") == [("zebra", 5), ("zinc", 5), ("zoo", 5)]


def test_prefix_spanning_shard_boundary_queries_both_shards():
    """Bug: routing by the prefix's own position (bisect) sent "m" only to the
    shard where "m" sorts, missing every "mu..." query on the next shard."""
    router = PrefixRangeRouter(["", "me"], k=5)
    router.load({"mango": 1, "music": 9})
    got, shards = router.suggest("m", 5, fuzzy=False)
    assert shards == [0, 1] and [s.query for s in got] == ["music", "mango"]


def test_query_equal_to_a_boundary_lives_on_the_upper_shard():
    """Bug: an inclusive upper bound put a query equal to a boundary on two
    shards (or none); ranges are [lo, hi)."""
    router = PrefixRangeRouter(["", "news"], k=5)
    router.load({"news": 5, "new": 3})
    assert [len(s.trie) for s in router.shards] == [1, 1]
    assert [s.query for s in router.suggest("new", 5, fuzzy=False)[0]] == ["news", "new"]


def test_decay_is_integer_math_and_independent_of_log_order():
    """Bug: float decay (0.5 ** age) summed in arrival order gave scores that
    differed in the last digit between runs, flipping near-ties."""
    lines = [(T0 + d * DAY_MS + i, q) for d in range(5) for i, q in enumerate(["a", "b", "a", "c"] * (d + 1))]
    forward, backward = FrequencyAggregator(min_count=1), FrequencyAggregator(min_count=1)
    forward.ingest(lines)
    backward.ingest(reversed(lines))
    as_of = T0 + 4 * DAY_MS
    assert forward.scores(as_of) == backward.scores(as_of)
    assert all(isinstance(v, int) for v in forward.scores(as_of).values())


def test_queries_differing_only_in_case_or_spaces_are_counted_together():
    """Bug: counting raw strings split "Weather", "weather " and "WEATHER"
    into three entries, none of which reached the top 5."""
    agg = FrequencyAggregator(min_count=3)
    agg.ingest([(T0, "Weather"), (T0, "weather "), (T0, "  WEATHER")])
    assert agg.scores(T0) == {"weather": 3_000}


def test_rare_queries_are_never_suggested():
    """Bug: with no minimum count, a query typed once (often a typo, sometimes
    a private name or address) was suggested to everyone."""
    svc = AutocompleteService(FakeClock(T0), min_count=5)
    svc.ingest([(T0, "jane doe 12 elm street")] + [(T0, "jane austen")] * 5)
    svc.rebuild()
    assert [s["query"] for s in svc.suggest("jane")["suggestions"]] == ["jane austen"]


def test_fuzzy_is_skipped_for_short_prefixes():
    """Bug: correcting a 2-letter prefix matched almost every query and pushed
    the real completions out of the list."""
    trie = Trie.from_scores({"nw york": 1, "news": 50, "nba": 40, "w": 30}, k=5)
    assert [s.query for s in Suggester(trie).suggest("nw", 5)] == ["nw york"]
    assert len(prefixes_within_one_edit(trie, "nw")[0]) > 2  # what would have been searched


def test_exact_match_wins_over_its_own_correction():
    """Bug: a query reachable both exactly and through a corrected prefix
    appeared twice, once with the penalised score."""
    trie = Trie.from_scores({"weather": 100, "wether": 2}, k=5)
    got = Suggester(trie).suggest("weth", 5)
    assert [(s.query, s.fuzzy) for s in got] == [("weather", True), ("wether", False)]
    got = Suggester(trie).suggest("weat", 5)
    assert [(s.query, s.fuzzy) for s in got] == [("weather", False)]


def test_trailing_space_is_not_dropped_from_the_prefix():
    """Bug: normalising "new " to "new" suggested "newark" to someone who had
    finished the word "new"."""
    trie = Trie.from_scores({"newark": 9, "new york": 5}, k=5)
    assert [s.query for s in Suggester(trie).suggest("new ", 5, fuzzy=False)] == ["new york"]


def test_long_query_does_not_hit_the_recursion_limit():
    """Bug: a recursive insert / scan crashed on a 5,000-character "query"
    (pasted text) once the trie was used without the normaliser's length cap."""
    trie = Trie(k=2)
    long = "a" * 5_000
    trie.set_score(long, 1)
    assert trie.top("a" * 100) == [(long, 1)] and trie.scan("a")[0] == [(long, 1)]
    assert list(trie.items()) == [(long, 1)]


def test_balanced_boundaries_never_repeat_with_a_dominant_query():
    """Bug: one query holding most of the weight produced the same boundary
    twice, creating an empty, unreachable shard and a router error."""
    b = balanced_boundaries({"a": 1, "b": 1, "weather": 1_000, "x": 1, "y": 1}, 4)
    assert b == sorted(set(b)) and len(b) == 4
    PrefixRangeRouter(b)


def test_readers_never_see_a_half_built_snapshot():
    """Bug: rebuilding the live tries in place served empty or partial
    suggestions for the seconds a rebuild took."""
    svc = AutocompleteService(FakeClock(T0), shards=2, min_count=1)
    svc.ingest([(T0, w) for w in ["apple", "banana", "cherry", "zebra"]])
    svc.rebuild()
    seen = []
    original_load = PrefixRangeRouter.load

    def slow_load(router, scores):
        seen.append([s["query"] for s in svc.suggest("", 5)["suggestions"]])  # a read mid-build
        original_load(router, scores)

    PrefixRangeRouter.load = slow_load
    try:
        svc.rebuild()
    finally:
        PrefixRangeRouter.load = original_load
    assert seen == [["apple", "banana", "cherry", "zebra"]]


def test_concurrent_rebuilds_get_distinct_versions():
    """Bug: two rebuilds at once both read version n and both published n + 1."""
    svc = AutocompleteService(FakeClock(T0), min_count=1)
    svc.ingest([(T0, "x")])
    versions = []
    threads = [threading.Thread(target=lambda: versions.append(svc.rebuild()["version"])) for _ in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert sorted(versions) == list(range(1, 9))
