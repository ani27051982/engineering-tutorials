"""Unit tests of the system under test: stream, replicas, fills, planted bugs, clock.

Author: Animesh Kumar Dubey
"""

import pytest

from cachecheck import BUGS, FakeClock, Fleet, StreamGap, SystemClock, Unreachable
from cachecheck.system import ChangeStream, Row

pytestmark = pytest.mark.unit


def make(**options):
    clock = FakeClock(0)
    return clock, Fleet(clock, lost_one_in=1, **options)


def cached(fleet, key, version=3, value="old"):
    fleet.load(key, version, value)
    for name in fleet.replicas():
        fleet.read(key, name, fill_ms=0)


def states(fleet, key):
    return {name: (a.state, a.version) for name in fleet.replicas() for a in [fleet.get(name, key, 0)]}


def test_the_fake_clock_never_goes_back_and_the_real_one_counts_milliseconds():
    clock = FakeClock(5)
    clock.advance(10)
    assert clock.now_ms() == 15
    with pytest.raises(ValueError, match="backwards"):
        clock.set(14)
    assert SystemClock().now_ms() > 1_700_000_000_000


def test_the_stream_trims_in_blocks_and_names_the_oldest_offset():
    stream = ChangeStream(retention=100)
    for i in range(111):
        stream.append(f"k{i}", Row(1, "v"), i)
    assert stream.first_offset == 11 and stream.end_offset == 111
    with pytest.raises(StreamGap) as gap:
        stream.read(10, 5)
    assert gap.value.first_offset == 11
    assert [e.key for e in stream.read(11, 2)] == ["k11", "k12"] and stream.read(111, 5) == []
    stream.connected = False
    with pytest.raises(Unreachable):
        stream.read(11, 1)


def test_a_write_removes_the_key_everywhere_after_the_lag():
    clock, fleet = make(lag_ms=100)
    cached(fleet, "x")
    event = fleet.write("x", "new")
    assert not fleet.get("r1", "x", event.offset).processed and fleet.is_wrong("r1", "x")
    clock.set(150)  # the longest lag is 1.5 times the mean
    assert set(states(fleet, "x").values()) == {("miss", None)}
    assert fleet.get("r1", "x", event.offset).processed and fleet.wrong_entries() == []


def test_a_value_that_is_not_valid_text_changes_no_row():
    """Bug: the row was stored first, then the digest failed. The row was new and no event said so."""
    _, fleet = make()
    fleet.write("x", "v")
    with pytest.raises(UnicodeEncodeError):
        fleet.write("x", "\ud800")  # half of an emoji
    assert fleet.read_database("x") == Row(1, "v") and fleet.stream.end_offset == 1


def test_deletes_reach_a_replica_in_order():
    clock, fleet = make(lag_ms=100)
    fleet.lag_ms["r1"] = 10_000
    first = fleet.write("x", "a")
    fleet.lag_ms["r1"] = 1
    second = fleet.write("x", "b")
    clock.set(100)
    assert not fleet.get("r1", "x", first.offset).processed, "a later delete must not overtake the slow one"
    clock.set(15_000)
    assert fleet.get("r1", "x", second.offset).processed


def test_a_miss_loads_from_the_database_and_fills_later():
    clock, fleet = make(fill_ms=(50, 50), slow_fill_share=0)
    fleet.load("x", 7, "v")
    assert fleet.read("x", "r1").value == "v"
    assert fleet.get("r1", "x", 0).state == "miss"
    clock.set(50)
    assert states(fleet, "x")["r1"] == ("hit", 7)
    assert fleet.read("x", "r1") == Row(7, "v")


def test_a_missing_row_is_cached_as_not_found_without_a_version():
    _, fleet = make()
    assert fleet.read("ghost", "r1", fill_ms=0).value is None
    answer = fleet.get("r1", "ghost", 0)
    assert (answer.state, answer.version, answer.digest) == ("not_found", None, None)


def test_a_slow_fill_is_refused_after_the_delete():
    clock, fleet = make()
    fleet.load("x", 3, "old")
    fleet.read("x", "r1", fill_ms=2_000)
    clock.set(10)
    fleet.write("x", "new")
    clock.set(2_000)
    assert fleet.get("r1", "x", 0).state == "miss"
    assert [r["action"] for r in fleet.trace("x") if r["where"] == "r1"] == ["received", "refused"]


