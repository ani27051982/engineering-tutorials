"""Named regressions about money: a payout sent twice, accounts lost by a restart, a transfer cut in half.

Each test is a bug this lesson's code had. Races are forced, never waited for: a second caller is started from
inside the call of the first, or :class:`~bank.examples.Gate` holds both commits until both have read.

Author: Animesh Kumar Dubey
"""

import json
import os
import subprocess
import sys
import threading
from pathlib import Path

import pytest

from bank.adapters.http_api import start_workers
from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.memory import memory_store
from bank.adapters.notifiers import RecordingNotifier
from bank.adapters.payments import LegacyPaymentGateway
from bank.adapters.sqlite_store import sqlite_store
from bank.bootstrap import Config, build
from bank.clock import FakeClock, SequentialIds
from bank.domain import BankService
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.examples import Gate, _run_parties
from bank.simulation import ANTI_CORRUPTION, Simulation

pytestmark = pytest.mark.regression

ROOT = Path(__file__).resolve().parents[2]
PAYOUT = RequestPayout("alice", "acme", 500, "USD", "p1")


class Bank:
    """One pending payout that the switch has never seen (it was down), and the clock 10 s later."""

    def __init__(self):
        self.clock = FakeClock(0)
        self.switch = LegacySwitch(self.clock.sleep_ms, base_ms=40, tail_ms=0)
        self.store = memory_store()
        self.service = self.new_service(self.store)
        self.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
        self.switch.down = True
        assert self.service.payout(PAYOUT).kind == "pending"
        self.switch.down = False
        self.clock.advance(10_000)

    def new_service(self, uow, ids=""):
        gateway = LegacyPaymentGateway(self.switch, clock=self.clock)
        return BankService(uow, gateway, RecordingNotifier(), self.clock, SequentialIds(ids))

    def after_the_first(self, verb, action):
        """Run ``action`` once, between the switch's first answer to ``verb`` and the caller hearing it."""
        real_call, done = self.switch.call, []

        def call(line, timeout_ms):
            answer = real_call(line, timeout_ms)
            if line.startswith(verb) and not done:
                done.append(line)
                action()
            return answer

        self.switch.call = call


@pytest.mark.parametrize("second", ["worker", "client retry"])
def test_two_resumes_at_the_same_time_pay_once(second):
    """Bug: nothing claimed the payout, so both asked STAT, both heard "unknown", and both sent PAY."""
    bank = Bank()
    act = {"worker": bank.service.resume_payouts, "client retry": lambda: bank.service.payout(PAYOUT)}[second]
    bank.after_the_first("STAT", act)
    assert bank.service.resume_payouts(2_000)["completed"] == 1
    assert len(bank.switch.payments) == 1
    assert bank.service.get_account("alice")["balance"] == 9_500


def test_two_resumers_that_both_read_the_old_claim_pay_once():
    """The claim is a versioned write: both read the payout as resumable, one commit wins, the other backs off."""
    bank, gate = Bank(), Gate(2)
    services = [bank.new_service(gate.factory(bank.store, i), "ab"[i]) for i in range(2)]
    out = _run_parties([lambda s=s: s.payout(PAYOUT) for s in services])
    assert len(bank.switch.payments) == 1 and out[0].kind == "completed"
    assert out[1].code == "in_progress" or out[1].replayed  # it looked again before or after the winner was done


def test_resume_without_a_minimum_age_leaves_a_payout_in_flight_alone():
    """Bug: POST /admin/payouts/resume and the CLI line "resume" took payouts whose first PAY was under way."""
    clock = FakeClock(0)
    app = build(Config(legacy_base_ms=40.0, legacy_tail_ms=0.0), clock=clock)
    app.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    real_call, seen = app.switch.call, []

    def call(line, timeout_ms):
        if line.startswith("PAY") and not seen:  # the admin's resume arrives before the PAY reaches the switch
            seen.append(app.service.resume_payouts())
        return real_call(line, timeout_ms)

    app.switch.call = call
    assert app.service.payout(PAYOUT).kind == "completed"
    assert seen[0]["resumed"] == 0 and len(app.switch.payments) == 1


