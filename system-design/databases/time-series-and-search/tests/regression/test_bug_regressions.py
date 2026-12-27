"""Named regressions: each test guards against one bug that is easy to reintroduce.

The test name says which bug. Read the docstring before "fixing" a failure.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from stores import gorilla
from stores.analysis import analyze
from stores.clock import FakeClock
from stores.examples import distributed_search
from stores.hashing import jump_hash, stable_hash
from stores.rollup import HOUR_MS, MINUTE_MS, Rollups
from stores.searchcluster import LatencyModel, SearchCluster
from stores.segments import ShardIndex
from stores.service import Config, StoresService
from stores.tsdb import TSDB, Matcher, QueryCost, QueryLimitError, make_labels
from stores.tsquery import Engine, QueryError
from stores.tsshard import ShardedTSDB

pytestmark = pytest.mark.regression

QUIET = replace(LatencyModel(), gc_pause_prob=0.0)


@pytest.fixture(scope="module")
def dist():
    return distributed_search()


def test_local_idf_on_skewed_shards_reorders_results_and_dfs_fixes_it(dist):
    """Bug: each shard scored with its own document frequencies. Tenant routing put 400 'kafka'
    documents on one shard, where 'kafka' is common (low IDF), so a 'kafka' mention on a quiet shard
    outscored the documents that are really about kafka. dfs_query_then_fetch (global statistics)
    gives exactly the single-shard ranking."""
    modes = {m["mode"]: m for m in dist["idf_skew"]["modes"]}
    assert modes["query_then_fetch"]["overlap_with_reference"] < 5
    assert modes["dfs_query_then_fetch"]["same_as_single_shard"]


def test_asking_each_shard_for_fewer_than_k_hits_loses_results(dist):
    """Bug: a "fan-out optimisation" asked each of 8 shards for k / 4 hits. When the best hits cluster
    on one shard, the merged top k is wrong. Each shard must return k (from + size, really)."""
    rows = {r["per_shard_k"]: r for r in dist["topk_merge"]["rows"]}
    assert not rows[2]["correct_top10"] and rows[10]["correct_top10"]


def test_hashes_must_not_use_pythons_randomised_hash():
    """Bug: routing used hash(), which is salted per process (PYTHONHASHSEED). Every restart put
    series and documents on other shards: queries missed data and the goldens changed every run.
    BLAKE2b with a fixed key is stable; these values are pinned."""
    assert stable_hash("kafka") == 6589155386200904810
    assert jump_hash(stable_hash('up{job="api"}'), 4) == 3
    cl = SearchCluster(FakeClock(0), 8, 0, None)
    assert cl.route("doc-1") == 7 and cl.route("doc-1", "tenant-a") == 5


def test_rolling_up_samples_as_they_arrive_misses_late_samples():
    """Bug: rollup rows were written as samples arrived. A sample accepted late (inside the
    out-of-order window) arrived after its minute had been rolled up, so the 1m and 1h rows
    disagreed with the raw data for good. Rollups are written when the block is cut, after the
    window has closed."""
    labels = make_labels({"__name__": "g"})
    rollups = Rollups((MINUTE_MS,))
    db = TSDB(ooo_window_ms=10 * MINUTE_MS, rollups=rollups)
    for i in range(105):
        if i != 100:
            db.append(labels, i * MINUTE_MS, 1.0)
    assert rollups.row_count(MINUTE_MS) == 0  # nothing rolled up while the window is open
    assert db.append(labels, 100 * MINUTE_MS, 50.0) == "out_of_order"  # 4 minutes late
    for i in range(105, 200):
        db.append(labels, i * MINUTE_MS, 1.0)
    db.compact()
    row = dict(rollups.select(MINUTE_MS, [Matcher("__name__", "=", "g")], 0, 10**9)[0][1])[100 * MINUTE_MS]
    assert row[0] == 1 and row[3] == 50.0


def test_rate_over_rollups_must_use_the_reset_adjusted_counter():
    """Bug: rate() over rollups used the 'last' column. A counter reset inside the range made the
    rate negative (or tiny). The rollup keeps a reset-adjusted running total for this."""
    labels = make_labels({"__name__": "c"})
    raw, rollups = TSDB(), Rollups((MINUTE_MS,))
    samples = [(i * 10_000, float(i * 7 if i < 300 else (i - 300) * 7)) for i in range(720)]
    for t, v in samples:
        raw.append(labels, t, v)
    rollups.add(labels, samples)
    at = 60 * MINUTE_MS - 1
    raw_rate = Engine(raw.select).instant("rate(c[30m])", at)[0][0][1]
    rolled = Engine(lambda m, s, e: (rollups.select(MINUTE_MS, m, s, e), QueryCost()), tier=MINUTE_MS)
    assert raw_rate > 0 and rolled.instant("rate(c[30m])", at)[0][0][1] == pytest.approx(raw_rate, rel=0.01)


def test_a_percentile_is_refused_on_rollups_not_averaged():
    """Bug: quantile_over_time over the 1h tier averaged the per-minute rows' values. The average of
    minute p99s is not the hour's p99 (it hides the spike). Percentiles do not roll up: refuse."""
    rollups = Rollups((HOUR_MS,))
    rollups.add(make_labels({"__name__": "lat"}), [(i * MINUTE_MS, float(i)) for i in range(120)])
    e = Engine(lambda m, s, en: (rollups.select(HOUR_MS, m, s, en), QueryCost()), tier=HOUR_MS)
    with pytest.raises(QueryError, match="roll up"):
        e.instant("quantile_over_time(0.99, lat[2h])", 2 * HOUR_MS - 1)


