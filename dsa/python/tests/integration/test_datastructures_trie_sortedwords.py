"""Integration: trie autocomplete equals filtering a merge-sorted word list by prefix.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.sorting.mergesort import merge_sort
from datastructures.trie import Trie

pytestmark = pytest.mark.integration


def random_words(seed: int, count: int = 300) -> list[str]:
    rng = random.Random(seed)
    alphabet = "abcAB"
    return ["".join(rng.choice(alphabet) for _ in range(rng.randint(0, 6))) for _ in range(count)]


@pytest.mark.parametrize("seed", [1, 2, 3])
def test_autocomplete_equals_sorted_prefix_filter(seed: int) -> None:
    words = random_words(seed)
    trie = Trie()
    for word in words:
        trie.insert(word)
    sorted_words = merge_sort(list(set(words)))
    prefixes = {"", "a", "B", "ab", "Ab", "abc", "zzz"} | {w[:2] for w in words[:30]}
    for prefix in prefixes:
        expected = [w for w in sorted_words if w.startswith(prefix)]
        assert trie.autocomplete(prefix) == expected, prefix
        assert trie.count_prefix(prefix) == len(expected)


def test_autocomplete_after_deletes_equals_filtering_remaining_words() -> None:
    words = list(set(random_words(4)))
    trie = Trie()
    for word in words:
        trie.insert(word)
    rng = random.Random(5)
    removed = set(rng.sample(words, len(words) // 2))
    for word in removed:
        assert trie.delete(word)
    remaining = merge_sort([w for w in words if w not in removed])
    assert trie.autocomplete("") == remaining
    for prefix in ["a", "b", "A", "aB"]:
        assert trie.autocomplete(prefix) == [w for w in remaining if w.startswith(prefix)]
