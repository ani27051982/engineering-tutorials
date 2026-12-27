"""Unit tests of the core (use cases) with fast in-memory adapters and a fake clock.

No sockets, no files, no threads: these are the tests that run in well under a
millisecond each, which is the point of keeping the core free of adapters.

Author: Animesh Kumar Dubey
"""

import pytest

from bank.adapters.memory import memory_store
from bank.domain.commands import OpenAccount, RequestPayout, TransferMoney
from bank.domain.errors import (AccountExists, AccountNotFound, CurrencyMismatch, IdempotencyKeyReused, InvalidCommand,
                                TooMuchContention)
from bank.domain.model import MAX_AMOUNT
from bank.domain.service import render
from tests.conftest import Interfering, make_core

pytestmark = pytest.mark.unit


def balances(c, *ids):
    return [c.service.get_account(i)["balance"] for i in ids]


def test_open_account_records_the_opening_balance_and_rejects_a_taken_id(core):
    assert core.service.get_account("alice")["balance"] == 10_000
    assert core.service.statement("alice") == [{"n": 1, "ref": "opening", "amount": 10_000, "balance_after": 10_000}]
    with pytest.raises(AccountExists):
        core.service.open_account(OpenAccount("alice", "Someone", "USD", 1))


def test_transfer_moves_money_writes_both_ledgers_and_two_outbox_events(core):
    out = core.service.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))
    assert (out.kind, out.replayed, out.attempts) == ("completed", False, 1)
    assert balances(core, "alice", "bob") == [7_500, 3_000]
    assert core.service.statement("bob")[-1] == {"n": 2, "ref": out.body["id"], "amount": 2_500, "balance_after": 3_000}
    assert core.notifier.delivered == []  # nothing is sent inside the transaction
    sent = core.service.dispatch_notifications()
    assert sent["sent"] == 5  # 3 openings + sent + received
    texts = [n.text for n in core.notifier.delivered]
    assert f"You sent 2500 to bob ({out.body['id']}); balance 7500." in texts


def test_same_key_and_body_is_replayed_without_moving_money_again(core):
    first = core.service.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))
    again = core.service.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1", request_id="other-request"))
    assert again.replayed and again.body == first.body
    assert balances(core, "alice", "bob") == [7_500, 3_000]


def test_same_key_with_a_different_body_is_refused(core):
    core.service.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))
    with pytest.raises(IdempotencyKeyReused):
        core.service.transfer(TransferMoney("alice", "bob", 9_999, "USD", "k1"))


def test_keys_are_scoped_to_the_debited_account(core):
    core.service.transfer(TransferMoney("alice", "bob", 100, "USD", "k1"))
    out = core.service.transfer(TransferMoney("bob", "alice", 100, "USD", "k1"))
    assert not out.replayed


def test_a_rejection_is_stored_and_replayed_even_after_the_balance_changes(core):
    first = core.service.transfer(TransferMoney("bob", "alice", 5_000, "USD", "k2"))
    assert (first.kind, first.code) == ("rejected", "insufficient_funds")
    core.service.transfer(TransferMoney("alice", "bob", 9_000, "USD", "top-up"))
    again = core.service.transfer(TransferMoney("bob", "alice", 5_000, "USD", "k2"))
    assert again.replayed and again.kind == "rejected"
    assert balances(core, "bob") == [9_500]


@pytest.mark.parametrize("cmd, error", [
    (TransferMoney("alice", "carol", 100, "USD", "k"), CurrencyMismatch),
    (TransferMoney("alice", "nobody", 100, "USD", "k"), AccountNotFound),
    (TransferMoney("alice", "alice", 100, "USD", "k"), InvalidCommand),
    (TransferMoney("alice", "bob", 0, "USD", "k"), InvalidCommand),
    (TransferMoney("alice", "bob", 100, "usd", "k"), InvalidCommand),
    (TransferMoney("alice", "bob", 100, "USD", ""), InvalidCommand),
    (TransferMoney("alice", "bob", 100, ["USD"], "k"), InvalidCommand),
    (TransferMoney("alice", "bob", MAX_AMOUNT + 1, "USD", "k"), InvalidCommand),
])
def test_invalid_transfers_raise_domain_errors_and_change_nothing(core, cmd, error):
    with pytest.raises(error):
        core.service.transfer(cmd)
    assert balances(core, "alice", "bob") == [10_000, 500]


def test_a_lost_optimistic_race_is_retried_on_fresh_data():
    store = memory_store()
    c = make_core(store, uow=Interfering(store, "alice", times=0))
    c.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    c.service.open_account(OpenAccount("bob", "Bob", "USD", 0))
    c.service._uow.times = 2  # the next two commits lose the race
    out = c.service.transfer(TransferMoney("alice", "bob", 1_000, "USD", "k"))
    assert out.attempts == 3
    assert balances(c, "alice", "bob") == [10_000 + 2 - 1_000, 1_000]  # both interfering deposits kept


