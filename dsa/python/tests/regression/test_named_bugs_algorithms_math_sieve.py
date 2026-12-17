"""Named regressions for the sieve of Eratosthenes.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.sieve import sieve

pytestmark = pytest.mark.regression


def test_sieve_includes_n_itself() -> None:
    """A table of n entries (bound < n) never reports n even when it is prime."""
    assert sieve(97)[-1] == 97


def test_sieve_of_negative_n_is_empty_not_an_allocation_error() -> None:
    """Allocating [True] * (n + 1) before the n < 2 check fails or misbehaves for negative n."""
    assert sieve(-5) == []
