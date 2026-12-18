"""Named regressions: each test is a bug this lesson's code had, or a classic bug of the pattern, kept fixed.

Most tests run the broken variant too (it is still in the code as a switch,
for the worked examples) and show it misbehaving, so a reader can see what
the fix buys.

Author: Animesh Kumar Dubey
"""

import copy

import pytest

from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.memory import MemoryBackend, memory_store
from bank.adapters.notifiers import RecordingNotifier
from bank.adapters.payments import FakePaymentGateway, LegacyPaymentGateway, to_legacy_reference
from bank.adapters.sqlite_store import sqlite_store
from bank.adapters.store import Store
from bank.boundary import check_package
from bank.clock import FakeClock, SequentialIds
from bank.domain import BankService
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.model import Account, PayoutRequest
from bank.examples import _cross_shard, _notify_mode, _timeout_resume, _two_tellers

pytestmark = pytest.mark.regression


def test_memory_adapter_returning_live_objects_leaks_uncommitted_changes():
    """Bug: a fake that hands out its own objects lets an uncommitted change escape (and tests pass on it)."""
    for share_rows, leaked in ((True, True), (False, False)):
        store = Store([MemoryBackend(share_rows=share_rows)])
        with store() as uow:
            uow.accounts.add(Account("alice", "Alice", "USD"))
            uow.commit()
        with store() as uow:
            uow.accounts.get("alice")
            # what a careless adapter does: mutate the row it returned instead of a copy
            row = store.backends[0].get_account("alice")
            row.balance = 999
        with store() as other:
            assert (other.accounts.get("alice").balance == 999) is leaked


def test_last_writer_wins_repository_loses_an_update():
    """Bug: a repository without version checks silently drops one of two concurrent debits."""
    broken, fixed = _two_tellers(check_versions=False), _two_tellers(check_versions=True)
    assert broken["lost_update"] and broken["final_balance"] == 8_000
    assert not fixed["lost_update"] and fixed["final_balance"] == 5_000


@pytest.mark.parametrize("backend", ["memory", "sqlite"])
def test_cross_shard_commit_shard_by_shard_loses_money_on_a_conflict(backend):
    """Bug: committing each shard on its own leaves a debit without its credit when a later shard refuses."""
    assert _cross_shard(backend, atomic=False)["money_lost"] == 2_500
    assert _cross_shard(backend, atomic=True)["money_lost"] == 0


def test_notification_sent_before_commit_announces_a_transfer_that_never_happened():
    """Bug: calling the notifier inside the transaction sends texts for attempts that were rolled back."""
    assert _notify_mode(inline=True)["about_transfers_that_never_happened"] == 2
    assert _notify_mode(inline=False)["about_transfers_that_never_happened"] == 0


def test_resumed_payout_without_status_query_pays_twice():
    """Bug: a timeout is not a "no"; resending PAY without asking STAT first pays a slow payment twice."""
    assert _timeout_resume(query_first=False)["double_payout"] is True
    fixed = _timeout_resume(query_first=True)
    assert fixed["double_payout"] is False and fixed["paid_out"] == fixed["debited"]


def test_long_payout_id_is_mapped_to_a_12_character_reference():
    """Bug: payout ids like po_mxsafuuu_000001 were sent as the reference; the switch's 12-character
    field rejected them as "13 INVALID AMOUNT", which the ACL translated into a decline."""
    clock = FakeClock(0)
    switch = LegacySwitch(clock.sleep_ms, base_ms=1, tail_ms=0)
    receipt = LegacyPaymentGateway(switch).pay_out(PayoutRequest("po_mxsafuuu_000001", "acme", 100, "USD"))
    assert receipt.external_ref == "TXN0000001"
    assert switch.payments[0][1] == to_legacy_reference("po_mxsafuuu_000001")
    assert switch.call("PAY|po_mxsafuuu_000001|ACME|1.00|USD", 1_000) == "13|INVALID AMOUNT"  # the old request


def test_core_importing_sqlite3_is_caught_by_the_boundary_check(tmp_path):
    """Bug class: one convenient import in a use case and the core depends on an adapter."""
    core = tmp_path / "bank" / "domain"
    core.mkdir(parents=True)
    (core / "service.py").write_text("import json\nimport sqlite3\n")
    report = check_package(tmp_path)
    assert [(v.file, v.line, v.module) for v in report.violations] == [("bank/domain/service.py", 2, "sqlite3")]


def test_opening_balance_applied_after_add_was_lost():
    """Bug: the account was handed to the unit of work (which copies it) before the opening entry was applied."""
    store = memory_store()
    svc = BankService(store, FakePaymentGateway(), RecordingNotifier(), FakeClock(0), SequentialIds())
    svc.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    assert svc.get_account("alice")["balance"] == 10_000
    assert svc.statement("alice")[0]["amount"] == 10_000


def test_id_counter_restarting_at_1_collides_with_rows_from_the_last_run(tmp_path):
    """Bug: after a restart on the same sqlite files the id counter started at 1 again, so new rows
    collided with old ones (here: outbox event ids). Fix: every run gets its own id prefix."""

    def restart(ids):
        store = sqlite_store(directory=tmp_path)
        svc = BankService(store, FakePaymentGateway(), RecordingNotifier(), FakeClock(0), ids)
        return store, svc

    store, svc = restart(SequentialIds())
    svc.open_account(OpenAccount("a", "A", "USD", 1_000))
    svc.open_account(OpenAccount("b", "B", "USD", 0))
    first = svc.transfer(TransferMoney("a", "b", 10, "USD", "k1"))
    store.close()
    store, svc = restart(SequentialIds())
    collided = svc.transfer(TransferMoney("a", "b", 10, "USD", "k2"))
    store.close()
    store, svc = restart(SequentialIds(run="run2"))
    clean = svc.transfer(TransferMoney("a", "b", 10, "USD", "k3"))
    store.close()
    assert collided.attempts > 1  # every attempt reused an id that was already stored
    assert clean.attempts == 1 and clean.body["id"] not in (first.body["id"], collided.body["id"])


def test_duplicate_payout_racing_the_first_call_pays_twice():
    """Bug found by the real HTTP load test: a client retry that arrived while the first PAY was still in
    flight resumed the payout at once; its STAT found nothing yet, so it sent a second PAY."""

    def run(retry_pending_after_ms):
        clock = FakeClock(0)
        switch = LegacySwitch(clock.sleep_ms, base_ms=40, tail_ms=0)
        gateway = LegacyPaymentGateway(switch)
        svc = BankService(memory_store(), gateway, RecordingNotifier(), clock, SequentialIds(),
                          retry_pending_after_ms=retry_pending_after_ms)
        svc.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
        real_call, raced, started = switch.call, [], []

        def call(line, timeout_ms):
            if line.startswith("PAY") and not started:  # the duplicate arrives during the first PAY
                started.append(line)
                raced.append(svc.payout(copy.copy(cmd)))
            return real_call(line, timeout_ms)

        switch.call = call
        cmd = RequestPayout("alice", "acme", 500, "USD", "p1")
        first = svc.payout(cmd)
        return first, raced[0], len(switch.payments)

    _, _, paid = run(retry_pending_after_ms=0)
    assert paid == 2
    first, duplicate, paid = run(retry_pending_after_ms=2_000)
    assert paid == 1 and first.kind == "completed"
    assert (duplicate.kind, duplicate.code) == ("pending", "in_progress")