def test_too_much_contention_gives_up_after_max_attempts_without_moving_money():
    store = memory_store()
    c = make_core(store, uow=Interfering(store, "alice", times=0), max_attempts=3)
    c.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    c.service.open_account(OpenAccount("bob", "Bob", "USD", 0))
    c.service._uow.times = 99
    with pytest.raises(TooMuchContention):
        c.service.transfer(TransferMoney("alice", "bob", 1_000, "USD", "k"))
    assert balances(c, "bob") == [0]


def test_payout_success_debits_once_and_pays_once(core):
    out = core.service.payout(RequestPayout("alice", "acme", 1_234, "USD", "p1"))
    assert out.kind == "completed" and out.body["status"] == "succeeded"
    again = core.service.payout(RequestPayout("alice", "acme", 1_234, "USD", "p1"))
    assert again.replayed and again.body == out.body
    assert core.payments.calls == 1 and balances(core, "alice") == [10_000 - 1_234]


def test_declined_payout_is_refunded_and_the_decline_is_replayed(core):
    core.payments.decline_beneficiaries.add("blocked")
    out = core.service.payout(RequestPayout("alice", "blocked", 1_000, "USD", "p2"))
    assert (out.kind, out.code) == ("rejected", "payment_declined")
    assert balances(core, "alice") == [10_000]
    refs = [e["ref"] for e in core.service.statement("alice")]
    assert refs[-1] == f"{out.body['id']}:refund"
    assert core.service.payout(RequestPayout("alice", "blocked", 1_000, "USD", "p2")).replayed


def test_unavailable_payment_port_leaves_the_payout_pending_until_resumed(core):
    core.payments.available = False
    out = core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p3"))
    assert (out.kind, out.code) == ("pending", "fake_down")
    assert balances(core, "alice") == [9_300]  # debited, money is in flight
    core.payments.available = True
    assert core.service.resume_payouts(min_age_ms=2_000)["resumed"] == 0  # too young
    core.clock.advance(3_000)
    assert core.service.resume_payouts() == {"resumed": 1, "completed": 1, "rejected": 0,
                                                            "pending": 0}
    assert core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p3")).body["status"] == "succeeded"


def test_retry_of_a_young_pending_payout_does_not_call_the_port_again(core):
    core.payments.available = False
    core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p4"))
    calls = core.payments.calls
    core.payments.available = True
    young = core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p4"))
    assert (young.kind, young.code, young.replayed) == ("pending", "in_progress", True)
    assert core.payments.calls == calls
    core.clock.advance(3_000)
    old = core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p4"))
    assert old.kind == "completed" and core.payments.calls == calls + 1


def test_a_failed_resume_starts_a_new_claim(core):
    core.payments.available = False
    core.service.payout(RequestPayout("alice", "acme", 700, "USD", "p6"))
    core.clock.advance(3_000)
    assert core.service.resume_payouts()["pending"] == 1
    assert core.service.resume_payouts()["resumed"] == 0  # that call was only just made
    core.clock.advance(3_000)
    core.payments.available = True
    assert core.service.resume_payouts()["completed"] == 1


def test_a_transfer_may_not_push_a_balance_over_the_maximum(core):
    core.service.open_account(OpenAccount("rich", "Rich", "USD", MAX_AMOUNT))
    with pytest.raises(InvalidCommand):
        core.service.transfer(TransferMoney("alice", "rich", 1, "USD", "k"))
    assert balances(core, "alice", "rich") == [10_000, MAX_AMOUNT]


def test_payout_with_insufficient_funds_never_reaches_the_port(core):
    out = core.service.payout(RequestPayout("bob", "acme", 501, "USD", "p5"))
    assert out.code == "insufficient_funds" and core.payments.calls == 0


def test_notifier_outage_keeps_events_in_the_outbox_and_resending_is_harmless(core):
    core.notifier.available = False
    core.service.transfer(TransferMoney("alice", "bob", 1, "USD", "k"))
    assert core.service.dispatch_notifications() == {"sent": 0, "left": 5, "error": "inbox offline"}
    core.notifier.available = True
    assert core.service.dispatch_notifications()["sent"] == 5
    assert core.service.dispatch_notifications() == {"sent": 0, "left": 0, "error": None}
    assert len(core.notifier.delivered_ids()) == len(set(core.notifier.delivered_ids())) == 5


def test_notification_text_is_rendered_by_the_domain():
    from bank.domain.model import Event
    e = Event("ev1", "a", "payout.failed", {"payout": "po_1", "amount": 5, "reason": "do_not_honour"})
    assert render(e) == "Payout po_1 of 5 was declined (do_not_honour) and refunded."


def test_fingerprint_ignores_the_key_and_request_id_but_not_the_amount():
    a = TransferMoney("alice", "bob", 1, "USD", "k1", "r1")
    assert a.fingerprint() == TransferMoney("alice", "bob", 1, "USD", "k2", "r2").fingerprint()
    assert a.fingerprint() != TransferMoney("alice", "bob", 2, "USD", "k1", "r1").fingerprint()
