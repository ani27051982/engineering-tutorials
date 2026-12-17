"""Unit tests for redis/transactions: script ids, reply formatting, library text.

Author: Animesh Kumar Dubey
"""

import hashlib

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "transactions" / "transactions.py")


def test_sha1_is_what_evalsha_expects():
    assert lesson.sha1("return 1") == hashlib.sha1(b"return 1").hexdigest()
    assert lesson.sha1("return 1") == "e0e1f9fabfc9d4800c877a703b823ac0578ff8db"


def test_show_formats_like_redis_cli():
    assert lesson.show(None) == "(nil)"
    assert lesson.show(redis.ResponseError("boom")) == "(error) boom"
    assert lesson.show([1, None, "QUEUED"]) == "[1, (nil), QUEUED]"


def test_as_dict_handles_resp2_flat_lists_and_dicts():
    assert lesson.as_dict(["a", 1, "b", 2]) == {"a": 1, "b": 2}
    assert lesson.as_dict({"a": 1}) == {"a": 1}


def test_function_library_names_are_prefixed():
    text = lesson.FUNCTIONS
    assert text.startswith("#!lua name=t_transactions\n")
    assert "'t_transactions_reserve'" in text and "'t_transactions_stock'" in text
    assert "no-writes" in text
