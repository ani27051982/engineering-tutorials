"""Integration: DP answers cross-checked against brute force on seeded random small inputs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random

import pytest

from algorithms.dynamicprogramming.coinchange import coin_change
from algorithms.dynamicprogramming.knapsack import knapsack
from algorithms.dynamicprogramming.longestcommonsubsequence import lcs
from algorithms.sorting.mergesort import merge_sort

pytestmark = pytest.mark.integration


def brute_coin_change(coins: list[int], amount: int) -> int:
    """Try every multiset of coins by counting up from 0 coins (breadth-first)."""
    reachable = {0}
    for used in range(amount + 1):
        if amount in reachable:
            return used
        reachable = {r + c for r in reachable for c in coins if r + c <= amount}
        if not reachable:
            break
    return -1


def brute_knapsack(weights: list[int], values: list[int], capacity: int) -> int:
    """Try all 2^n subsets."""
    best = 0
    for mask in itertools.product([False, True], repeat=len(weights)):
        w = sum(wt for wt, take in zip(weights, mask) if take)
        if w <= capacity:
            best = max(best, sum(v for v, take in zip(values, mask) if take))
    return best


def brute_lcs(a: str, b: str) -> int:
    """Check subsequences of ``a`` from longest to shortest."""
    for size in range(len(a), -1, -1):
        for picks in itertools.combinations(range(len(a)), size):
            candidate = iter(b)
            if all(a[i] in candidate for i in picks):  # 'in' on an iterator consumes it
                return size
    return 0


@pytest.mark.parametrize("seed", range(40))
def test_coin_change_matches_brute_force(seed: int) -> None:
    rng = random.Random(seed)
    coins = merge_sort(rng.sample(range(1, 12), rng.randint(1, 4)))
    amount = rng.randint(0, 30)
    assert coin_change(coins, amount) == brute_coin_change(coins, amount)


@pytest.mark.parametrize("seed", range(40))
def test_knapsack_matches_brute_force(seed: int) -> None:
    rng = random.Random(seed)
    n = rng.randint(0, 8)
    weights = [rng.randint(1, 10) for _ in range(n)]
    values = [rng.randint(0, 20) for _ in range(n)]
    capacity = rng.randint(0, 25)
    assert knapsack(weights, values, capacity) == brute_knapsack(weights, values, capacity)


@pytest.mark.parametrize("seed", range(20))
def test_lcs_matches_brute_force(seed: int) -> None:
    rng = random.Random(seed)
    a = "".join(rng.choice("abc") for _ in range(rng.randint(0, 7)))
    b = "".join(rng.choice("abc") for _ in range(rng.randint(0, 7)))
    assert lcs(a, b) == brute_lcs(a, b)
