"""Unit tests for HotKeyService: the read path, writes, counters and every mitigation.

Author: Animesh Kumar Dubey
"""

import pytest

from hotkeys.clock import FakeClock
from hotkeys.partitioning import copy_owner
from hotkeys.service import Config, HotKeyService

pytestmark = pytest.mark.unit


def make(**kw):
    clock = FakeClock(0)
    return HotKeyService(clock, Config(**kw)), clock


def heat(svc, clock, key="celebrity", ms=300, step=0.25, **kw):
    out = []
    for _ in range(int(ms / step)):
        clock.advance(step)
        out.append(svc.get_item(key, **kw))
    return out


def test_cold_key_is_read_from_origin_then_from_its_shard():
    svc, clock = make()
    first = svc.get_item("item-1")
    clock.advance(10)
    second = svc.get_item("item-1")
    assert first.source == "origin" and first.value == "item-1:v1" and first.node == svc.owner("item-1")
    assert second.source == "shard" and second.latency_ms == pytest.approx(2.0)  # 2 x 0.5 ms + 1 ms service


def test_a_hot_key_is_detected_published_and_served_from_the_near_cache():
    svc, clock = make(splitting=False)
    reads = heat(svc, clock)
    assert "celebrity" in svc.hot and svc.first_detected["celebrity"] <= 110
    assert reads[-1].source == "near_cache" and reads[-1].latency_ms == pytest.approx(0.02)
    view = svc.hot_view()
    assert view["hot"][0]["key"] == "celebrity" and view["threshold_per_s"] == 200
    assert view["top"][0]["key"] == "celebrity"


def test_a_hot_key_is_split_and_reads_spread_over_its_copies():
    svc, clock = make(near_cache=False, coalescing=False)
    reads = heat(svc, clock, ms=600)
    copies = svc.splitter.copies("celebrity")
    assert copies >= 5  # 4,000 reads/s, each copy at most 30% of a 1,000 ops/s node
    late = [r for r in reads[-400:] if r.status == "ok"]
    assert {r.source for r in late} <= {"copy", "origin"}
    assert len({r.node for r in late}) == copies  # successors placement: every copy on its own node


def test_without_mitigations_the_owner_node_sheds_reads():
    svc, clock = make(near_cache=False, splitting=False, coalescing=False)
    reads = heat(svc, clock, step=0.2)
    assert sum(r.status == "overloaded" for r in reads) > 0.5 * len(reads)
    assert svc.shard_load()[svc.owner("celebrity")]["rejected"] > 0


def test_write_updates_every_copy_and_drops_the_unsplit_entry():
    svc, clock = make(near_cache=False)
    svc.get_item("celebrity")
    svc.splitter.update("celebrity", 1_200, 0)
    w = svc.put_item("celebrity")
    assert w.version == 2 and w.copies == 4 and w.copies_updated == 4 and not w.copies_failed
    for i in range(4):
        shard = svc.shards[copy_owner(svc.ring, "celebrity", i, 4)]
        assert shard.get(f"celebrity#{i}", clock.now_ms()).version == 2
    assert svc.shards[svc.owner("celebrity")].get("celebrity", clock.now_ms()) is None


def test_session_min_version_never_returns_an_older_version():
    svc, clock = make(near_cache=False, repair_retries=0)
    svc.splitter.update("celebrity", 1_200, 0)
    for _ in range(40):
        clock.advance(1)
        svc.get_item("celebrity")
    victim = svc.shards[copy_owner(svc.ring, "celebrity", 1, 4)]
    victim.load.busy_until = clock.now_ms() + 1_000
    assert svc.put_item("celebrity").copies_failed == ["celebrity#1"]
    victim.load.busy_until = 0
    versions = []
    for _ in range(30):
        clock.advance(5)
        versions.append(svc.get_item("celebrity", min_version=2).version)
    assert set(versions) == {2}


def test_min_version_the_origin_never_wrote_is_refused_and_asks_the_origin_once():
    svc, clock = make(splitting=False)
    heat(svc, clock)
    before = svc.stats["origin_reads"]
    for i in range(1_000):  # a made-up version would send every read past the near cache to the origin
        clock.advance(10)
        r = svc.get_item("celebrity", min_version=10**9 + i)
        assert r.status == "version_unknown" and r.version == 1
    assert svc.stats["origin_reads"] == before + 1
    svc.put_item("celebrity")  # the write clears what was remembered
    clock.advance(10)
    r = svc.get_item("celebrity", min_version=2)
    assert r.status == "ok" and r.version == 2


def test_shed_cache_update_is_retried_with_backoff_and_heals_the_copy():
    svc, clock = make(near_cache=False, splitting=False)
    svc.get_item("item-1")
    node = svc.shards[svc.owner("item-1")]
    node.load.busy_until = clock.now_ms() + 100  # overloaded for 100 ms
    assert svc.put_item("item-1").copies_failed == ["item-1"]
    clock.advance(1_000)
    svc.get_item("item-2")  # any request runs due repairs
    clock.advance(1)
    assert svc.get_item("item-1").version == 2 and svc.stats["repairs_done"] >= 1


