"""Unit tests for key placement (colocated, separate, two-phase) and the replica-lag anomaly.

Author: Animesh Kumar Dubey
"""

import pytest

from idempotency import placement
from idempotency.consistency import LaggedKeyStore, duplicate_race

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("crash_at", placement.CRASH_POINTS)
def test_colocated_key_debits_once_whatever_the_crash(crash_at):
    r = placement.run("colocated", crash_at)
    assert r["debits"] == 1 and r["shards_touched"] == 1


@pytest.mark.parametrize("crash_at", placement.CRASH_POINTS)
def test_two_phase_on_separate_shards_debits_once(crash_at):
    assert placement.run("separate_two_phase", crash_at)["debits"] == 1


def test_naive_separate_key_shard_debits_twice_after_a_crash_between_commits():
    assert placement.run("separate_naive", "after_debit")["debits"] == 2
    assert placement.run("separate_naive", "after_mark")["debits"] == 1


def test_compare_covers_every_strategy_and_crash_point():
    rows = placement.compare()
    assert len(rows) == len(placement.STRATEGIES) * len(placement.CRASH_POINTS)
    with pytest.raises(ValueError):
        placement.run("nowhere", "none")


def test_check_then_insert_on_a_lagging_replica_lets_both_duplicates_run():
    race = duplicate_race(lag_ms=50, gap_ms=10)
    assert race["requests_that_ran"] == {"check_then_insert_on_replica": 2, "compare_and_set_on_primary": 1}


def test_replica_catches_up_after_the_lag():
    store = LaggedKeyStore(lag_ms=50)
    assert store.claim_check_then_insert_on_replica("k", "a", now=0)
    assert not store.claim_check_then_insert_on_replica("k", "b", now=60)
    assert duplicate_race(lag_ms=5, gap_ms=10)["requests_that_ran"]["check_then_insert_on_replica"] == 1
