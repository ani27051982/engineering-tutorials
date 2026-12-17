"""Unit tests for the virtual-clock simulation (small runs, so they stay fast).

Author: Animesh Kumar Dubey
"""

import pytest

from idempotency.simulation import SimConfig, Simulation, correctness_configs, partition_configs

pytestmark = pytest.mark.unit

SMALL = dict(rate_per_s=200.0, duration_s=5.0, offline_prob=0.02, offline_max_ms=120_000)


def run(**kw):
    return Simulation(SimConfig("t", **{**SMALL, **kw})).run()


def test_keys_remove_every_double_effect_that_retries_cause():
    without = run(use_keys=False)
    with_keys = run()
    assert without["double_effects"] > 0
    assert with_keys["double_effects"] == 0 and with_keys["stuck_debited_unsent"] == 0
    assert with_keys["replays"] > 0 and with_keys["intents"] == without["intents"]


def test_ttl_shorter_than_the_retry_horizon_brings_double_effects_back():
    r = run(ttl_ms=30_000)
    assert r["double_effects"] > 0 and r["keys_expired"] > 0


def test_without_the_worker_abandoned_requests_stay_debited():
    r = run(recovery_worker=False, abandon_prob=0.3, crash_prob=0.03)
    assert r["stuck_debited_unsent"] > 0
    assert run(abandon_prob=0.3, crash_prob=0.03)["stuck_debited_unsent"] == 0


def test_simulation_is_deterministic():
    assert run() == run()


def test_more_shards_lower_the_busiest_shard_until_the_hot_client_dominates():
    one = run(shards=1, hot_share=0.3)["busiest_shard_utilisation"]
    four = run(shards=4, hot_share=0.3)["busiest_shard_utilisation"]
    split = run(shards=4, hot_share=0.3, hot_split=8)["busiest_shard_utilisation"]
    assert one > four > split


def test_load_shedding_keeps_an_overloaded_shard_useful():
    # 20% over capacity: after about 7 s the queue passes the client timeout and retries pile up.
    base = dict(shards=1, rate_per_s=1_000.0, duration_s=8.0, tx_ms=0.3, offline_prob=0.0)
    storm = run(**base)
    shed = run(shed_queue_ms=100, **base)
    assert storm["attempts_per_intent"] > 2 * shed["attempts_per_intent"]
    assert storm["gave_up"] > 10 * shed["gave_up"]
    assert shed["double_effects"] == storm["double_effects"] == 0


def test_config_tables_have_the_documented_rows():
    assert [c.use_keys for c in correctness_configs()] == [False, True, True, True]
    assert [c.shards for c in partition_configs()] == [1, 1, 4, 16, 16]