def test_recent_range_query_must_not_read_an_empty_rollup_tier():
    """Bug: a 1 h range at a 5 min step picked the 1m tier (the step allows it), but rollups exist
    only for cut blocks, so the newest hours came back empty. While raw data still holds the start,
    a range that reaches past the rolled-up data is answered from raw."""
    t0 = 10**12
    svc = StoresService(FakeClock(t0 + HOUR_MS), Config())
    svc.write([{"labels": {"__name__": "g"}, "samples": [[t0 + i * 10_000, 1.0] for i in range(361)]}])
    out = svc.query("max_over_time(g[5m])", start=t0 + 300_000, end=t0 + 3_600_000, step=300_000)
    assert out["tier"] == "raw" and len(out["data"]["result"][0]["values"]) == 12


def test_a_new_series_must_not_start_far_behind_the_head():
    """Bug: the out-of-order check only compared a sample with its own series' newest sample. A
    brand-new series has none, so a 90-minute-old first sample was accepted into a window that
    was about to be (or had been) cut, and silently missed the block and the rollups."""
    db = TSDB(ooo_window_ms=0)
    newest = 3 * HOUR_MS + 54 * MINUTE_MS  # the window from 2:00 to 4:00 is open, so only this check can refuse
    db.append(make_labels({"__name__": "m", "a": "1"}), newest, 1.0)
    assert db.append(make_labels({"__name__": "m", "a": "2"}), newest - 90 * MINUTE_MS, 1.0) == "out_of_bounds"


def test_query_limit_is_checked_before_any_chunk_is_decoded(monkeypatch):
    """Bug: the series limit was checked after every shard had selected and decoded its chunks, so
    the query the limit exists to stop (a dashboard over an exploded metric) still burned the CPU
    and memory. The index is consulted first."""
    db = ShardedTSDB(4, "series", max_query_series=10)
    for u in range(50):
        for i in range(30):
            db.append(make_labels({"__name__": "m", "u": str(u)}), i * 10_000, 1.0)
    decoded = []
    real = gorilla.XORChunk.samples
    monkeypatch.setattr(gorilla.XORChunk, "samples", lambda self: decoded.append(1) or real(self))
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 10**9)
    assert decoded == []


