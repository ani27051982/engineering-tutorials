"""Unit tests for redis/datatypes: key naming and SCAN handling, no server needed.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "datatypes" / "datatypes.py")


class FakeScan:
    """SCAN may return a key twice while the server rehashes; scan_keys must not."""

    def __init__(self, keys):
        self.keys = keys
        self.patterns = []

    def scan_iter(self, match=None, count=None, **_):
        self.patterns.append(match)
        return iter(self.keys)

    def unlink(self, *keys):
        self.unlinked = keys
        return len(keys)


def test_keys_carry_the_lesson_prefix():
    assert lesson.key("user", 1) == "t:datatypes:user:1"
    assert lesson.key() == "t:datatypes:"


def test_scan_keys_removes_duplicates_and_sorts():
    fake = FakeScan(["t:datatypes:b", "t:datatypes:a", "t:datatypes:b"])
    assert lesson.scan_keys(fake, "t:datatypes:*") == ["t:datatypes:a", "t:datatypes:b"]


def test_reset_scans_only_its_own_prefix():
    fake = FakeScan(["t:datatypes:x"])
    assert lesson.reset(fake) == 1
    assert fake.patterns == ["t:datatypes:*"]
    assert fake.unlinked == ("t:datatypes:x",)
