"""Unit tests for the replicated store: LSNs, lag, read policies and failover loss.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.clock import FakeClock
from scaling.store import ReplicatedStore

pytestmark = pytest.mark.unit


def test_replica_shows_a_write_only_after_its_lag():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0, 200.0))
    lsn = store.write("k", "v1")
    assert lsn == 1 and store.primary_lsn == 1 and store.latest_lsn("k") == 1
    assert store.read_replica(0, "k").value is None
    clock.advance(50)
    assert store.read_replica(0, "k").value == "v1"
    assert store.read_replica(1, "k").value is None
    clock.advance(150)
    assert store.applied_lsn(1) == 1


def test_read_your_writes_falls_back_to_the_primary_until_a_replica_catches_up():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0, 50.0))
    store.write("k", "v1")
    clock.advance(100)
    token = store.write("k", "v2")
    r = store.read("k", "read_your_writes", min_lsn=token)
    assert (r.value, r.source) == ("v2", "primary")
    assert store.read("k", "eventual").value == "v1"  # stale
    clock.advance(50)
    r = store.read("k", "read_your_writes", min_lsn=token)
    assert r.value == "v2" and r.source.startswith("replica")


def test_monotonic_sticks_to_one_replica_per_session():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (10.0, 10.0, 10.0))
    sources = {store.read("k", "monotonic", session="s-1").source for _ in range(10)}
    assert len(sources) == 1
    with pytest.raises(ValueError):
        store.read("k", "fastest")


def test_promote_loses_the_writes_the_replica_had_not_applied():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (100.0,))
    store.write("a", 1)
    clock.advance(100)
    store.write("a", 2)
    store.write("b", 1)
    assert store.promote(0) == 2
    assert store.primary_lsn == 1 and store.lost_on_failover == 2
    assert store.read_primary("a").value == 1
    assert store.read_primary("b").value is None
    with pytest.raises(ValueError):
        ReplicatedStore(clock, (-1.0,))