def test_query_limit_counts_series_that_live_only_in_blocks(monkeypatch):
    """Bug: only the head's index was counted. Users that stopped sending live in blocks after a cut,
    which is where an exploded metric ends up, and there every chunk was decoded before the refusal."""
    db = ShardedTSDB(4, "series", max_query_series=10)
    for u in range(50):
        db.append(make_labels({"__name__": "m", "u": str(u)}), 0, 1.0)
    for u in range(20):  # keeps every shard's time moving
        db.append(make_labels({"__name__": "other", "u": str(u)}), 4 * HOUR_MS, 1.0)
    assert db.compact() == 4 and db.active_series == 20
    decoded = []
    real = gorilla.XORChunk.samples
    monkeypatch.setattr(gorilla.XORChunk, "samples", lambda self: decoded.append(1) or real(self))
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, HOUR_MS)
    assert decoded == []


def test_refused_series_must_not_fill_the_routers_memory():
    """Bug: the router remembered the shard of every label set it was ever offered. The series limit kept
    the head small, and the explosion it refused still filled the memory, unseen by every gauge."""
    db = ShardedTSDB(4, "series", max_series_per_metric=40)
    for u in range(5_000):
        db.append(make_labels({"__name__": "m", "u": str(u)}), 0, 1.0)
    assert len(db._routes) == db.active_series <= 40
    for u in range(20):
        db.append(make_labels({"__name__": "other", "u": str(u)}), 4 * HOUR_MS, 1.0)
    db.compact()  # the 40 series have no samples left in the head
    assert len(db._routes) == db.active_series == 20


def test_replica_without_a_version_guard_keeps_a_reordered_old_write():
    """Bug: the replica applied operations in arrival order. Two quick updates (v2, v3) that
    arrived as v3, v2 left the replica on v2 for good while the primary said v3. Replica writes
    carry the primary's version (external versioning) and an older one is ignored."""
    rep = ShardIndex("r", FakeClock(0), None)
    assert rep.index("d", {"body": "v3"}, 3, "external")[0] == "created"
    assert rep.index("d", {"body": "v2"}, 2, "external")[0] == "stale"
    assert rep.get("d") == (3, {"body": "v3"})


def test_wait_for_must_wait_for_the_last_copy_to_refresh():
    """Bug: refresh=wait_for returned after the primary's refresh. The replica refreshes on its own
    schedule (staggered here), so a search routed to it right after still missed the document.
    wait_for returns when every in-sync copy has refreshed."""
    clock = FakeClock(0)
    cl = SearchCluster(clock, 1, 1, 1_000, latency=QUIET)  # primary at 1000, 2000..; replica at 500, 1500..
    clock.advance(600)
    cl.tick()  # the replica refreshes at 500 (run now); its next refresh is at 1500
    cl.index("d", {"body": "kafka"}, refresh="wait_for")
    assert clock.now_ms() == 1_500
    assert all(cl.search("kafka").total == 1 for _ in range(4))


def test_async_translog_loses_acknowledged_writes_on_a_crash():
    """Not a bug but a setting that was turned on "for speed": with async durability the
    translog is fsynced every 5 s, so a crash loses up to 5 s of acknowledged writes. The default
    must stay request durability (fsync before acknowledging)."""
    assert Config().translog_durability == "request"
    clock = FakeClock(0)
    s = ShardIndex("s", clock, None, translog_durability="async", sync_interval_ms=5_000)
    for i in range(10):
        s.index(f"d{i}", {"body": "x"})
    assert s.crash_and_recover() == {"replayed": 0, "lost": 10}


def test_deleted_documents_still_count_in_idf_until_a_merge():
    """Expected Lucene behaviour that surprises people (and was once "fixed" by subtracting deletes
    from df, which made scores depend on merge timing in another way): a delete is a tombstone,
    the term statistics include it until the segment is merged."""
    s = ShardIndex("s", FakeClock(0), None)
    for i in range(10):
        s.index(f"d{i}", {"body": "kafka" if i < 6 else "other"})
    s.refresh()
    for i in range(3):
        s.delete(f"d{i}")
    s.refresh()
    assert s.term_stats(analyze("kafka")).df["kafka"] == 6
    s.force_merge()
    assert s.term_stats(analyze("kafka")).df["kafka"] == 3
