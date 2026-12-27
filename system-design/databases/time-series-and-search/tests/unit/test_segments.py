"""Unit tests for one search shard copy: NRT refresh, segments, merges, tombstones, versions, translog, BM25.

Author: Animesh Kumar Dubey
"""

import math

import pytest

from stores.analysis import analyze
from stores.clock import FakeClock
from stores.segments import B, K1, ShardIndex, TermStats

pytestmark = pytest.mark.unit


def doc(body, title=""):
    return {"title": title, "body": body}


def ids(hits):
    return [d for _, d, _ in hits.top]


def shard(refresh=1_000, **kw):
    clock = FakeClock(0)
    return ShardIndex("s0", clock, refresh, **kw), clock


def test_a_write_is_searchable_only_after_the_refresh_but_get_is_real_time():
    s, clock = shard(1_000)
    clock.advance(300)
    s.index("d1", doc("kafka partition"))
    assert s.get("d1")[0] == 1 and ids(s.search(["kafka"])) == []
    clock.advance(699)
    assert not s.tick() and ids(s.search(["kafka"])) == []
    clock.advance(1)
    assert s.tick() and ids(s.search(["kafka"])) == ["d1"]


def test_refresh_disabled_means_never_searchable_until_asked():
    s, clock = shard(None)
    s.index("d1", doc("kafka"))
    clock.advance(10**9)
    assert not s.tick() and s.search(["kafka"]).total == 0
    s.refresh()
    assert s.search(["kafka"]).total == 1


def test_each_refresh_writes_one_immutable_segment_and_merges_ten_of_a_tier():
    s, clock = shard(1_000, merge_factor=10)
    for i in range(10):
        s.index(f"d{i}", doc("kafka"))
        clock.advance(1_000)
        s.tick()
    # 10 one-document segments are one tier: merged into one
    assert len(s.segments) == 1 and s.stats.merges == 1 and s.stats.segments_created == 10
    assert s.doc_count == 10 and s.search(["kafka"]).total == 10


@pytest.mark.parametrize("docs,tier", [(1, 0), (9, 0), (10, 1), (99, 1), (100, 2), (999, 2), (1_000, 3), (1_001, 3)])
def test_a_size_tier_starts_at_every_power_of_ten(docs, tier):
    """int(math.log(1000, 10)) is 2: segments of exactly 1,000 documents were merged again too early."""
    s, _ = shard(None)
    for i in range(docs):
        s.index(f"d{i}", doc("x"))
    assert s._tier(s.refresh()) == tier


def test_an_update_writes_a_new_copy_and_tombstones_the_old_one():
    s, _ = shard()
    s.index("d1", doc("kafka"))
    s.refresh()
    assert s.index("d1", doc("zookeeper")) == ("updated", 2)
    s.refresh()
    assert s.search(["kafka"]).total == 0 and ids(s.search(analyze("zookeeper"))) == ["d1"]
    # the old segment is now 100% deleted, so it is rewritten (to nothing) at once
    assert s.deleted_docs == 0 and s.doc_count == 1 and s.live_docs == 1 and len(s.segments) == 1


def test_tombstones_stay_in_the_statistics_until_a_merge():
    s, _ = shard()
    for i in range(10):
        s.index(f"d{i}", doc("kafka" if i < 5 else "other"))
    s.refresh()
    for i in range(4):
        s.delete(f"d{i}")
    s.refresh()
    st = s.term_stats(["kafka"])
    assert st.docs == 10 and st.df["kafka"] == 5  # deleted documents still count
    assert s.search(["kafka"]).total == 1  # but are not returned
    s.force_merge()
    st = s.term_stats(["kafka"])
    assert st.docs == 6 and st.df["kafka"] == 1 and s.deleted_docs == 0


def test_a_mostly_deleted_segment_is_rewritten():
    s, _ = shard()
    for i in range(10):
        s.index(f"d{i}", doc("x"))
    s.refresh()
    for i in range(6):
        s.delete(f"d{i}")
    s.refresh()
    assert s.deleted_docs == 0 and s.doc_count == 4


