"""Unit tests for the distributed search cluster: routing, scatter-gather, DFS, replicas, failures, splits.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from stores.clock import FakeClock
from stores.examples import make_corpus
from stores.searchcluster import LatencyModel, PartialResultsError, SearchCluster, ShardUnavailableError

pytestmark = pytest.mark.unit

QUIET = replace(LatencyModel(), gc_pause_prob=0.0)


def cluster(shards=4, replicas=1, refresh=None, **kw):
    clock = FakeClock(0)
    return SearchCluster(clock, shards, replicas, refresh, latency=QUIET, **kw), clock


def loaded(shards=4, replicas=1, n=400, **kw):
    cl, clock = cluster(shards, replicas, **kw)
    for d in make_corpus(n, seed=5):
        cl.index(d["id"], {"title": d["title"], "body": d["body"]})
    cl.refresh()
    return cl, clock


def test_document_routing_is_stable_and_spread():
    cl, _ = loaded(4, 0, 2_000)
    per = cl.docs_per_shard()
    assert sum(per) == 2_000 and max(per) / (sum(per) / 4) < 1.15
    assert cl.route("doc-1") == cl.route("doc-1")


def test_custom_routing_keeps_a_tenant_together_and_partition_size_spreads_it():
    cl, _ = cluster(8, 0)
    assert len({cl.route(f"d{i}", "tenant-a") for i in range(100)}) == 1
    cl3, _ = cluster(8, 0, routing_partition_size=3)
    assert len({cl3.route(f"d{i}", "tenant-a") for i in range(100)}) == 3
    with pytest.raises(ValueError):
        cluster(4, 0, routing_partition_size=5)


@pytest.mark.parametrize("partition", [1, 3])
def test_a_search_with_a_routing_key_asks_only_the_shards_of_that_key(partition):
    cl, _ = cluster(8, 0, routing_partition_size=partition)
    for t in ("tenant-a", "tenant-b"):
        for i in range(60):
            cl.index(f"{t}-{i}", {"title": "", "body": f"kafka {t}"}, routing=t)
    cl.refresh()
    everywhere, routed = cl.search("kafka", 200), cl.search("kafka", 200, routing="tenant-a")
    assert everywhere.fanout == 8 and routed.fanout == routed.shards_total == partition
    assert {f"tenant-a-{i}" for i in range(60)} <= {h["_id"] for h in routed.hits}
    assert cl.search("kafka", mode="dfs_query_then_fetch", routing="tenant-a").fanout == 2 * partition


def test_scatter_gather_asks_every_shard_once_and_merges_by_score():
    cl, _ = loaded(4, 1)
    res = cl.search("kafka partition", k=10)
    assert res.fanout == 4 and res.shards_ok == 4 and res.shards_failed == 0
    scores = [h["_score"] for h in res.hits]
    assert scores == sorted(scores, reverse=True) and len(res.hits) == 10
    dfs = cl.search("kafka partition", k=10, mode="dfs_query_then_fetch")
    assert dfs.fanout == 8  # a statistics round trip first
    with pytest.raises(ValueError):
        cl.search("x", mode="nope")


def test_dfs_matches_a_single_shard_exactly():
    one, _ = loaded(1, 0)
    four, _ = loaded(4, 0)
    ref = [(h["_id"], h["_score"]) for h in one.search("ranking vector lucene", 10).hits]
    dfs = [(h["_id"], h["_score"]) for h in four.search("ranking vector lucene", 10, "dfs_query_then_fetch").hits]
    assert dfs == ref


def test_replica_with_a_staggered_refresh_serves_stale_reads_and_preference_sticks():
    cl, clock = cluster(1, 1, 1_000)  # primary refreshes at 1000, 2000..., the replica at 1500, 2500...
    clock.advance(1_100)
    cl.tick()
    cl.index("d1", {"title": "", "body": "kafka"})
    clock.advance(400)  # t=1500: only the replica has refreshed
    cl.tick()
    seen = {cl.search("kafka").total for _ in range(4)}
    assert seen == {0, 1}  # round robin flips between the copies
    sticky = {cl.search("kafka", preference="user-1").total for _ in range(4)}
    assert len(sticky) == 1


def test_wait_for_returns_when_the_write_is_searchable_on_every_copy():
    cl, clock = cluster(1, 1, 1_000)
    clock.advance(200)
    out = cl.index("d1", {"title": "", "body": "kafka"}, refresh="wait_for")
    # the replica refreshes at 500, the primary at 1,000: the later of the two
    assert out["searchable_at_ms"] == 1_000 and clock.now_ms() == 1_000
    assert all(cl.search("kafka").total == 1 for _ in range(4))


def test_refresh_true_makes_it_searchable_at_once():
    cl, _ = cluster(2, 1, 1_000)
    cl.index("d1", {"title": "", "body": "kafka"}, refresh="true")
    assert all(cl.search("kafka").total == 1 for _ in range(4))


def test_a_down_primary_is_retried_on_the_replica():
    cl, _ = loaded(4, 1)
    base = [h["_id"] for h in cl.search("kafka", 10, preference="p").hits]
    for s in range(4):
        cl.set_down(s, cl._order(s, "p")[0])
    res = cl.search("kafka", 10, preference="p")
    assert res.retries == 4 and res.shards_failed == 0 and [h["_id"] for h in res.hits] == base


def test_both_copies_down_gives_partial_results_or_an_error():
    cl, _ = loaded(4, 1)
    full = cl.search("kafka", 10).total
    cl.set_down(0, 0)
    cl.set_down(0, 1)
    res = cl.search("kafka", 10)
    assert res.shards_failed == 1 and res.total < full
    with pytest.raises(PartialResultsError):
        cl.search("kafka", 10, allow_partial_results=False)


def test_a_slow_copy_times_out_and_the_other_copy_answers():
    cl, _ = loaded(2, 1, shard_timeout_ms=50)
    cl.set_slow(0, 0, 200)
    cl.set_slow(0, 1, 0)
    for _ in range(4):
        res = cl.search("kafka", 10)
        assert res.shards_failed == 0 and res.took_ms < 50 + 2 * 5 * 1.5 + 5


def test_the_statistics_round_has_the_same_timeout_and_is_counted():
    cl, _ = loaded(4, 1)
    cl.set_slow(1, 0, 1_000)
    cl.set_down(2, 0)
    before = cl.stats.shard_requests
    results = [cl.search("kafka", mode="dfs_query_then_fetch") for _ in range(4)]
    assert cl.stats.shard_requests - before == sum(r.fanout for r in results) == 4 * 8 + 2 * 4
    # two rounds, each at most: timeout, backoff, answer. Waiting for the slow copy took 1,000 ms.
    assert max(r.took_ms for r in results) < 2 * (100 + 7.5 + 5) and all(r.shards_failed == 0 for r in results)
    assert sum(r.timed_out for r in results) == cl.stats.shard_timeouts == 4


def test_write_while_a_replica_is_down_drops_it_from_in_sync_and_recovery_copies_segments():
    cl, _ = loaded(1, 1, 50)
    cl.set_down(0, 1)
    cl.index("new", {"title": "", "body": "kafka"})
    assert cl.in_sync[0] == {0} and cl.stats.replica_drops == 1
    assert cl.recover_replica(0, 1) == cl.copies[0][0].live_docs
    assert cl.in_sync[0] == {0, 1}
    assert {cl.search("kafka", preference=str(i)).total for i in range(6)} == {cl.copies[0][0].search(["kafka"]).total}


def test_a_recovered_replica_survives_a_crash():
    """Recovery copied the segments but kept the replica's old translog: a crash then lost the copied documents."""
    cl, _ = cluster(1, 1)
    cl.index("a", {"title": "", "body": "kafka"})
    cl.set_down(0, 1)
    cl.index("b", {"title": "", "body": "kafka"})
    cl.recover_replica(0, 1)
    cl.index("c", {"title": "", "body": "kafka"})
    rep = cl.copies[0][1]
    assert rep.crash_and_recover() == {"replayed": 1, "lost": 0}
    assert [rep.get(d) is not None for d in "abc"] == [True] * 3 and rep.search(["kafka"]).total == 3


