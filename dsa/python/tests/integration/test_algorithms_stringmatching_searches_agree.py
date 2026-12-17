"""Integration: naive, KMP, Rabin-Karp and Z search return identical matches on seeded random strings.

Small alphabets make long, overlapping and repeated matches common, which is where the
clever algorithms' fall-back logic is exercised.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.stringmatching.kmp import kmp_search
from algorithms.stringmatching.naive import naive_search
from algorithms.stringmatching.rabinkarp import rabin_karp_search
from algorithms.stringmatching.zalgorithm import z_search

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(30))
def test_all_searches_agree(seed: int) -> None:
    rng = random.Random(seed)
    alphabet = rng.choice(["ab", "abc", "a$#", "ACGT"])
    for _ in range(20):
        text = "".join(rng.choice(alphabet) for _ in range(rng.randint(0, 60)))
        pattern = "".join(rng.choice(alphabet) for _ in range(rng.randint(1, 6)))
        expected = naive_search(text, pattern)
        assert kmp_search(text, pattern) == expected, (text, pattern)
        assert rabin_karp_search(text, pattern) == expected, (text, pattern)
        assert z_search(text, pattern) == expected, (text, pattern)
        assert expected == [i for i in range(len(text)) if text.startswith(pattern, i)]


@pytest.mark.parametrize("seed", range(10))
def test_pattern_cut_from_the_text_is_always_found(seed: int) -> None:
    rng = random.Random(1000 + seed)
    text = "".join(rng.choice("abc") for _ in range(200))
    start = rng.randint(0, 190)
    pattern = text[start:start + rng.randint(1, 10)]
    for search in (naive_search, kmp_search, rabin_karp_search, z_search):
        assert start in search(text, pattern)
