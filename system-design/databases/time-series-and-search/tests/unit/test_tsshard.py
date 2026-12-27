"""Unit tests for sharding a TSDB: routing strategies, fan-out, limits, consistent hashing.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.hashing import jump_hash, mod_shard, stable_hash
from stores.tsdb import BLOCK_MS, Matcher, QueryLimitError, make_labels
from stores.tsshard import ShardedTSDB, imbalance, moved_fraction

pytestmark = pytest.mark.unit


def L(name, **kw):
    return make_labels({"__name__": name, **kw})


def fill(db, metrics=("a", "b", "c", "d"), pods=50, hours=1):
    for t in range(0, hours * 3_600_000, 60_000):
        for m in metrics:
            for p in range(pods):
                db.append(L(m, pod=f"p{p}"), t, 1.0)


def test_stable_hash_is_pinned_and_jump_hash_is_in_range():
    assert stable_hash("x") == stable_hash("x") != stable_hash("y")
    assert all(0 <= jump_hash(stable_hash(str(i)), 7) < 7 for i in range(500))
    assert jump_hash(12345, 1) == 0 and 0 <= mod_shard("doc-1", 5) < 5
    with pytest.raises(ValueError):
        jump_hash(1, 0)


def test_series_strategy_spreads_evenly_and_asks_every_shard():
    db = ShardedTSDB(4, "series")
    fill(db)
    assert imbalance(db.series_per_shard()) < 1.3
    assert db.shards_for_query([Matcher("__name__", "=", "a")], 0, 1) == [0, 1, 2, 3]
    out, cost = db.select([Matcher("__name__", "=", "a")], 0, 3_600_000)
    assert len(out) == 50 and cost.samples == 50 * 60


def test_metric_strategy_asks_one_shard_but_one_metric_is_one_hot_shard():
    db = ShardedTSDB(4, "metric")
    fill(db)
    assert len(db.shards_for_query([Matcher("__name__", "=", "a")], 0, 1)) == 1
    assert db.shards_for_query([Matcher("pod", "=", "p1")], 0, 1) == [0, 1, 2, 3]
    assert max(db.series_per_shard()) >= 50


def test_time_strategy_puts_all_current_writes_on_one_shard():
    db = ShardedTSDB(4, "time", time_span_ms=BLOCK_MS)
    fill(db, hours=1)
    assert sorted(db.appends)[:3] == [0, 0, 0]
    assert db.shards_for_query([], 0, BLOCK_MS - 1) == [0]
    assert db.shards_for_query([], 0, 3 * BLOCK_MS) == [0, 1, 2, 3]


def test_unknown_strategy_is_refused():
    with pytest.raises(ValueError):
        ShardedTSDB(2, "random")


def test_global_series_limit_is_split_over_shards():
    db = ShardedTSDB(4, "series", max_series_per_metric=100)
    for u in range(1_000):
        db.append(L("m", user=str(u)), 0, 1.0)
    assert 90 <= db.active_series <= 100


def test_query_limit_counts_series_across_shards_before_decoding():
    db = ShardedTSDB(4, "series", max_query_series=30)
    for u in range(40):
        db.append(L("m", user=str(u)), 0, 1.0)  # about 10 a shard: under the limit on each shard
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 1)
    assert db.queries == 0  # refused before any shard was read


def test_series_kept_on_several_shards_count_once_for_the_limit():
    """Sharding by time puts every series on every shard: 20 series are 20, not 80."""
    db = ShardedTSDB(4, "time", max_query_series=30)
    for w in range(4):
        for u in range(20):
            db.append(L("m", user=str(u)), w * BLOCK_MS, 1.0)
    assert len(db.select([Matcher("__name__", "=", "m")], 0, 4 * BLOCK_MS)[0]) == 20


def test_the_sample_limit_is_for_the_whole_query_not_for_each_shard():
    db = ShardedTSDB(4, "series", max_query_samples=100)
    for u in range(12):
        for i in range(20):
            db.append(L("m", user=str(u)), i * 1_000, 1.0)  # 240 samples, about 60 a shard
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 20_000)
    assert db.select([Matcher("user", "=~", "[0-4]")], 0, 20_000)[1].samples == 100


def test_jump_hash_moves_one_shard_in_n_and_mod_moves_most():
    keys = [f"series-{i}" for i in range(5_000)]
    assert moved_fraction(keys, 4, 5, "jump") == pytest.approx(1 / 5, abs=0.03)
    assert moved_fraction(keys, 4, 5, "mod") > 0.7
    assert moved_fraction(keys, 4, 4) == 0.0


def test_imbalance():
    assert imbalance([1, 1, 1, 1]) == 1.0 and imbalance([4, 0, 0, 0]) == 4.0 and imbalance([]) == 0.0
