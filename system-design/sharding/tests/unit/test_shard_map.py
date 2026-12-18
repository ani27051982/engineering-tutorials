"""Unit tests for example 6, the versioned shard map and the map service.

Author: Animesh Kumar Dubey
"""

import pytest

from sharding import ShardMap, ShardMapService, movement_report, slot_of
from sharding.shard_map import NUM_SLOTS, StaleMapVersion, hash_tag

pytestmark = pytest.mark.unit

KEYS = [f"user:{i}" for i in range(5_000)]


def test_hash_tags_put_a_tenant_in_one_slot():
    assert hash_tag("{acme}:order-7") == "acme"
    assert slot_of("{acme}:order-7") == slot_of("{acme}:invoice-9") == slot_of("acme")
    assert hash_tag("{}:x") == "{}:x"  # empty tag hashes the whole key, as in Redis
    assert 0 <= slot_of(42) < NUM_SLOTS


def test_even_map_covers_every_slot_and_spreads_keys():
    m = ShardMap.even(["a", "b", "c", "d"])
    assert m.ranges()[0] == (0, 1024, "a") and m.ranges()[-1] == (3072, 4096, "d")
    assert m.slots_owned() == {"a": 1024, "b": 1024, "c": 1024, "d": 1024}
    counts = movement_report(KEYS, m, m).after
    assert min(counts.values()) > 1_100  # about 1,250 each


def test_with_move_bumps_version_and_moves_only_that_range():
    m = ShardMap.even(["a", "b"])
    moved = m.with_move(1024, 2048, "c")
    assert moved.version == m.version + 1
    assert moved.ranges() == [(0, 1024, "a"), (1024, 2048, "c"), (2048, 4096, "b")]
    report = movement_report(KEYS, m, moved)
    assert set(report.after) == {"a", "b", "c"}
    for key in KEYS:
        if m.shard_for(key) != moved.shard_for(key):
            assert moved.shard_for(key) == "c" and 1024 <= slot_of(key) < 2048
    assert 15 < report.percent_moved < 35  # a quarter of the slots


def test_moving_a_range_back_merges_ranges():
    m = ShardMap.even(["a", "b"])
    back = m.with_move(1024, 2048, "c").with_move(1024, 2048, "a")
    assert back.ranges() == m.ranges() and back.version == m.version + 2


def test_map_rejects_bad_layouts():
    with pytest.raises(ValueError):
        ShardMap(1, (1,), ("a",))
    with pytest.raises(ValueError):
        ShardMap(1, (0, 0), ("a", "b"))
    with pytest.raises(ValueError):
        ShardMap.even(["a", "a"])


def test_publish_is_compare_and_set_on_the_version():
    service = ShardMapService(ShardMap.even(["a", "b"]))
    seen = []
    service.subscribe(seen.append)
    v2 = service.current.with_move(0, 10, "c")
    service.publish(v2, expected_version=1)
    # A second operator who also started from v1 must not overwrite v2.
    with pytest.raises(StaleMapVersion):
        service.publish(ShardMap.even(["a", "b"]).with_move(0, 10, "d"), expected_version=1)
    assert service.current is v2 and seen == [v2]
    assert [m.version for m in service.history] == [1, 2]


def test_moving_slots_in_a_slot_space_above_65536_is_refused():
    # The simple copy-the-owner-list implementation only supports up to 65,536 slots.
    m = ShardMap.even(["a", "b"], num_slots=70_000)
    assert m.shard_for_slot(69_999) == "b"
    with pytest.raises(ValueError, match="slot space too large"):
        m.with_move(0, 10, "b")
