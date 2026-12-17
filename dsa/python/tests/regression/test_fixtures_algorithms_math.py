"""Regression: algorithms/math.json (gcd/lcm, sieve, fast power, modular inverse).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.math.fastpower import fast_power
from algorithms.math.gcdlcm import gcd, lcm
from algorithms.math.modularinverse import mod_inverse
from algorithms.math.sieve import sieve
from tests.support import assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

MATH = load_fixture("algorithms/math.json")


def test_every_key_is_replayed() -> None:
    assert set(MATH) == {"gcd_lcm", "sieve", "fast_power", "mod_inverse"}


@pytest.mark.parametrize("case", MATH["gcd_lcm"], ids=case_id)
def test_gcd_lcm(case: dict[str, Any]) -> None:
    assert_same(gcd(case["a"], case["b"]), case["gcd"], f"gcd({case['a']}, {case['b']})")
    assert_same(lcm(case["a"], case["b"]), case["lcm"], f"lcm({case['a']}, {case['b']})")


@pytest.mark.parametrize("case", MATH["sieve"], ids=case_id)
def test_sieve(case: dict[str, Any]) -> None:
    assert_same(sieve(case["n"]), case["expected"], f"sieve({case['n']})")


@pytest.mark.parametrize("case", MATH["fast_power"], ids=case_id)
def test_fast_power(case: dict[str, Any]) -> None:
    expect(lambda: fast_power(case["base"], case["exp"], case["mod"]), case["expected"], case_id(case))


@pytest.mark.parametrize("case", MATH["mod_inverse"], ids=case_id)
def test_mod_inverse(case: dict[str, Any]) -> None:
    expect(lambda: mod_inverse(case["a"], case["m"]), case["expected"], f"{case['a']} mod {case['m']}")
