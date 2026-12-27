"""Properties of the virtual-clock simulation, on small configurations (a few hundred requests each).

The full tables are checked number by number by the golden test; these check
that the model behaves like a model should.

Author: Animesh Kumar Dubey
"""

from dataclasses import replace

import pytest

from bank.simulation import ShardTime, SimConfig, run

pytestmark = pytest.mark.unit

SMALL = SimConfig("small", rate_per_s=400.0, duration_s=1.0, accounts=200, hot_accounts=5)


def test_shard_time_books_the_earliest_gap_on_every_shard_at_once():
    st = ShardTime()
    assert st.reserve([0], 0.0, 10.0) == 0.0
    assert st.reserve([0], 5.0, 10.0) == 10.0
    assert st.reserve([1], 0.0, 3.0) == 0.0
    assert st.reserve([0, 1], 0.0, 2.0) == 20.0  # shard 0 is busy until 20
    assert st.reserve([1], 3.0, 4.0) == 3.0  # a gap before the two-shard booking is still usable
    assert st.busy == {0: 22.0, 1: 9.0}


def test_same_config_same_numbers():
    assert run(SMALL) == run(SMALL)


def test_money_is_conserved_and_nothing_is_paid_twice_in_every_config():
    for cfg in (SMALL, replace(SMALL, store="memory", shards=1), replace(SMALL, shards=3, add_shard_at_s=0.5)):
        r = run(cfg)
        assert r["money_conserved"] and r["double_payouts"] == 0 and r["errors"] == 0


def test_more_shards_lower_the_load_on_the_busiest_shard():
    loads = [run(replace(SMALL, rate_per_s=900.0, shards=n))["busiest_shard_load"] for n in (1, 4, 16)]
    # not 4x per step: a transfer that spans two shards holds both during its two-phase commit
    assert loads[0] > loads[1] > 2 * loads[2]


def test_an_overloaded_single_shard_queues_requests_for_workers():
    r = run(replace(SMALL, rate_per_s=1_500.0, shards=1, workers=16))
    assert r["queued_for_worker_ms"]["p99"] > 100 and r["throughput_per_s"] < 1_500


def test_rebalance_mid_run_is_reported_and_keeps_money():
    r = run(replace(SMALL, shards=3, add_shard_at_s=0.5))
    assert r["rebalance"]["slots_moved"] == 64 // 4 and r["money_conserved"]


def test_a_hanging_payment_api_without_timeout_starves_transfers_and_the_breaker_shortens_the_stall():
    base = replace(SMALL, store="memory", shards=1, rate_per_s=200.0, duration_s=3.0, payout_share=0.3,
                   workers=16, outage=(0.5, 2.0), outage_hang_ms=5_000.0)
    none = run(replace(base, payment_timeout_ms=5_000.0, breaker=False))
    guarded = run(base)
    assert none["transfer_latency_ms"]["p99"] > 1_000
    # the breaker needs ten timeouts before it opens, so transfers wait for about one timeout, not for the hang
    assert guarded["transfer_latency_ms"]["p99"] < 1_100 and guarded["breaker_rejected"] > 0
    assert none["transfer_latency_ms"]["p99"] > 2 * guarded["transfer_latency_ms"]["p99"]


def test_every_payout_is_finished_after_the_outage_and_the_drain_time_is_measured():
    r = run(replace(SMALL, store="memory", shards=1, payout_share=0.3, outage=(0.2, 1.0)))
    assert r["payouts_pending_at_end"] > 0 and r["payouts_stuck"] == 0
    assert r["payouts_drained_after_s"] > 1  # a claim has to run out before a payout is tried again


def test_resuming_without_a_status_query_pays_slow_payments_twice():
    base = replace(SMALL, store="memory", shards=1, payout_share=0.5, legacy_slow_prob=0.05, duration_s=2.0)
    assert run(base)["double_payouts"] == 0
    assert run(replace(base, query_before_retry=False))["double_payouts"] > 0
