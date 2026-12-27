"""Integration tests for redis/leaderboards against the real server: ranks, ties and windows on a real sorted set.

Author: Animesh Kumar Dubey
"""

import os

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "leaderboards" / "leaderboards.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


@pytest.fixture
def board(r):
    b = lesson.key("b")
    for player, pts in [("a", 10), ("b", 30), ("c", 20), ("d", 30), ("e", 5)]:
        lesson.add_score(r, b, player, pts)
    return b


def test_zincrby_accumulates(r, board):
    assert lesson.add_score(r, board, "a", 15) == 25.0


def test_top_is_descending(r, board):
    assert lesson.top(r, board, 3) == [("d", 30.0), ("b", 30.0), ("c", 20.0)]


def test_top_zero_is_empty_not_everybody(r, board):
    """ZRANGE 0 -1 means the whole board, so n = 0 must not reach the server."""
    assert lesson.top(r, board, 0) == []


def test_rank_is_one_based(r, board):
    assert lesson.rank_of(r, board, "d") == 1
    assert lesson.rank_of(r, board, "e") == 5
    assert lesson.rank_of(r, board, "zz") is None


def test_competition_rank_shares_ties(r, board):
    assert [lesson.competition_rank(r, board, p) for p in "dbcae"] == [1, 1, 3, 4, 5]
    assert lesson.competition_rank(r, board, "zz") is None


def test_around(r, board):
    assert lesson.around(r, board, "c", 1) == [(2, "b", 30.0), (3, "c", 20.0), (4, "a", 10.0)]
    assert [n for _, n, _ in lesson.around(r, board, "e", 2)] == ["c", "a", "e"]
    assert lesson.around(r, board, "zz", 1) == []


def test_tie_break_score_orders_by_time_in_redis(r):
    b = lesson.key("fair")
    r.zadd(b, {"late": lesson.tie_break_score(50, 200), "early": lesson.tie_break_score(50, 100)})
    assert [n for n, _ in lesson.top(r, b, 2)] == ["early", "late"]


def test_union_sum_max_and_weights(r):
    d1, d2 = lesson.key("d1"), lesson.key("d2")
    r.zadd(d1, {"a": 10, "b": 5})
    r.zadd(d2, {"a": 1, "c": 7})
    assert lesson.combine_boards(r, lesson.key("sum"), [d1, d2], ttl=60) == 3
    assert dict(lesson.top(r, lesson.key("sum"), 10)) == {"a": 11.0, "b": 5.0, "c": 7.0}
    assert 0 < r.ttl(lesson.key("sum")) <= 60
    lesson.combine_boards(r, lesson.key("max"), [d1, d2], aggregate="MAX")
    assert r.zscore(lesson.key("max"), "a") == 10.0
    lesson.combine_boards(r, lesson.key("w"), [d1, d2], weights=[0.5, 2])
    assert r.zscore(lesson.key("w"), "a") == 7.0
