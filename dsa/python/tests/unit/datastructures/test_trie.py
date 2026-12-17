"""Unit tests for :class:`datastructures.trie.Trie`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.trie import Trie

pytestmark = pytest.mark.unit


def distinct_prefixes(words: set[str]) -> int:
    return len({w[:i] for w in words for i in range(1, len(w) + 1)})


def test_empty_trie() -> None:
    trie = Trie()
    assert trie.size() == 0 and trie.node_count() == 1
    assert trie.search("") is False and trie.starts_with("") is False
    assert trie.count_prefix("") == 0 and trie.autocomplete("") == []
    assert trie.delete("a") is False


def test_insert_search_and_prefixes() -> None:
    trie = Trie()
    for word in ["car", "cart", "care", "dog"]:
        assert trie.insert(word) is True
    assert trie.insert("car") is False
    assert trie.search("car") and not trie.search("ca") and not trie.search("cars")
    assert trie.starts_with("ca") and not trie.starts_with("x")
    assert trie.count_prefix("car") == 3 and trie.count_prefix("") == 4
    assert trie.node_count() == 1 + distinct_prefixes({"car", "cart", "care", "dog"})


def test_autocomplete_sorted_by_character_code() -> None:
    trie = Trie()
    for word in ["ban", "b", "Band", "banana", "bandana"]:
        trie.insert(word)
    assert trie.autocomplete("") == ["Band", "b", "ban", "banana", "bandana"]
    assert trie.autocomplete("ban") == ["ban", "banana", "bandana"]
    assert trie.autocomplete("x") == []


def test_any_ascii_characters() -> None:
    trie = Trie()
    for word in ["a-b", "a b", "A1", "a!"]:
        trie.insert(word)
    assert trie.autocomplete("a") == ["a b", "a!", "a-b"]
    assert "A1" in trie and 5 not in trie


def test_delete_absent_or_prefix_only_returns_false() -> None:
    trie = Trie()
    trie.insert("apple")
    assert trie.delete("app") is False and trie.delete("apples") is False
    assert trie.size() == 1 and trie.node_count() == 6


def test_random_operations_against_set() -> None:
    rng = random.Random(12)
    trie = Trie()
    model: set[str] = set()
    for _ in range(2000):
        word = "".join(rng.choice("abc") for _ in range(rng.randint(0, 4)))
        if rng.random() < 0.6:
            assert trie.insert(word) is (word not in model)
            model.add(word)
        else:
            assert trie.delete(word) is (word in model)
            model.discard(word)
        assert trie.node_count() == 1 + distinct_prefixes(model)
    for prefix in ["", "a", "ab", "cab", "ccc"]:
        expected = sorted(w for w in model if w.startswith(prefix))
        assert trie.autocomplete(prefix) == expected
        assert trie.count_prefix(prefix) == len(expected)
        assert trie.starts_with(prefix) is bool(expected)
