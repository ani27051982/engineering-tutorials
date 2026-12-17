"""Unit tests for :mod:`algorithms.greedy.huffmancoding`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random

import pytest

from algorithms.greedy.huffmancoding import huffman_codes, huffman_total_bits

pytestmark = pytest.mark.unit

CLRS = [("a", 45), ("b", 13), ("c", 12), ("d", 16), ("e", 9), ("f", 5)]


def test_clrs_example() -> None:
    assert huffman_codes(CLRS) == [
        ("a", "0"), ("b", "101"), ("c", "100"), ("d", "111"), ("e", "1101"), ("f", "1100"),
    ]
    assert huffman_total_bits(CLRS) == 224


def test_single_symbol_gets_code_zero() -> None:
    assert huffman_codes([("x", 7)]) == [("x", "0")]
    assert huffman_total_bits([("x", 7)]) == 7


def test_leaf_ties_with_merged_node_prefer_older_node() -> None:
    assert huffman_codes([("a", 1), ("b", 1), ("c", 2)]) == [("a", "10"), ("b", "11"), ("c", "0")]


def test_accepts_lists_as_pairs() -> None:
    assert huffman_codes([["a", 3], ["b", 1]]) == [("a", "1"), ("b", "0")]  # type: ignore[list-item]


@pytest.mark.parametrize("freqs", [[], [("a", 0), ("b", 1)], [("a", -2)], [("a", 1), ("a", 2)]])
def test_rejects_bad_input(freqs: list[tuple[str, int]]) -> None:
    with pytest.raises(ValueError):
        huffman_codes(freqs)
    with pytest.raises(ValueError):
        huffman_total_bits(freqs)


def test_codes_are_prefix_free_and_binary() -> None:
    rng = random.Random(11)
    for _ in range(50):
        n = rng.randint(1, 12)
        freqs = [(chr(ord("a") + i), rng.randint(1, 30)) for i in range(n)]
        codes = [code for _, code in huffman_codes(freqs)]
        assert all(code and set(code) <= {"0", "1"} for code in codes)
        for x, y in itertools.permutations(codes, 2):
            assert not y.startswith(x)


def test_deep_skewed_tree_does_not_recurse() -> None:
    # Powers of two give a completely skewed tree, 1999 levels deep.
    freqs = [(f"s{i}", 2**i) for i in range(2000)]
    codes = dict(huffman_codes(freqs))
    assert len(codes["s0"]) == 1999
    assert codes["s1999"] == "1"