def test_the_worker_waits_as_long_as_the_configured_payment_timeout_demands():
    """Bug: the worker of make run resumed after a fixed 2 s, also when one call may take 5 s."""
    clock = FakeClock(0)
    app = build(Config(payment_timeout_ms=5_000.0, legacy_base_ms=0.0, legacy_tail_ms=0.0), clock=clock)
    app.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    app.switch.down = True
    app.service.payout(PAYOUT)
    app.switch.down = False
    clock.advance(4_000)  # the first call could still be under way
    rounds, resume = threading.Semaphore(0), app.service.resume_payouts

    def counted(*args, **kwargs):
        try:
            return resume(*args, **kwargs)
        finally:
            rounds.release()

    app.service.resume_payouts = counted
    stop = threading.Event()
    start_workers(app, stop, notify_every_s=0.001, resume_every_s=0.001)
    try:
        for _ in range(3):
            assert rounds.acquire(timeout=10)
        assert app.switch.calls["STAT"] == 0 and app.switch.payments == []
        clock.advance(20_000)
        for _ in range(3):
            assert rounds.acquire(timeout=10)
        assert len(app.switch.payments) == 1
    finally:
        stop.set()


def test_no_pay_is_sent_once_the_claim_has_nearly_run_out():
    """A resumer that was stopped for 10 s between STAT and PAY must not pay: somebody else may have done it."""
    bank = Bank()
    bank.after_the_first("STAT", lambda: (bank.clock.advance(10_000), bank.service.resume_payouts()))
    bank.service.resume_payouts(2_000)
    assert len(bank.switch.payments) == 1


def test_the_simulated_breaker_refuses_nothing_before_it_has_opened():
    """Bug: the simulation ran a payout to its end at once, so the breaker heard of a timeout 1 s too early
    and transfers seemed to stay at 1 ms while the switch hung."""
    sim = Simulation(ANTI_CORRUPTION[2])
    refused, allow = [], "enter" if hasattr(sim.app.breaker, "enter") else "allow"
    real = getattr(sim.app.breaker, allow)

    def watched():
        before = sim.app.breaker.rejected
        answer = real()
        if sim.app.breaker.rejected > before:
            refused.append(sim.clock.now_ms())
        return answer

    setattr(sim.app.breaker, allow, watched)
    sim.run()
    opened_at = sim.app.breaker.transitions[0][0]
    assert opened_at > 4_000 and refused and min(refused) >= opened_at


# -- the data after a restart -----------------------------------------------------------------------------------
def _app(folder, **config):
    return build(Config(store="sqlite", sqlite_dir=str(folder), payments="fake", **{"shards": 4, **config}))


def _fill(app, accounts=40):
    for i in range(accounts):
        app.service.open_account(OpenAccount(f"u{i}", f"U{i}", "USD", 1_000))
    for i in range(accounts):
        app.service.transfer(TransferMoney(f"u{i}", f"u{(i + 1) % accounts}", 100, "USD", f"k{i}"))


def _found(app, accounts=40):
    ids = [a.id for a in app.store.all_accounts()]
    assert len(ids) == len(set(ids)), "an account is on two shards"
    return sum(app.service.get_account(f"u{i}")["balance"] == 1_000 for i in range(accounts) if f"u{i}" in ids)


def test_accounts_moved_to_a_new_shard_are_found_after_a_restart(tmp_path):
    """Bug: the slot table lived in memory only; after a restart 8 of 40 accounts were not found any more, could be
    opened a second time, and their idempotency keys ran again."""
    app = _app(tmp_path)
    _fill(app)
    assert app.add_shard().accounts_moved > 0
    app.close()
    for shards in (4, 1, 5):  # what BANK_SHARDS said before, nothing at all, and the true number
        app = _app(tmp_path, shards=shards)
        assert len(app.store.backends) == 5 and _found(app) == 40
        assert all(app.service.transfer(TransferMoney(f"u{i}", f"u{(i + 1) % 40}", 100, "USD", f"k{i}")).replayed
                   for i in range(40))
        app.close()


def test_a_configuration_that_does_not_fit_the_data_is_refused(tmp_path):
    """Bug: BANK_SHARDS=4 on the files of one shard started, and most accounts were gone."""
    app = _app(tmp_path, shards=1)
    _fill(app)
    app.close()
    for wrong in ({"shards": 4}, {"shards": 1, "slots": 128}):
        with pytest.raises(ValueError):
            _app(tmp_path, **wrong)
    app = _app(tmp_path, shards=1)
    assert _found(app) == 40
    app.close()


def test_files_without_a_slot_table_are_refused_when_accounts_are_on_the_wrong_shard(tmp_path):
    app = _app(tmp_path, shards=1)
    _fill(app)
    app.store.backends[0].conn.execute("DELETE FROM store_state")  # files from before the table was saved
    app.close()
    with pytest.raises(ValueError, match="not on its shard"):
        _app(tmp_path, shards=4)


CRASH = """
import os, sys
from bank.domain.commands import OpenAccount, TransferMoney
from tests.regression.test_money_safety import _app, _fill
folder, point, order = sys.argv[1:]
app = _app(folder)
_fill(app)
def fault(at):
    if at.startswith(point):
        os._exit(9)
app.store.fault = fault
if point in ("copied", "switched"):
    app.add_shard()
src, dst = order.split(",")
app.service.transfer(TransferMoney(src, dst, 250, "USD", "crash"))
"""


