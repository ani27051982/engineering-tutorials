"""Unit: typo tolerance, stored prefixes within one edit (example 4).

Author: Animesh Kumar Dubey
"""

import random

import pytest

from autocomplete import Trie, edit_distance, one_edit_variants, prefixes_within_one_edit

pytestmark = pytest.mark.unit

WORDS = {"amazon": 50, "amazon prime": 9, "weather": 80, "weather radar": 60, "water": 7, "news": 40,
         "netflix": 30, "python": 12, "youtube": 70}


@pytest.fixture
def trie():
    return Trie.from_scores(WORDS, k=5)


@pytest.mark.parametrize("typed, expected", [
    ("amzon", "amazon"),      # missing character
    ("amazzon", "amazon"),    # extra character
    ("amezon", "amazon"),     # substitution
    ("amaozn", "amazon"),     # transposition
    ("veather", "weather"),   # first letter wrong
    ("netflx", "netflix"),
])
def test_each_kind_of_edit_is_found(trie, typed, expected):
    near, _ = prefixes_within_one_edit(trie, typed)
    assert near.get(expected) == 1


def test_exact_prefix_is_reported_with_zero_edits(trie):
    near, _ = prefixes_within_one_edit(trie, "wea")
    assert near["wea"] == 0
    assert "wa" in near or "wat" in near  # "wea" -> "wa" (extra e) and "wat" (substitution) both exist


def test_transpositions_can_be_switched_off(trie):
    assert "amazo" not in prefixes_within_one_edit(trie, "amaoz", transpositions=False)[0]
    assert prefixes_within_one_edit(trie, "amaoz")[0]["amazo"] == 1


def test_nothing_within_one_edit(trie):
    assert prefixes_within_one_edit(trie, "qqqq")[0] == {}


def test_edit_distance():
    assert edit_distance("kitten", "sitting") == 3
    assert edit_distance("ab", "ba") == 1
    assert edit_distance("ab", "ba", transpositions=False) == 2
    assert edit_distance("", "abc") == 3 and edit_distance("abc", "abc") == 0


def test_naive_variants_include_every_kind_of_edit():
    v = one_edit_variants("ab", alphabet="ab")
    assert {"b", "a", "aab", "abb", "bb", "aa", "ba"} <= v and "ab" not in v
    assert all(edit_distance("ab", x) == 1 for x in v)


def test_trie_walk_finds_exactly_the_completions_brute_force_finds():
    """Compare against every trie node string at distance <= 1 (the definition)."""
    rng = random.Random(3)
    trie = Trie.from_scores(WORDS, k=5)
    nodes = [s for s in trie.node_strings() if s and trie.has_prefix(s)]

    def completions(prefixes):
        return {q for q, _ in trie.items() if any(q.startswith(p) for p in prefixes)}

    for _ in range(300):
        word = rng.choice(list(WORDS))
        typed = list(word[: rng.randint(1, len(word))])
        op = rng.randrange(4)
        i = rng.randrange(len(typed))
        if op == 0:
            typed[i] = rng.choice("aeiouxyz ")
        elif op == 1:
            typed.insert(i, rng.choice("aeiouxyz"))
        elif op == 2 and len(typed) > 1:
            del typed[i]
        elif op == 3 and i + 1 < len(typed):
            typed[i], typed[i + 1] = typed[i + 1], typed[i]
        typed = "".join(typed)
        near, _ = prefixes_within_one_edit(trie, typed)
        brute = [n for n in nodes if edit_distance(typed, n) <= 1]
        assert completions(near) == completions(brute), typed
        assert all(edit_distance(typed, p) == e for p, e in near.items())
