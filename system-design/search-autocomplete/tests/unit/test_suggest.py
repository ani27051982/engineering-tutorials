"""Unit: ranked suggestions, exact matches blended with corrections (example 3).

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete import Suggester, Suggestion, Trie, merge_ranked

pytestmark = pytest.mark.unit

WORDS = {"amazon": 400, "amazne": 20, "weather": 800, "weather radar": 600, "water bottle": 40,
         "world news": 300, "news": 500}


@pytest.fixture
def suggester():
    return Suggester(Trie.from_scores(WORDS, k=5), fuzzy_penalty=4)


def test_exact_prefix_is_normalized_and_ranked(suggester):
    got = suggester.suggest("  WEA", 3, fuzzy=False)
    assert [(s.query, s.score, s.fuzzy) for s in got] == [("weather", 800, False), ("weather radar", 600, False)]
    # With corrections on, "wea" -> "wa" (one extra letter) fills the free slot, penalised.
    assert suggester.suggest("wea", 3)[2] == Suggestion("water bottle", 10, True, "wa")


def test_short_prefixes_are_not_corrected(suggester):
    assert [s.query for s in suggester.suggest("wa", 5)] == ["water bottle"]
    assert suggester.suggest("xy", 5) == []


def test_correction_is_penalised_but_can_beat_a_rare_exact_match(suggester):
    got = suggester.suggest("amazn", 3)
    assert [(s.query, s.score, s.fuzzy) for s in got] == [("amazon", 100, True), ("amazne", 20, False)]


def test_query_found_exactly_and_by_correction_appears_once_as_exact(suggester):
    got = suggester.suggest("weat", 5)
    assert [s.query for s in got].count("weather") == 1
    assert next(s for s in got if s.query == "weather").fuzzy is False
    assert next(s for s in got if s.query == "water bottle").score == 10  # 40 // 4, via "wat"


def test_fuzzy_can_be_switched_off(suggester):
    assert suggester.suggest("amzon", 5, fuzzy=False) == []
    assert suggester.suggest("amzon", 5)[0].matched_prefix == "amazon"


def test_merge_ranked_orders_by_score_then_exact_then_name():
    a = [Suggestion("b", 5), Suggestion("c", 7, True)]
    b = [Suggestion("a", 5, True), Suggestion("b", 5, True), Suggestion("d", 1)]
    assert [s.query for s in merge_ranked([a, b], 3)] == ["c", "b", "a"]
    assert merge_ranked([a, b], 10)[1] == Suggestion("b", 5)  # the exact copy of "b" kept
    assert Suggestion("x", 1).as_dict() == {"query": "x", "score": 1, "fuzzy": False, "matched_prefix": ""}


def test_validation():
    with pytest.raises(ValueError):
        Suggester(Trie(), fuzzy_penalty=0)
    with pytest.raises(ValueError):
        Suggester(Trie(), min_fuzzy_length=0)
