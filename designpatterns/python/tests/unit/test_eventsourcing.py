"""Unit tests for Event Sourcing (microservices/eventsourcing).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.eventsourcing import (
    AccountClosed,
    AccountError,
    AccountOpened,
    AccountService,
    BankAccount,
    ConcurrencyConflictError,
    EventStore,
    MoneyDeposited,
    MoneyWithdrawn,
    RecordedEvent,
)

pytestmark = pytest.mark.unit


def service() -> tuple[EventStore, AccountService]:
    store = EventStore()
    return store, AccountService(store)


def test_store_versions_streams_and_positions_globally() -> None:
    store = EventStore()
    assert store.version("a") == 0
    assert store.append("a", 0, [AccountOpened("ann"), MoneyDeposited(5)]) == 2
    assert store.append("b", 0, [AccountOpened("bob")]) == 1
    assert [(r.stream_id, r.version, r.position) for r in store.read_all()] == [
        ("a", 1, 1), ("a", 2, 2), ("b", 1, 3)]
    assert store.read_all(2) == [RecordedEvent("b", 1, 3, AccountOpened("bob"))]
    assert store.read_stream("missing") == []


def test_append_with_wrong_expected_version_conflicts() -> None:
    store = EventStore()
    store.append("a", 0, [AccountOpened("ann")])
    with pytest.raises(ConcurrencyConflictError) as err:
        store.append("a", 0, [MoneyDeposited(1)])
    assert (err.value.stream_id, err.value.expected, err.value.actual) == ("a", 0, 1)
    with pytest.raises(ValueError):
        store.append("a", 1, [])


def test_state_is_rebuilt_by_replay() -> None:
    store, accounts = service()
    accounts.open_account("a1", "ann")
    accounts.deposit("a1", 5000)
    accounts.withdraw("a1", 1200)
    account = BankAccount.replay("a1", store.read_stream("a1"))
    assert account == BankAccount("a1", "ann", 3800, True, 3)
    assert accounts.history("a1") == ["AccountOpened", "MoneyDeposited", "MoneyWithdrawn"]


def test_commands_return_the_new_version() -> None:
    _, accounts = service()
    assert accounts.open_account("a1", "ann") == 1
    assert accounts.deposit("a1", 10) == 2
    assert accounts.withdraw("a1", 10) == 3
    assert accounts.close_account("a1") == 4


def test_no_overdraft_but_whole_balance_is_fine() -> None:
    _, accounts = service()
    accounts.open_account("a1", "ann")
    accounts.deposit("a1", 100)
    with pytest.raises(AccountError, match="insufficient"):
        accounts.withdraw("a1", 101)
    accounts.withdraw("a1", 100)
    assert accounts.balance("a1") == 0


@pytest.mark.parametrize("amount", [0, -1])
def test_amount_must_be_positive(amount: int) -> None:
    _, accounts = service()
    accounts.open_account("a1", "ann")
    with pytest.raises(AccountError):
        accounts.deposit("a1", amount)
    with pytest.raises(AccountError):
        accounts.withdraw("a1", amount)


def test_unknown_account() -> None:
    _, accounts = service()
    with pytest.raises(AccountError, match="unknown"):
        accounts.deposit("ghost", 1)
    with pytest.raises(AccountError):
        accounts.balance("ghost")
    with pytest.raises(AccountError):
        accounts.close_account("ghost")
    assert accounts.history("ghost") == []


def test_closed_account_rejects_everything() -> None:
    _, accounts = service()
    accounts.open_account("a1", "ann")
    accounts.close_account("a1")
    for command in (lambda: accounts.deposit("a1", 1), lambda: accounts.withdraw("a1", 1),
                    lambda: accounts.close_account("a1")):
        with pytest.raises(AccountError, match="closed"):
            command()
    with pytest.raises(AccountError):
        accounts.open_account("a1", "bob")
    assert accounts.balance("a1") == 0


def test_close_requires_zero_balance() -> None:
    _, accounts = service()
    accounts.open_account("a1", "ann")
    accounts.deposit("a1", 1)
    with pytest.raises(AccountError):
        accounts.close_account("a1")


def test_decisions_do_not_change_state() -> None:
    account = BankAccount("a1", "ann", 50, True, 2)
    assert account.withdraw(50) == [MoneyWithdrawn(50)]
    assert account.deposit(5) == [MoneyDeposited(5)]
    assert BankAccount("a1", "ann", 0, True, 2).close() == [AccountClosed()]
    assert account.balance_cents == 50
