"""Integration tests for redis/transactions against the real server: MULTI/EXEC, WATCH, scripts and functions.

Author: Animesh Kumar Dubey
"""

import os

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "transactions" / "transactions.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


def test_multi_exec_returns_all_replies(r):
    assert lesson.multi_exec(r, lesson.key("c")) == [1, 11, "11"]


def test_exec_after_conflict_is_nil(r):
    k = lesson.key("w")
    r.set(k, "x")
    log = lesson.exec_after_conflict(r, k, redis.Redis(connection_pool=r.connection_pool))
    assert log == ["WATCH -> OK", "MULTI -> OK", "SET -> QUEUED", "EXEC -> (nil)"]
    assert r.get(k) == "changed by someone else"


def test_transfer_retries_once_on_conflict(r):
    a, b = lesson.key("a"), lesson.key("b")
    r.mset({a: 100, b: 0})
    calls = []

    def interfere(attempt):
        calls.append(attempt)
        if attempt == 1:
            r.incrby(a, 1)

    assert lesson.transfer(r, a, b, 10, interfere=interfere) == 2
    assert calls == [1, 2]
    assert (r.get(a), r.get(b)) == ("91", "10")


def test_transfer_gives_up_under_constant_conflict(r):
    a, b = lesson.key("a"), lesson.key("b")
    r.mset({a: 100, b: 0})
    with pytest.raises(RuntimeError, match="gave up"):
        lesson.transfer(r, a, b, 10, interfere=lambda _: r.incr(a), max_attempts=3)
    assert r.get(b) == "0"


def test_insufficient_funds(r):
    r.set(lesson.key("a"), 5)
    with pytest.raises(ValueError, match="insufficient"):
        lesson.transfer(r, lesson.key("a"), lesson.key("b"), 10)


@pytest.mark.parametrize("amount", [0, -50])
def test_transfer_refuses_an_amount_that_is_not_positive(r, amount):
    """-50 is below every balance: it would pass the check and move money the other way."""
    a, b = lesson.key("a"), lesson.key("b")
    r.mset({a: 10, b: 100})
    with pytest.raises(ValueError):
        lesson.transfer(r, a, b, amount)
    assert r.mget(a, b) == ["10", "100"]


def test_transfer_to_a_key_that_is_not_a_number_takes_no_money(r):
    """EXEC has no rollback: the DECRBY would stay although the INCRBY behind it failed."""
    a, b = lesson.key("a"), lesson.key("b")
    r.mset({a: 100, b: "closed"})
    with pytest.raises(ValueError):
        lesson.transfer(r, a, b, 30)
    assert r.mget(a, b) == ["100", "closed"]


def test_reserve_refuses_a_negative_quantity(r):
    """DECRBY by -5 would add stock."""
    stock = lesson.key("stock")
    r.set(stock, 5)
    lesson.load_functions(r)
    for call in (lambda: lesson.reserve(r, stock, -5), lambda: r.fcall(f"{lesson.LIBRARY}_reserve", 1, stock, -5)):
        with pytest.raises(redis.ResponseError, match="quantity"):
            call()
    assert r.get(stock) == "5"


def test_runtime_error_does_not_roll_back(r):
    res = lesson.runtime_error_in_multi(r, lesson.key("t"), lesson.key("x"), lesson.key("y"))
    assert res[0] is True and isinstance(res[1], redis.ResponseError) and res[2] is True
    assert (r.get(lesson.key("x")), r.get(lesson.key("y"))) == ("1", "2")


def test_queue_error_aborts_everything(r):
    log = lesson.queue_error_aborts(r, lesson.key("x"))
    assert log[-1].startswith("EXEC -> (error) Transaction discarded")
    assert r.exists(lesson.key("x")) == 0


def test_reserve_script(r):
    s = lesson.key("stock")
    r.set(s, 3)
    assert [lesson.reserve(r, s, 2), lesson.reserve(r, s, 2), lesson.reserve(r, s, 1)] == [1, -1, 0]


def test_evalsha_and_noscript(r):
    sha = r.script_load(lesson.RESERVE_LUA)
    assert sha == lesson.sha1(lesson.RESERVE_LUA)
    r.set(lesson.key("stock"), 1)
    assert r.evalsha(sha, 1, lesson.key("stock"), 1) == 0
    with pytest.raises(redis.exceptions.NoScriptError):
        r.evalsha(lesson.sha1("-- t:transactions: test only\nreturn 2"), 0)


def test_script_error_keeps_earlier_writes(r):
    r.set(lesson.key("text"), "abc")
    with pytest.raises(redis.ResponseError):
        r.eval(lesson.PARTIAL_LUA, 2, lesson.key("p"), lesson.key("text"))
    assert r.get(lesson.key("p")) == "written before the error"


def test_functions(r):
    assert lesson.load_functions(r) == lesson.LIBRARY
    assert lesson.load_functions(r) == lesson.LIBRARY  # REPLACE makes it re-runnable
    s = lesson.key("stock")
    r.set(s, 2)
    assert r.fcall(f"{lesson.LIBRARY}_reserve", 1, s, 2) == 0
    assert r.fcall_ro(f"{lesson.LIBRARY}_stock", 1, s) == 0
    with pytest.raises(redis.ResponseError):
        r.fcall_ro(f"{lesson.LIBRARY}_reserve", 1, s, 1)  # not flagged no-writes
    lesson.reset(r)
    assert r.function_list(library=lesson.LIBRARY) == []
