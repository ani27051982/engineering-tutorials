"""Unit tests for the stable hash every router relies on.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import stable_hash
from sharding.hashing import HASH_SPACE, key_bytes

pytestmark = pytest.mark.unit


def test_same_key_same_hash_and_in_range():
    assert stable_hash("user:1") == stable_hash("user:1")
    assert 0 <= stable_hash("user:1") < HASH_SPACE


def test_int_and_str_keys_are_different_keys():
    assert key_bytes(1) != key_bytes("1")
    assert stable_hash(1) != stable_hash("1")


@pytest.mark.parametrize("bad", [True, 1.5, None, b"x"])
def test_unsupported_key_types_are_rejected(bad):
    with pytest.raises(TypeError):
        stable_hash(bad)
