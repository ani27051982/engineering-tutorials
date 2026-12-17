"""Unit tests for consumer-side idempotency: dedupe windows and conditional updates.

Author: Animesh Kumar Dubey
"""

import pytest

from idempotency.clock import FakeClock
from idempotency.consumer import (
    ConditionalUpdateConsumer,
    DedupeWindowConsumer,
    Message,
    NaiveConsumer,
    compare,
    deliveries,
)

pytestmark = pytest.mark.unit

M1 = Message("m1", "a", 1, 10)
M2 = Message("m2", "a", 2, 5)


def test_naive_consumer_applies_duplicates():
    c = NaiveConsumer(FakeClock(0))
    c.handle(M1)
    c.handle(M1)
    assert c.balances == {"a": 20}


def test_dedupe_window_skips_duplicates_inside_the_window_only():
    clock = FakeClock(0)
    c = DedupeWindowConsumer(clock, window_ms=1_000)
    assert c.handle(M1) == "applied"
    clock.advance(999)
    assert c.handle(M1) == "duplicate"
    clock.advance(1)
    assert c.handle(M1) == "applied"  # forgotten: applied twice
    assert c.balances == {"a": 20}


def test_conditional_update_ignores_duplicates_and_waits_for_gaps():
    c = ConditionalUpdateConsumer(FakeClock(0))
    assert c.handle(M2) == "early"
    assert c.handle(M1) == "applied"
    assert c.handle(M1) == "duplicate"
    assert c.handle(M2) == "applied"
    assert c.handle(M2) == "duplicate"
    assert c.balances == {"a": 15} and c.max_rows == 1


def test_deliveries_are_seeded_and_contain_late_duplicates():
    a, b = deliveries(seed=3), deliveries(seed=3)
    assert a == b
    first = {}
    late = 0
    for t, m in a:
        if m.message_id in first and t - first[m.message_id] > 600_000:
            late += 1
        first.setdefault(m.message_id, t)
    assert late > 0


def test_compare_ranks_the_consumers():
    rows = {r["consumer"]: r for r in compare()["consumers"]}
    assert rows["naive (no dedupe)"]["double_effects"] == compare()["duplicates"]
    assert rows["dedupe table, window 10 s"]["double_effects"] > rows["dedupe table, window 5 min"]["double_effects"]
    assert rows["dedupe table, window 1 h"]["double_effects"] == 0
    cond = rows["conditional update on the account's sequence"]
    assert cond["double_effects"] == 0 and cond["balances_correct"]
    assert cond["max_rows"] < rows["dedupe table, window 1 h"]["max_rows"]