def test_the_delete_keeps_an_entry_that_is_already_new():
    clock, fleet = make(lag_ms=1_000)
    fleet.load("x", 3, "old")
    fleet.write("x", "new")
    fleet.read("x", "r1", fill_ms=0)
    clock.set(2_000)
    assert states(fleet, "x")["r1"] == ("hit", 4) and not fleet.is_wrong("r1", "x")
    assert [r["action"] for r in fleet.trace("x") if r["where"] == "r1"][-1] == "kept"


def test_version_floors_are_forgotten_after_ten_seconds():
    clock, fleet = make()
    fleet.write("x", "a")
    clock.set(20_000)
    fleet.write("y", "a")
    clock.set(21_000)
    fleet.heartbeat()
    assert list(fleet._replicas["r1"]._floors) == ["y"]


def test_a_full_replica_evicts_its_oldest_fill():
    clock, fleet = make(capacity=2)
    for i, key in enumerate(("a", "b", "c")):
        clock.set(i)
        fleet.write(key, "v")
        fleet.read(key, "r1", fill_ms=0)
    assert [states(fleet, key)["r1"][0] for key in ("a", "b", "c")] == ["miss", "hit", "hit"]
    assert fleet.trace("a")[-1]["action"] == "evicted"


@pytest.mark.parametrize("bug", BUGS)
def test_every_planted_bug_leaves_a_wrong_entry_and_its_fix_prevents_new_ones(bug):
    clock, fleet = make(lag_ms=10)

    def write_under_a_slow_fill(key):
        # Version 9 to 10, with a fill in flight on r1 and warm copies on r2 and later replicas.
        fleet.load(key, 9, "old")
        for name in fleet.replicas()[1:]:
            fleet.read(key, name, fill_ms=0)
        clock.advance(1)
        fleet.read(key, "r1", fill_ms=1_000)
        clock.advance(1)
        fleet.write(key, "new")
        clock.advance(2_000)

    fleet.plant(bug)
    if bug == "skip_new_replica":
        fleet.add_replica("r4")
    write_under_a_slow_fill("x")
    wrong = {"lost_delete": ["r2", "r3"], "stale_fill": ["r1"], "wrong_compare": ["r2", "r3"],
             "skip_new_replica": ["r4"], "torn_fill": ["r1"]}[bug]
    assert fleet.wrong_entries() == [(name, "x") for name in wrong]
    fleet.fix(bug)
    write_under_a_slow_fill("y")
    assert fleet.wrong_entries() == [(name, "x") for name in wrong], "the fix does not repair old entries"


def test_a_bug_can_be_planted_in_one_replica_only():
    clock, fleet = make()
    cached(fleet, "x")
    fleet.plant("lost_delete", "r2")
    fleet.write("x", "new")
    clock.set(1_000)
    assert fleet.wrong_entries() == [("r2", "x")]
    with pytest.raises(ValueError, match="unknown bug"):
        fleet.plant("typo")


def test_resizing_the_fleet():
    clock, fleet = make()
    fleet.add_replica("r4")
    with pytest.raises(ValueError, match="already serves"):
        fleet.add_replica("r4")
    cached(fleet, "x")
    fleet.write("x", "new")
    clock.set(1_000)
    assert states(fleet, "x")["r4"] == ("miss", None)
    fleet.remove_replica("r4")
    assert fleet.replicas() == ["r1", "r2", "r3"]
    with pytest.raises(Unreachable):
        fleet.get("r4", "x", 0)


def test_a_replica_the_relay_never_knew_can_be_removed():
    _, fleet = make()
    fleet.plant("skip_new_replica")
    fleet.add_replica("r4")
    fleet.remove_replica("r4")
    assert fleet.replicas() == fleet._relay_targets == ["r1", "r2", "r3"]


def test_what_is_down_does_not_answer():
    _, fleet = make()
    fleet.set_reachable("r2", False)
    fleet.database_up = False
    with pytest.raises(Unreachable, match="r2"):
        fleet.get("r2", "x", 0)
    with pytest.raises(Unreachable, match="database"):
        fleet.read_database("x")


def test_two_not_found_answers_are_never_wrong():
    clock, fleet = make()
    fleet.write("x", None)
    clock.set(1_000)
    fleet.read("x", "r1", fill_ms=0)
    fleet.plant("lost_delete")
    fleet.write("x", None)
    clock.set(2_000)
    assert not fleet.is_wrong("r1", "x")
