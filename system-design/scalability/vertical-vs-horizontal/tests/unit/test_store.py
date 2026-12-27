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


def test_write_if_writes_only_when_nobody_wrote_in_between():
    store = ReplicatedStore(FakeClock(0), ())
    assert store.write_if({"a": 0}, {"a": 1}) == 1  # 0: the key did not exist
    seen = store.read_primary("a").lsn
    store.write("a", 2)
    assert store.write_if({"a": seen}, {"a": 3}) is None  # refused: nothing written, no LSN used
    assert store.read_primary("a").value == 2 and store.primary_lsn == 2
    assert store.write_if({"a": 2, "b": 0}, {"a": 3, "b": 3}) == 3  # two keys, one log entry
    assert store.read_primary("a").lsn == store.read_primary("b").lsn == 3


def test_reads_name_the_newest_version_of_the_same_moment():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0,))
    store.write("k", "v1")
    clock.advance(50)
    store.write("k", "v2")
    stale, current = store.read_replica(0, "k"), store.read_primary("k")
    assert (stale.lsn, stale.latest_lsn) == (1, 2)
    assert (current.lsn, current.latest_lsn) == (2, 2)


def test_lag_is_the_age_of_the_oldest_write_not_applied_yet():
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (50.0,))
    assert store.lag_ms(0) == 0
    store.write("k", 1)
    clock.advance(20)
    store.write("k", 2)
    clock.advance(10)
    assert store.lag_ms(0) == 30
    clock.advance(20)  # the first write is applied, the second is 30 ms old
    assert store.lag_ms(0) == 30
    clock.advance(20)
    assert store.lag_ms(0) == 0


def test_versions_that_every_replica_has_passed_are_forgotten():
    """The slowest replica decides: what it may still show has to stay."""
    clock = FakeClock(0)
    store = ReplicatedStore(clock, (10.0, 100.0))
    for i in range(5_000):
        store.write("k", i)
        clock.advance(1)
        assert store.read_replica(1, "k").value == (i - 99 if i >= 99 else None)
        assert store.read_replica(0, "k").value == (i - 9 if i >= 9 else None)
    assert len(store._history["k"]) <= 102
    assert len(store._log_times) < 2_500
    assert store.promote(1) == 99  # and a failover still finds its place in the shortened log
    assert store.read_primary("k").value == 4_900 and store.primary_lsn == 4_901
