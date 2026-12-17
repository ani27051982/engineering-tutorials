"""Unit tests for shard nodes and the query router: ownership, stale maps,
freezes with jittered retry, idempotency and failure handling.

Author: Animesh Kumar Dubey
"""

import random

import pytest

from sharding import Cluster, RequestFailed, RetryPolicy, ShardFrozen, ShardUnavailable, WrongShard, slot_of
from sharding.clock import VirtualClock
from sharding.query_router import CrossShard

pytestmark = pytest.mark.unit


@pytest.fixture
def cluster():
    return Cluster(["s0", "s1", "s2", "s3"])


def key_on(cluster, shard, start=0):
    i = start
    while cluster.shard_map.shard_for(f"k{i}") != shard:
        i += 1
    return f"k{i}"


def test_versions_increase_and_deletes_leave_tombstones(cluster):
    router = cluster.router(clock=VirtualClock())
    assert router.put("k1", "a").version == 1
    assert router.put("k1", "b").version == 2
    assert router.delete("k1") is True
    assert router.get("k1") is None
    assert router.put("k1", "c").version == 4  # the tombstone kept version 3


def test_node_refuses_a_key_it_does_not_own(cluster):
    key = key_on(cluster, "s1")
    with pytest.raises(WrongShard) as err:
        cluster.nodes["s0"].put(key, 1)
    assert err.value.slot == slot_of(key) and err.value.map_version == 1


def test_stale_router_is_redirected_and_refreshes_during_a_move(cluster):
    clock = VirtualClock()
    stale = cluster.router(name="stale", clock=clock)
    key = key_on(cluster, "s0")
    stale.put(key, "before")
    cluster.add_node("s4")
    slot = slot_of(key)
    # Move just this key's slot (no data copy here: the router test only cares about routing).
    current = cluster.shard_map
    cluster.map_service.publish(current.with_move(slot, slot + 1, "s4"), expected_version=current.version)
    cluster.nodes["s4"].put(key, "after")
    record = stale.get(key)
    assert record.value == "after"
    assert stale.last_hops == ["s0", "map", "s4"]
    assert stale.map.version == 2
    assert cluster.metrics.get("sharding_wrong_shard_total").value(router="stale") == 1
    assert stale.get(key).value == "after" and stale.last_hops == ["s4"]  # no second redirect


def test_redirect_loop_is_bounded(cluster):
    router = cluster.router(clock=VirtualClock(), max_redirects=2)
    key = key_on(cluster, "s2")
    cluster.nodes["s2"].owned = []  # a confused shard that owns nothing
    with pytest.raises(RequestFailed) as err:
        router.get(key)
    assert err.value.reason == "too_many_redirects"
    assert cluster.metrics.get("sharding_wrong_shard_total").value(router="router") == 3


def test_frozen_write_is_retried_with_jittered_backoff_on_the_clock(cluster):
    clock = VirtualClock()
    router = cluster.router(clock=clock, rng=random.Random(1), retry=RetryPolicy(max_attempts=6, base_s=0.01))
    key = key_on(cluster, "s3")
    node = cluster.nodes["s3"]
    node.freeze(slot_of(key), slot_of(key) + 1)
    calls = []
    original = node.mutate

    def thaw_after_two(*args, **kwargs):
        calls.append(clock.now())
        if len(calls) == 3:
            node.unfreeze(slot_of(key), slot_of(key) + 1)
        return original(*args, **kwargs)

    node.mutate = thaw_after_two
    assert router.put(key, "v").value == "v"
    assert len(calls) == 3 and clock.now() > 0  # two backoffs happened on the virtual clock
    assert cluster.metrics.get("sharding_frozen_retries_total").value(router="router") == 2
    assert router.get(key).value == "v"  # reads were never blocked


def test_frozen_write_gives_up_after_max_attempts(cluster):
    router = cluster.router(clock=VirtualClock(), retry=RetryPolicy(max_attempts=3))
    key = key_on(cluster, "s1")
    cluster.nodes["s1"].freeze(0, 4096)
    with pytest.raises(RequestFailed) as err:
        router.put(key, 1)
    assert err.value.reason == "frozen"
    requests = cluster.metrics.get("sharding_requests_total")
    assert requests.value(op="put", outcome="frozen") == 1


def test_backoff_is_full_jitter_and_capped():
    policy = RetryPolicy(base_s=0.01, cap_s=0.05)
    rng = random.Random(3)
    waits = [policy.backoff(attempt, rng) for attempt in range(1, 8) for _ in range(50)]
    assert all(0 <= w <= 0.05 for w in waits)
    assert len({round(w, 6) for w in waits}) > 300  # spread out, not synchronised


def test_down_shard_fails_fast_and_is_logged(cluster, caplog):
    router = cluster.router(clock=VirtualClock())
    key = key_on(cluster, "s2")
    cluster.nodes["s2"].down = True
    with caplog.at_level("INFO", logger="sharding"), pytest.raises(RequestFailed) as err:
        router.get(key, request_id="req-down")
    assert err.value.reason == "unavailable"
    assert '"request_id": "req-down"' in caplog.records[-1].getMessage()
    with pytest.raises(ShardUnavailable):
        cluster.nodes["s2"].get(key)


def test_retried_put_with_same_op_id_is_applied_once(cluster):
    router = cluster.router(clock=VirtualClock())
    first = router.put("order:1", {"qty": 1}, op_id="client-abc")
    again = router.put("order:1", {"qty": 1}, op_id="client-abc")  # reply was lost, client retried
    assert first == again and router.get("order:1").version == 1


def test_mutate_is_atomic_and_aborts_cleanly(cluster):
    router = cluster.router(clock=VirtualClock())
    router.put("acct", 10)

    def overdraw(balance):
        raise ValueError("no")

    with pytest.raises(ValueError):
        router.mutate("acct", overdraw, op_id="x")
    assert router.get("acct").value == 10 and router.get("acct").version == 1


def test_transact_needs_co_located_keys(cluster):
    router = cluster.router(clock=VirtualClock())
    router.put("{acme}:a", 5)
    router.put("{acme}:b", 0)
    result = router.transact(["{acme}:a", "{acme}:b"], lambda v: {"{acme}:a": v["{acme}:a"] - 5,
                                                                    "{acme}:b": v["{acme}:b"] + 5}, op_id="t1")
    assert result["{acme}:b"].value == 5
    spread = [key_on(cluster, "s0"), key_on(cluster, "s1")]
    with pytest.raises(CrossShard):
        router.transact(spread, lambda v: v, op_id="t2")


def test_frozen_rejects_only_writes(cluster):
    key = key_on(cluster, "s0")
    node = cluster.nodes["s0"]
    node.put(key, 1)
    node.freeze(0, 4096)
    assert node.get(key).value == 1
    with pytest.raises(ShardFrozen):
        node.put(key, 2)