def _crash(folder, point, order="u0,u1"):
    r = subprocess.run([sys.executable, "-c", CRASH, str(folder), point, order], cwd=ROOT, capture_output=True,
                       text=True, timeout=60, env={**os.environ, "PYTHONPATH": str(ROOT)})
    assert r.returncode == 9, r.stderr


@pytest.mark.parametrize("point, order", [("prepared:", "up"), ("committed:", "up"), ("committed:", "down")])
def test_a_process_killed_during_a_cross_shard_commit_leaves_no_half_transfer(tmp_path, point, order):
    """Bug: killed between the two commits, the debit stayed without its credit for ever, and a retry with the same
    key answered "completed"."""
    store = memory_store(4)
    low, high = next((f"u{i}", f"u{j}") for i in range(40) for j in range(40)
                     if store.shard_of(f"u{i}") < store.shard_of(f"u{j}"))
    src, dst = (low, high) if order == "up" else (high, low)
    _crash(tmp_path, point, f"{src},{dst}")
    app = _app(tmp_path)
    assert sum(a.balance for a in app.store.all_accounts()) == 40_000
    again = app.service.transfer(TransferMoney(src, dst, 250, "USD", "crash"))
    assert again.kind == "completed" and again.replayed is (point == "committed:")
    assert [app.service.get_account(a)["balance"] for a in (src, dst)] == [750, 1_250]
    assert [sum(e["amount"] == n for e in app.service.statement(a)) for a, n in ((src, -250), (dst, 250))] == [1, 1]
    app.close()
    app = _app(tmp_path)  # and a second restart changes nothing
    assert app.service.get_account(dst)["balance"] == 1_250
    app.close()


@pytest.mark.parametrize("point", ["copied", "switched"])
def test_a_process_killed_during_a_rebalance_keeps_every_account_once(tmp_path, point):
    _crash(tmp_path, point)
    app = _app(tmp_path)
    assert _found(app) == 40
    events = [e.id for e in app.store.read_all(lambda b: b.pending_events(1_000))]
    assert len(events) == len(set(events)) == 120
    if point == "copied":
        assert app.add_shard().accounts_moved > 0  # the copies left on the new shard are not in the way
        assert _found(app) == 40
    app.close()


def test_a_rebalance_that_fails_half_way_moves_nothing(tmp_path):
    """Bug: each source shard was copied and deleted before the next one; if a later copy failed (disk full), the
    accounts already moved could not be found, because the slot table had not changed yet."""
    app = _app(tmp_path)
    _fill(app)
    new, calls = app.new_backend(4), []
    real_import = new.import_bundle

    def import_bundle(bundle):
        calls.append(bundle)
        if len(calls) == 2:
            raise OSError("no space left on device")
        real_import(bundle)

    new.import_bundle = import_bundle
    with pytest.raises(OSError):
        app.store.add_shard(new)
    new.close()
    assert len(app.store.backends) == 4 and _found(app) == 40
    assert app.add_shard().accounts_moved > 0 and _found(app) == 40
    app.close()


def test_a_second_process_on_the_same_files_is_refused(tmp_path):
    """Bug: a second server on the same folder kept its own slot table and lost accounts the first one moved."""
    app = _app(tmp_path)
    with pytest.raises(RuntimeError, match="another process"):
        sqlite_store(4, directory=tmp_path)
    app.close()
    sqlite_store(4, directory=tmp_path).close()


def test_build_gives_every_run_its_own_ids(tmp_path):
    """Bug: only the HTTP server and the CLI asked for ids with a run prefix; build() itself started at 1 again,
    so a second run collided with stored rows, and its notifications were taken for repeats and never written."""
    ids = []
    for run in range(2):
        app = _app(tmp_path, notifier="jsonl", jsonl_path=str(tmp_path / "out" / "n.jsonl"))
        app.service.open_account(OpenAccount(f"a{run}", "A", "USD", 1_000))
        app.service.open_account(OpenAccount(f"b{run}", "B", "USD", 0))
        out = app.service.transfer(TransferMoney(f"a{run}", f"b{run}", 1, "USD", "k"))
        assert out.attempts == 1 and app.service.dispatch_notifications()["sent"] == 4
        ids.append(out.body["id"])
        app.close()
    lines = (tmp_path / "out" / "n.jsonl").read_text().splitlines()
    assert ids[0] != ids[1] and len({json.loads(line)["id"] for line in lines}) == len(lines) == 8
