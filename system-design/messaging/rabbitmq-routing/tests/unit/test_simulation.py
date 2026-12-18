"""Unit tests for the virtual-clock simulation: determinism and the properties each table must show.

Small runs are recomputed here; the full tables are read from the golden file
(``test_golden.py`` checks that file against a fresh run).

Author: Animesh Kumar Dubey
"""

import json
from pathlib import Path

import pytest

from amqp_broker.simulation import Loop, prefetch_run

pytestmark = pytest.mark.unit

GOLDEN = json.loads((Path(__file__).parents[1] / "regression" / "golden" / "load_simulation.json").read_text())


def _rows(table):
    return {r.get("name", r.get("mode", r.get("prefetch"))): r for r in GOLDEN[table]}


def test_event_loop_runs_in_time_order_and_moves_the_fake_clock():
    loop = Loop()
    seen = []
    loop.at(30, lambda: seen.append(("b", loop.clock.now_ms())))
    loop.at(10, lambda: seen.append(("a", loop.clock.now_ms())))
    loop.at(10, lambda: loop.after(5, lambda: seen.append(("a+5", loop.now))))
    loop.run(100)
    assert seen == [("a", 10), ("a+5", 15), ("b", 30)]


def test_prefetch_run_is_deterministic_and_drains_everything():
    a = prefetch_run(10, duration_s=2)
    b = prefetch_run(10, duration_s=2)
    assert a == b
    assert a["published"] > 2_000


def test_same_arrivals_for_every_prefetch_setting():
    assert len({r["published"] for r in GOLDEN["prefetch"]}) == 1


def test_prefetch_one_starves_throughput_and_unlimited_starves_fairness():
    rows = _rows("prefetch")
    one, ten, unlimited = rows[1], rows[10], rows["unlimited"]
    assert one["done_per_s_during_run"] < 0.8 * ten["done_per_s_during_run"]
    assert unlimited["slow_consumer_share"] > 4 * ten["slow_consumer_share"]
    assert unlimited["latency_ms"]["p99"] > 100 * ten["latency_ms"]["p99"]
    assert ten["max_held_by_one_consumer"] == 10


def test_crash_table_only_confirms_prevent_loss_and_redelivery_still_duplicates():
    rows = GOLDEN["crash"]
    transient, no_confirms, confirms = rows
    assert transient["lost"] > no_confirms["lost"] > confirms["lost"] == 0
    assert confirms["duplicates"] > 0  # at-least-once: consumers must be idempotent
    assert confirms["confirm_p99_ms"] is not None and no_confirms["confirm_p99_ms"] is None


def test_replicated_table_quorum_never_loses_a_confirmed_message():
    quorum, when_synced, always = GOLDEN["replicated"]
    assert quorum["lost_confirmed"] == 0 and when_synced["lost_confirmed"] == 0
    assert always["lost_confirmed"] > 0 and always["unavailable_s"] < quorum["unavailable_s"]
    assert quorum["safe_copies_before_leader_crash"] > when_synced["safe_copies_before_leader_crash"]


def test_partition_table_order_and_hot_keys():
    rows = GOLDEN["partitioning"]
    by = {r["name"]: r for r in rows}
    assert by["1 queue, 1 consumer, retry in place"]["out_of_order"] == 0
    assert by["1 queue, 8 competing consumers, requeue"]["out_of_order"] > 100
    assert by["hash, 8 queues, retry in place"]["out_of_order"] == 0
    assert by["hash, 8 queues, nack + requeue"]["out_of_order"] > 0
    assert by["hash, 4 -> 5 queues at 5 s, switch"]["out_of_order"] > 0
    assert by["hash, 4 -> 5 queues at 5 s, drain first"]["out_of_order"] == 0
    assert all(r["completed"] == r["published"] for r in rows)


def test_backpressure_table_only_bounded_modes_survive():
    rows = _rows("backpressure")
    assert rows["none"]["oom_crashes"] == 1 and rows["none"]["lost"] > 0
    for mode in ("memory alarm", "reject-publish"):
        assert rows[mode]["lost"] == 0 and rows[mode]["delivered"] == rows[mode]["published"]
        assert rows[mode]["publisher_blocked_s"] > 0
    assert rows["drop-head"]["lost"] > 0 and rows["drop-head"]["oom_crashes"] == 0