def test_delete_of_a_missing_document():
    s, _ = shard()
    assert s.delete("nope") == ("not_found", 0)


def test_versions_internal_external_and_optimistic_concurrency():
    s, _ = shard()
    assert s.index("d", doc("a"), 5, "external") == ("created", 5)
    assert s.index("d", doc("a"), 5, "external") == ("noop", 5)  # a retry
    assert s.index("d", doc("b"), 5, "external") == ("conflict", 5)
    assert s.index("d", doc("old"), 3, "external") == ("stale", 5)  # a late, reordered write
    assert s.index("d", doc("c"), 7, "external") == ("updated", 7)
    assert s.index("d", doc("d"), if_version=6) == ("conflict", 7)
    assert s.index("d", doc("d"), if_version=7) == ("updated", 8)
    with pytest.raises(ValueError):
        s.index("d", doc("x"), None, "external")


def test_buffer_keeps_only_the_latest_version_of_an_id():
    s, _ = shard()
    for v in range(5):
        s.index("d", doc(f"word{v}"))
    seg = s.refresh()
    assert seg.doc_count == 1 and ids(s.search(["word4"])) == ["d"] and s.search(["word0"]).total == 0


@pytest.mark.parametrize("durability,lost", [("request", 0), ("async", 3)])
def test_crash_recovery_replays_the_synced_translog(durability, lost):
    s, clock = shard(None, translog_durability=durability, sync_interval_ms=5_000)
    for i in range(5):
        s.index(f"d{i}", doc("x"))
    s.flush()
    for i in range(5, 8):
        s.index(f"d{i}", doc("x"))
    clock.advance(1_000)
    s.tick()  # not yet time to fsync
    out = s.crash_and_recover()
    assert out == {"replayed": 3 - lost, "lost": lost}
    assert s.search(["x"], k=20).total == 8 - lost


def test_a_periodic_refresh_flushes_a_long_translog():
    """Without it the translog keeps every version of every document for as long as the process runs."""
    s, clock = shard(1_000, flush_threshold_ops=50)
    longest = 0
    for i in range(400):  # 20 writes between two refreshes, all to one document
        s.index("d", doc(f"word{i}"))
        clock.advance(50)
        s.tick()
        longest = max(longest, len(s.translog))
    assert longest <= 60 and s.stats.flushes == 400 // 60
    assert s.crash_and_recover()["lost"] == 0 and s.get("d") == (400, doc("word399"))


def test_unknown_durability_is_refused():
    with pytest.raises(ValueError):
        shard(translog_durability="never")


def test_bm25_score_by_hand():
    s, _ = shard()
    s.index("a", doc("kafka kafka partition"))
    s.index("b", doc("kafka broker"))
    s.index("c", doc("postgres index"))
    s.refresh()
    hits = s.search(["kafka"])
    st = TermStats(3, 7, {"kafka": 2})
    idf = math.log(1 + (3 - 2 + 0.5) / (2 + 0.5))
    avg = 7 / 3

    def score(tf, length):
        return idf * tf * (K1 + 1) / (tf + K1 * (1 - B + B * length / avg))

    assert st.idf("kafka") == pytest.approx(idf)
    assert [round(sc, 9) for sc, _, _ in hits.top] == [round(score(2, 3), 9), round(score(1, 2), 9)]
    assert ids(hits) == ["a", "b"] and hits.total == 2


def test_operator_and_and_ties_break_by_id():
    s, _ = shard()
    s.index("b", doc("kafka partition"))
    s.index("a", doc("kafka partition"))
    s.index("c", doc("kafka"))
    s.refresh()
    assert ids(s.search(analyze("kafka partition"), operator="and")) == ["a", "b"]
    assert ids(s.search(analyze("kafka partition"), k=1)) == ["a"]


def test_global_statistics_change_the_score():
    s, _ = shard()
    s.index("a", doc("kafka"))
    s.index("b", doc("other"))
    s.refresh()
    local = s.search(["kafka"]).top[0][0]
    rare = s.search(["kafka"], stats=TermStats(1000, 2000, {"kafka": 1})).top[0][0]
    assert rare > local