def test_external_versions_on_the_replica_ignore_a_reordered_write():
    cl, _ = cluster(1, 1)
    cl.index("d", {"body": "v5"}, version=5, version_type="external")
    assert cl.index("d", {"body": "v4"}, version=4, version_type="external")["result"] == "stale"
    assert cl.copies[0][1].get("d") == (5, {"body": "v5"})


def test_get_is_real_time_and_delete_hides_the_document():
    cl, _ = cluster(2, 1, 1_000)
    cl.index("d", {"title": "t", "body": "kafka"})
    assert cl.get("d")["_version"] == 1 and cl.search("kafka").total == 0
    assert cl.delete("d", refresh="true")["result"] == "deleted"
    assert cl.get("d") is None and cl.delete("d")["result"] == "not_found"


def test_index_on_a_down_primary_is_unavailable():
    cl, _ = cluster(1, 1)
    cl.set_down(0, 0)
    assert cl.index("d", {"body": "x"})["result"] == "unavailable"


def test_delete_needs_the_primary_and_get_falls_back_to_the_replica():
    cl, _ = cluster(1, 1)
    cl.index("d", {"title": "", "body": "x"})
    cl.set_down(0, 0)
    assert cl.delete("d")["result"] == "unavailable" and cl.get("d")["_version"] == 1
    cl.set_down(0, 1)
    with pytest.raises(ShardUnavailableError):
        cl.get("d")


def test_searchable_at_is_now_when_the_document_is_already_searchable():
    cl, clock = cluster(1, 1, 1_000)
    clock.advance(100)
    out = cl.index("d", {"title": "", "body": "x"}, version=1, version_type="external")
    assert out["searchable_at_ms"] == 1_000
    again = cl.index("d", {"title": "", "body": "x"}, version=1, version_type="external")
    assert again["result"] == "noop" and again["searchable_at_ms"] == 1_000  # still not searchable
    assert cl.index("e", {"title": "", "body": "x"}, refresh="true")["searchable_at_ms"] == 100
    assert cl.delete("e")["searchable_at_ms"] == 1_000 and cl.delete("e", refresh="true")["searchable_at_ms"] == 100


def test_split_doubles_shards_without_moving_documents_between_old_shards():
    cl, _ = loaded(4, 0, 800)
    new = cl.split()
    assert new.n == 8 and sum(new.docs_per_shard()) == 800
    for s, row in enumerate(new.copies):
        for doc_id, (_, src) in row[0].live.items():
            assert cl.route(doc_id) == s % 4
    q = "kafka partition"
    assert ([h["_id"] for h in new.search(q, 20, "dfs_query_then_fetch").hits]
            == [h["_id"] for h in cl.search(q, 20, "dfs_query_then_fetch").hits])
