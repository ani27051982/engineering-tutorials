"""Unit tests of slot routing, rebalancing, the in-process two-phase commit, and the metrics registry.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from bank.adapters.memory import memory_store
from bank.adapters.sharding import SlotRouter, slot_of
from bank.domain.commands import OpenAccount, TransferMoney
from bank.domain.errors import ConcurrencyConflict, InvalidCommand
from bank.metrics import Registry, log_event, nearest_rank, parse_prometheus_text
from tests.conftest import make_core

pytestmark = pytest.mark.unit


def test_slot_of_is_stable_and_spreads_accounts():
    assert slot_of("acc-007", 64) == slot_of("acc-007", 64)
    counts = [0] * 64
    for i in range(6_400):
        counts[slot_of(f"acc-{i}", 64)] += 1
    assert min(counts) > 60 and max(counts) < 150


def test_adding_a_shard_moves_only_its_fair_share_from_the_fullest_shards():
    router = SlotRouter(64, 4)
    moves = router.plan_add_shard(4)
    assert len(moves) == 64 // 5 == 12
    router.assign({slot: 4 for slot in moves})
    sizes = sorted(len(router.slots_of(s)) for s in range(5))
    assert sizes == [12, 13, 13, 13, 13] and router.epoch == 1
    assert SlotRouter(64, 4).plan_add_shard(4) == moves  # deterministic


def test_router_needs_a_slot_per_shard():
    with pytest.raises(ValueError):
        SlotRouter(2, 3)


def test_a_shard_that_would_get_no_slot_is_refused():
    c = make_core(memory_store(4, slots=4))
    with pytest.raises(InvalidCommand):
        c.store.add_shard(type(c.store.backends[0])("memory-4"))
    assert len(c.store.backends) == 4


def _bank(shards=4, accounts=40):
    c = make_core(memory_store(shards))
    for i in range(accounts):
        c.service.open_account(OpenAccount(f"acc-{i:02d}", f"Owner {i}", "USD", 1_000))
    for i in range(accounts):
        c.service.transfer(TransferMoney(f"acc-{i:02d}", f"acc-{(i * 7 + 3) % accounts:02d}", 10 + i, "USD", f"k{i}"))
    return c


def test_rebalance_moves_whole_accounts_with_every_row_and_keeps_money_and_keys():
    c = _bank()
    before = {f"acc-{i:02d}": c.service.statement(f"acc-{i:02d}") for i in range(40)}
    report = c.store.add_shard(type(c.store.backends[0])("memory-4"))
    assert report.slots_moved == 12 and report.accounts_moved > 0 and sum(report.accounts_per_shard) == 40
    assert {a: c.service.statement(a) for a in before} == before
    assert sum(a.balance for a in c.store.all_accounts()) == 40_000
    assert all(c.service.transfer(TransferMoney(f"acc-{i:02d}", f"acc-{(i * 7 + 3) % 40:02d}", 10 + i, "USD",
                                                f"k{i}")).replayed for i in range(40))


def test_cross_shard_commit_is_all_or_nothing_when_a_later_shard_refuses():
    c = make_core(memory_store(4))
    store = c.store
    src, dst = next((f"a{i}", f"b{i}") for i in range(100)
                    if store.shard_of(f"a{i}") < store.shard_of(f"b{i}"))
    c.service.open_account(OpenAccount(src, "S", "USD", 1_000))
    c.service.open_account(OpenAccount(dst, "D", "USD", 0))
    with store() as uow:
        a, b = uow.accounts.get(src), uow.accounts.get(dst)
        uow.accounts.append_entry(a.apply(-100, "t", 0))
        uow.accounts.append_entry(b.apply(100, "t", 0))
        uow.accounts.save(a)
        uow.accounts.save(b)
        # someone else changes the destination first: its shard refuses at prepare time
        with store() as other:
            d = other.accounts.get(dst)
            other.accounts.append_entry(d.apply(5, "deposit", 0))
            other.accounts.save(d)
            other.commit()
        with pytest.raises(ConcurrencyConflict):
            uow.commit()
    assert c.service.get_account(src)["balance"] == 1_000
    assert c.service.get_account(dst)["balance"] == 5


def test_histogram_quantiles_are_exact_per_label_set():
    reg = Registry()
    h = reg.histogram("port_call_duration_seconds", "x", ("port",))
    for i in range(1, 101):
        h.observe(i / 1000, port="repository")
    h.observe(2.0, port="payments")
    assert h.quantile(0.5, port="repository") == 0.05
    assert h.quantile(0.99, port="repository") == 0.099
    assert h.count(port="payments") == 1 and h.quantile(0.99, port="notifier") == 0.0
    series = parse_prometheus_text(reg.expose())
    assert series['port_call_duration_seconds_count{port="repository"}'] == 100
    assert series['port_call_duration_seconds_quantile{port="payments",quantile="0.99"}'] == 2.0
    assert series['port_call_duration_seconds_bucket{port="repository",le="+Inf"}'] == 100


def test_counters_and_callback_gauges_expose_labels():
    reg = Registry()
    reg.counter("bank_commands_total", "x", ("command", "result")).inc(command="transfer", result="completed")
    reg.gauge("bank_shard_accounts", "x", ("shard",), fn=lambda: {("0",): 3, ("1",): 4})
    series = parse_prometheus_text(reg.expose())
    assert series['bank_commands_total{command="transfer",result="completed"}'] == 1
    assert series['bank_shard_accounts{shard="1"}'] == 4


def test_duplicate_metric_names_are_refused():
    reg = Registry()
    reg.counter("a_total", "x")
    with pytest.raises(ValueError):
        reg.counter("a_total", "x")


def test_nearest_rank():
    assert nearest_rank([], 0.5) == 0.0
    assert nearest_rank([3, 1, 2], 0.5) == 2
    assert nearest_rank(list(range(1, 101)), 0.99) == 99


def test_log_lines_are_json_with_event_and_request_id_first(caplog):
    logger = logging.getLogger("bank.test")
    with caplog.at_level(logging.INFO, logger="bank.test"):
        line = log_event(logger, "port_call", "req-1", port="payments", duration_ms=3.5)
    assert list(json.loads(line)) == ["event", "request_id", "duration_ms", "port"]
    assert caplog.records[0].getMessage() == line
