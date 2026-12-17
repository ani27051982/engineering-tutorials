"""Regression: algorithms/stringmatching.json (four searches, prefix function, hash, Z-array, Manacher).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from algorithms.stringmatching.kmp import kmp_search, prefix_function
from algorithms.stringmatching.manacher import manacher
from algorithms.stringmatching.naive import naive_search
from algorithms.stringmatching.rabinkarp import rabin_karp_hash, rabin_karp_search
from algorithms.stringmatching.zalgorithm import z_array, z_search
from tests.support import assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

SM = load_fixture("algorithms/stringmatching.json")

#: Every search algorithm must pass every case of the shared ``search`` key.
SEARCHES: dict[str, Callable[[str, str], list[int]]] = {
    "naive": naive_search,
    "kmp": kmp_search,
    "rabinkarp": rabin_karp_search,
    "zalgorithm": z_search,
}


def test_every_key_is_replayed() -> None:
    assert set(SM) == {"search", "prefix_function", "rabin_karp_hash", "z_array", "manacher"}


@pytest.mark.parametrize("algorithm", SEARCHES)
@pytest.mark.parametrize("case", SM["search"], ids=case_id)
def test_search(case: dict[str, Any], algorithm: str) -> None:
    search = SEARCHES[algorithm]
    expect(lambda: search(case["text"], case["pattern"]), case["expected"], f"{algorithm}: {case['name']}")


@pytest.mark.parametrize("case", SM["prefix_function"], ids=case_id)
def test_prefix_function(case: dict[str, Any]) -> None:
    assert_same(prefix_function(case["pattern"]), case["expected"], repr(case["pattern"]))


@pytest.mark.parametrize("case", SM["rabin_karp_hash"], ids=case_id)
def test_rabin_karp_hash(case: dict[str, Any]) -> None:
    assert_same(rabin_karp_hash(case["text"]), case["expected"], repr(case["text"]))


@pytest.mark.parametrize("case", SM["z_array"], ids=case_id)
def test_z_array(case: dict[str, Any]) -> None:
    assert_same(z_array(case["text"]), case["expected"], repr(case["text"]))


@pytest.mark.parametrize("case", SM["manacher"], ids=case_id)
def test_manacher(case: dict[str, Any]) -> None:
    assert_same(manacher(case["text"]), case["expected"], repr(case["text"]))
