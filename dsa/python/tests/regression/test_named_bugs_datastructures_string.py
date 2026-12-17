"""Named regressions for the string builder and the string functions.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.string import StringBuilder, reverse_words, rle_decode, rle_encode

pytestmark = pytest.mark.regression


def test_string_builder_insert_triggers_growth() -> None:
    """Growth must be checked on insert too, not only on append."""
    sb = StringBuilder()
    sb.append("a" * 16)
    assert sb.capacity() == 16
    sb.insert(8, "XYZ")
    assert sb.capacity() == 32 and sb.length() == 19
    assert sb.to_string() == "a" * 8 + "XYZ" + "a" * 8
    sb.insert(0, "b" * 100)  # needs several doublings at once: 32 -> 64 -> 128
    assert sb.capacity() == 128


def test_rle_encode_writes_count_one() -> None:
    """Every run gets its count, 1 included: "abc" is "1a1b1c", not "abc"."""
    assert rle_encode("abc") == "1a1b1c"
    assert rle_encode("aaabcc") == "3a1b2c"


def test_rle_decode_multi_digit_counts() -> None:
    """A count is every digit before the character: "12a" is twelve a's, not "1" then "2a"."""
    assert rle_decode("12a") == "a" * 12
    assert rle_decode("10x1y") == "x" * 10 + "y"
    assert rle_decode(rle_encode("z" * 123)) == "z" * 123


def test_reverse_words_collapses_multiple_spaces() -> None:
    """``split(" ")`` keeps empty words between repeated spaces; they must be dropped."""
    assert reverse_words("  hello   world  ") == "world hello"
    assert reverse_words("   ") == ""
