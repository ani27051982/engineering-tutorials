"""Unit tests for SQL sharded by user id: routing, scatter-gather, two-phase commit, slow shards.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.clock import FakeClock
from sqlnosql.cost import NotFound, OutOfStock
from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.examples import dataset, fresh
from sqlnosql.sharded_sql import CoordinatorCrash, ShardBlocked, ShardedSql, ShardTimeout

pytestmark = pytest.mark.unit

NOW = DAYS * DAY_MS


def _sharded(n=4, clock=None, **kw):
    sh = ShardedSql(n, clock, **kw)
    sh.load(dataset())
    return sh


def test_every_row_is_on_exactly_one_shard():
    sh = _sharded(4)
    assert sum(sh.rows_per_shard().values()) == 1500


def test_order_history_matches_the_single_database():
    sh, single = _sharded(4), fresh("sql")
    for uid in ("u0000", "u0054", "u0200"):
        got, info = sh.order_history(uid)
        assert got == single.order_history(uid)[0]
        assert 1 <= info["shards_contacted"] <= 4


def test_top_sellers_scatter_gather_is_exact_with_partial_sums():
    sh, single = _sharded(16), fresh("sql")
    got, info = sh.top_sellers("books")
    assert got == single.top_sellers("books")[0]
    assert info["shards_contacted"] == 16 and info["round_trips"] == 32


def test_merging_each_shards_top_n_is_wrong():
    sh, single = _sharded(16), fresh("sql")
    wrong, _ = sh.top_sellers("books", merge="per_shard_top_n")
    assert wrong != single.top_sellers("books")[0]


def test_order_on_one_shard_commits_locally_and_across_shards_with_2pc():
    sh = _sharded(4)
    home = sh.user_shard("u0054")
    local = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) == home)
    remote = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) != home)
    assert sh.place_order("u0054", [(local, 1)], "o1", NOW)["two_phase"] is False
    out = sh.place_order("u0054", [(remote, 1)], "o2", NOW)
    assert out["two_phase"] is True and len(out["participants"]) == 2
    assert sh.has_order("u0054", "o1") and sh.has_order("u0054", "o2")


def test_failed_cross_shard_order_rolls_back_every_participant():
    sh = _sharded(4)
    before = sh.stock("p0000")
    with pytest.raises(OutOfStock):
        sh.place_order("u0054", [("p0000", 1), ("p0039", 99)], "o1", NOW)
    with pytest.raises(NotFound):
        sh.place_order("u9999", [("p0000", 1)], "o2", NOW)
    assert sh.stock("p0000") == before
    assert not sh.has_order("u0054", "o1")


def test_coordinator_crash_leaves_participants_in_doubt_until_recovery():
    sh = _sharded(4)
    home = sh.user_shard("u0054")
    remote = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) != home)
    with pytest.raises(CoordinatorCrash):
        sh.place_order("u0054", [(remote, 1)], "o1", NOW, crash_after_decision=True)
    assert len(sh.in_doubt) == 2
    with pytest.raises(ShardBlocked):
        sh.has_order("u0054", "o1")  # readers wait on the prepared transaction's locks
    with pytest.raises(ShardBlocked):
        sh.place_order("u0054", [(remote, 1)], "o2", NOW)
    assert set(sh.recover().values()) == {"commit"}
    assert sh.has_order("u0054", "o1") and not sh.in_doubt


def test_an_unexpected_error_leaves_no_shard_locked():
    sh = _sharded(4)
    before = sh.stock("p0058")
    sh.place_order("u0054", [("p0058", 1)], "dup", NOW)
    with pytest.raises(ValueError):
        sh.place_order("u0054", [("p0058", 1)], "dup", NOW)  # the id is taken
    sh.db[sh.user_shard("u0054")].execute("DELETE FROM order_lines WHERE order_id = 'dup'")
    sh.decisions.clear()  # even when the log no longer knows it, the primary key refuses the row
    with pytest.raises(ValueError):
        sh.place_order("u0054", [("p0058", 1)], "dup", NOW)
    for items in ([], [("p0058", -5)]):
        with pytest.raises(ValueError):
            sh.place_order("u0054", items, "bad", NOW)
    assert not any(db.in_transaction for db in sh.db.values())
    assert sh.stock("p0058") == before - 1
    assert sh.place_order("u0054", [("p0058", 1)], "next", NOW)["order_id"] == "next"


def test_a_reused_order_id_cannot_overwrite_the_logged_decision():
    sh = _sharded(4)
    home = sh.user_shard("u0054")
    remote = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) != home)
    with pytest.raises(CoordinatorCrash):
        sh.place_order("u0054", [(remote, 1)], "o1", NOW, crash_after_decision=True)
    free = next(u.user_id for u in dataset().users if sh.user_shard(u.user_id) not in sh.in_doubt)
    far = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) not in sh.in_doubt)
    with pytest.raises(ValueError):
        sh.place_order(free, [(far, 1)], "o1", NOW)
    assert set(sh.recover().values()) == {"commit"}


def test_reads_of_an_in_doubt_shard_are_blocked_or_partial():
    sh = _sharded(4)
    with pytest.raises(CoordinatorCrash):
        sh.place_order("u0054", [("p0000", 1), ("p0003", 1)], "t1", NOW, crash_after_decision=True)
    with pytest.raises(ShardBlocked):
        sh.top_sellers("books")
    with pytest.raises(ShardBlocked):
        sh.order_history("u0054")
    _, info = sh.top_sellers("books", partial_ok=True)
    assert info["partial"] and set(info["missing_shards"]) == set(sh.in_doubt)
    sh.recover()
    assert not sh.top_sellers("books", partial_ok=True)[1]["partial"]


def test_recovery_presumes_abort_without_a_logged_decision():
    sh = _sharded(4)
    home = sh.user_shard("u0054")
    sh.db[home].execute("BEGIN IMMEDIATE")
    sh.in_doubt[home] = "never-decided"
    assert sh.recover() == {home: "abort"}


def test_slow_shard_times_out_retries_and_opens_the_breaker():
    clock = FakeClock(0)
    sh = _sharded(4, clock)
    slow = sh.names[1]
    sh.slow_until[slow] = 1e12
    with pytest.raises(ShardTimeout):
        sh.top_sellers("books")
    assert sh.stats["timeouts"] == 3 and sh.stats["retries"] == 2
    got, info = sh.top_sellers("books", partial_ok=True)
    assert info["partial"] and info["missing_shards"] == [slow] and sh.stats["fast_failures"] >= 1
    clock.advance(2_000)  # breaker closes after breaker_ms, the shard is tried again
    sh.slow_until[slow] = 0
    assert not sh.top_sellers("books")[1]["partial"]


def test_a_short_pause_is_hidden_by_retries():
    clock = FakeClock(0)
    sh = _sharded(4, clock)
    sh.slow_until[sh.names[2]] = 60.0
    got, info = sh.top_sellers("books")
    assert not info["partial"] and got == fresh("sql").top_sellers("books")[0]
    assert sh.stats["retries"] >= 1
