"""Unit tests for redis/ratelimiting: window keys and the Lua sources, no server needed.

Author: Animesh Kumar Dubey
"""

import re

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "ratelimiting" / "ratelimiting.py")


def test_window_key_changes_exactly_at_the_boundary():
    assert lesson.window_key("u", 10, 1009.999) == "t:ratelimiting:fw:u:100"
    assert lesson.window_key("u", 10, 1010.0) == "t:ratelimiting:fw:u:101"


@pytest.mark.parametrize("script", ["SLIDING_LOG_LUA", "TOKEN_BUCKET_LUA", "RELEASE_LUA", "ACQUIRE_FENCED_LUA", "EXTEND_LUA"])
def test_scripts_only_touch_declared_keys(script):
    """Cluster safety: every key a script touches comes from KEYS, never a literal name."""
    text = getattr(lesson, script)
    calls = re.findall(r"redis\.call\('(\w+)', ([^,)]+)", text)
    assert calls, "no redis.call found"
    assert all(target.startswith("KEYS[") for _, target in calls)


def test_token_bucket_returns_tokens_as_a_string():
    """Lua numbers are truncated to integers in replies; tostring keeps 1.5 as '1.5'."""
    assert "tostring(tokens)" in lesson.TOKEN_BUCKET_LUA


def test_release_compares_before_deleting():
    text = lesson.RELEASE_LUA
    assert text.index("GET") < text.index("DEL")
    assert "ARGV[1]" in text