def test_read_replicas_are_added_to_the_hot_keys_shard():
    svc, clock = make(near_cache=False, splitting=False, hot_replicas=3, coalescing=False)
    heat(svc, clock)
    shard = svc.shards[svc.owner("celebrity")]
    assert len(shard.replicas) == 3 and svc.stats["replicas_added"] == 3
    nodes = {r.node for r in heat(svc, clock, ms=50)}
    assert {shard.name, *(r.name for r in shard.replicas)} <= nodes


def test_coalescing_turns_simultaneous_misses_into_one_node_operation():
    svc, _ = make(near_cache=False, splitting=False)
    node = svc.shards[svc.owner("celebrity")]
    results = [svc.get_item("celebrity") for _ in range(50)]
    assert node.load.offered == 1 and sum(r.coalesced for r in results) == 49
    assert {r.value for r in results} == {"celebrity:v1"}


def test_rate_limit_applies_per_client_and_key():
    svc, clock = make(rate_limit_per_s=10, rate_limit_burst=2)
    statuses = [svc.get_item("k", client="bot").status for _ in range(4)]
    assert statuses == ["ok", "ok", "rate_limited", "rate_limited"]
    assert svc.get_item("k", client="fan").status == "ok" and svc.get_item("k").status == "ok"


def test_likes_are_sharded_and_the_aggregate_lags_by_at_most_its_interval():
    svc, clock = make(counter_shards=8, aggregate_every_ms=200)
    for _ in range(100):
        clock.advance(1)
        svc.like("celebrity")
    first = svc.likes("celebrity")
    for _ in range(50):
        clock.advance(1)
        svc.like("celebrity")
    assert svc.likes("celebrity")["likes"] == first["likes"] == 100  # cached aggregate
    assert svc.likes_exact("celebrity") == 150
    clock.advance(200)
    assert svc.likes("celebrity")["likes"] == 150 and svc.stats["aggregations"] == 2
    nodes = {svc._counter_shard("celebrity", i).name for i in range(8)}
    assert len(nodes) == 8


def test_shed_aggregation_shows_the_last_count_with_its_age():
    svc, clock = make()
    for shard in svc.shards.values():
        shard.load.busy_until = 100
    assert svc.likes("post") == {"key": "post", "likes": None, "age_ms": None, "sub_counters": 16}
    clock.advance(1_000)
    svc.like("post")
    assert svc.likes("post")["likes"] == 1
    clock.advance(1_000)
    svc.like("post")
    svc._counter_shard("post", 3).load.busy_until = clock.now_ms() + 100  # one of the 16 nodes is overloaded
    assert svc.likes("post") == {"key": "post", "likes": 1, "age_ms": 1_000, "sub_counters": 16}
    assert svc.stats["aggregations_shed"] == 2
    clock.advance(200)
    assert svc.likes("post")["likes"] == 2


def test_one_counter_on_one_node_sheds_likes_at_high_rate():
    svc, clock = make(counter_shards=1)
    statuses = []
    for _ in range(500):
        clock.advance(0.2)  # 5,000 likes/s on a node of 1,000 ops/s
        statuses.append(svc.like("celebrity")[0])
    assert statuses.count("overloaded") > 250 and svc.likes_exact("celebrity") == statuses.count("ok")


def test_hot_view_says_since_when_the_key_is_hot_now():
    svc, clock = make()
    heat(svc, clock)
    first = svc.hot_view()["hot"][0]["since_ms"]
    clock.advance(60_000)
    assert svc.hot_view()["hot"] == []  # cooled
    heat(svc, clock)
    assert first < 200 and svc.hot_view()["hot"][0]["since_ms"] > 60_000


def test_scrape_lets_a_key_cool_when_no_reads_arrive():
    svc, clock = make()
    heat(svc, clock)
    svc.refresh_metrics()
    assert "hotkey_hot_keys 1" in svc.registry.expose()
    for _ in range(2):  # merging waits for the hold time after the last change
        clock.advance(5_000)
        svc.refresh_metrics()
    text = svc.registry.expose()
    assert "hotkey_hot_keys 0" in text and "hotkey_split_keys 0" in text


def test_refresh_metrics_exports_counters():
    svc, clock = make(splitting=False)
    heat(svc, clock, ms=200)
    svc.refresh_metrics()
    text = svc.registry.expose()
    assert 'cache_reads_total{source="near_cache"}' in text and "hotkey_hot_keys 1" in text
    assert 'hotkey_events_total{event="detected"} 1' in text
    svc.refresh_metrics()  # idempotent: nothing is counted twice
    assert svc.registry.get("hotkey_events_total").value(event="detected") == 1
