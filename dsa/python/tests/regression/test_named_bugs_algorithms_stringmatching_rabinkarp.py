"""Named regressions for Rabin-Karp.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.stringmatching.rabinkarp import rabin_karp_hash, rabin_karp_search

pytestmark = pytest.mark.regression


def test_rabin_karp_verifies_hash_hits() -> None:
    """Trusting the hash reports the impostor 'zzkxbm' (same hash as 'fclvln') as a match."""
    assert rabin_karp_hash("fclvln") == rabin_karp_hash("zzkxbm")
    assert rabin_karp_search("zzkxbm-fclvln-zzkxbm", "fclvln") == [7]


def test_rabin_karp_rolling_hash_stays_non_negative() -> None:
    """A negative modulo after removing a high character breaks every later window.

    High-code characters leaving the window make the subtraction go far below zero.
    """
    text = "~" * 20 + "ab" + "~" * 20 + "ab"
    assert rabin_karp_search(text, "~ab") == [19, 41]
