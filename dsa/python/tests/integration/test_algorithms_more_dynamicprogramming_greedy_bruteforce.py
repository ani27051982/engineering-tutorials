"""Integration: new DP and greedy answers cross-checked against brute force on small seeded inputs.

* LIS length/sequence, edit distance and matrix-chain cost against exhaustive search;
* fractional knapsack is never worse than 0/1 knapsack (the DP lesson) and equals it when
  everything fits; activity selection matches the largest compatible subset;
* Huffman's total equals the optimum found by brute force over merge orders, and its
  codes decode back to the message.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import functools
import itertools
import random

import pytest

from algorithms.dynamicprogramming.editdistance import edit_distance
from algorithms.dynamicprogramming.knapsack import knapsack
from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length, lis_sequence
from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain
from algorithms.greedy.activityselection import activity_selection
from algorithms.greedy.fractionalknapsack import fractional_knapsack
from algorithms.greedy.huffmancoding import huffman_codes, huffman_total_bits

pytestmark = pytest.mark.integration


def brute_lis(nums: list[int]) -> tuple[int, list[int]]:
    """Longest strictly increasing subsequence; ties broken by the smallest index list."""
    for size in range(len(nums), 0, -1):
        for picks in itertools.combinations(range(len(nums)), size):  # lexicographic index order
            values = [nums[i] for i in picks]
            if all(a < b for a, b in zip(values, values[1:])):
                return size, values
    return 0, []


def brute_edit_distance(a: str, b: str) -> int:
    """Plain recursion over the three edits (memoised only to keep it fast)."""

    @functools.cache
    def go(i: int, j: int) -> int:
        if i == 0 or j == 0:
            return i + j
        return min(go(i - 1, j) + 1, go(i, j - 1) + 1, go(i - 1, j - 1) + (a[i - 1] != b[j - 1]))

    return go(len(a), len(b))


def brute_matrix_chain(dims: list[int]) -> int:
    """Try every split recursively (exponential)."""

    def go(i: int, j: int) -> int:
        if i == j:
            return 0
        return min(go(i, k) + go(k + 1, j) + dims[i - 1] * dims[k] * dims[j] for k in range(i, j))

    return go(1, len(dims) - 1)


@pytest.mark.parametrize("seed", range(30))
def test_lis_matches_brute_force(seed: int) -> None:
    rng = random.Random(seed)
    nums = [rng.randint(0, 6) for _ in range(rng.randint(0, 10))]
    length, sequence = brute_lis(nums)
    assert lis_length(nums) == length
    assert lis_sequence(nums) == sequence


@pytest.mark.parametrize("seed", range(30))
def test_edit_distance_matches_brute_force(seed: int) -> None:
    rng = random.Random(100 + seed)
    a = "".join(rng.choice("abc") for _ in range(rng.randint(0, 7)))
    b = "".join(rng.choice("abc") for _ in range(rng.randint(0, 7)))
    assert edit_distance(a, b) == brute_edit_distance(a, b)


@pytest.mark.parametrize("seed", range(20))
def test_matrix_chain_matches_brute_force(seed: int) -> None:
    rng = random.Random(200 + seed)
    dims = [rng.randint(1, 30) for _ in range(rng.randint(2, 8))]
    assert matrix_chain(dims)["cost"] == brute_matrix_chain(dims)


@pytest.mark.parametrize("seed", range(30))
def test_fractional_knapsack_bounds_zero_one_knapsack(seed: int) -> None:
    rng = random.Random(300 + seed)
    n = rng.randint(0, 7)
    weights = [rng.randint(1, 9) for _ in range(n)]
    values = [rng.randint(0, 20) for _ in range(n)]
    capacity = rng.randint(0, 30)
    fractional = fractional_knapsack(weights, values, capacity)
    whole = knapsack(weights, values, capacity)
    assert fractional >= whole - 1e-9
    if sum(weights) <= capacity:
        assert fractional == pytest.approx(whole) == sum(values)


@pytest.mark.parametrize("seed", range(30))
def test_activity_selection_is_maximum(seed: int) -> None:
    rng = random.Random(400 + seed)
    acts = []
    for _ in range(rng.randint(0, 8)):
        start = rng.randint(0, 10)
        acts.append([start, start + rng.randint(0, 4)])

    def compatible(chosen: tuple[list[int], ...]) -> bool:
        ordered = sorted(chosen, key=lambda a: (a[1], a[0]))
        return all(b[0] >= a[1] for a, b in zip(ordered, ordered[1:]))

    best = max((len(c) for r in range(len(acts) + 1) for c in itertools.combinations(acts, r) if compatible(c)), default=0)
    assert len(activity_selection(acts)) == best


def brute_huffman_cost(freqs: list[int]) -> int:
    """Optimal merge cost by trying every pair to merge at every step (exponential)."""
    if len(freqs) == 1:
        return freqs[0]  # a single symbol still costs one bit per occurrence
    best = None
    for i, j in itertools.combinations(range(len(freqs)), 2):
        merged = freqs[i] + freqs[j]
        rest = [f for k, f in enumerate(freqs) if k not in (i, j)] + [merged]
        cost = merged + (brute_huffman_cost(rest) if len(rest) > 1 else 0)
        best = cost if best is None else min(best, cost)
    assert best is not None
    return best


@pytest.mark.parametrize("seed", range(20))
def test_huffman_is_optimal_and_decodes(seed: int) -> None:
    rng = random.Random(500 + seed)
    n = rng.randint(1, 6)
    freqs = [(chr(ord("a") + i), rng.randint(1, 9)) for i in range(n)]
    assert huffman_total_bits(freqs) == brute_huffman_cost([f for _, f in freqs])

    codes = dict(huffman_codes(freqs))
    message = "".join(rng.choice([s for s, _ in freqs]) for _ in range(30))
    bits = "".join(codes[ch] for ch in message)
    decode = {code: symbol for symbol, code in codes.items()}
    decoded, current = [], ""
    for bit in bits:
        current += bit
        if current in decode:  # prefix-free: the first hit is the symbol
            decoded.append(decode[current])
            current = ""
    assert "".join(decoded) == message and current == ""
