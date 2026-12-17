"""Named regressions for Huffman coding.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.huffmancoding import huffman_codes

pytestmark = pytest.mark.regression


def test_huffman_heap_breaks_frequency_ties_by_creation_number() -> None:
    """Leaf c (creation 2) ties with the merged (a, b) node (creation 3) at frequency 2.

    The lower creation number pops first, so c is the left child '0'. A heap ordered by
    frequency only leaves that choice to the heap library, which differs per language.
    """
    assert huffman_codes([("a", 1), ("b", 1), ("c", 2)]) == [("a", "10"), ("b", "11"), ("c", "0")]


def test_huffman_first_popped_is_the_left_zero_branch() -> None:
    """Swapping left/right gives a = '0', b = '1' here."""
    assert huffman_codes([("a", 3), ("b", 1)]) == [("a", "1"), ("b", "0")]


def test_huffman_single_symbol_gets_a_one_bit_code() -> None:
    """A lone leaf at the root would get the empty code ''."""
    assert huffman_codes([("x", 7)]) == [("x", "0")]
