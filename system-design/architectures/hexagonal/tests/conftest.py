"""Shared fixtures: the core wired to fast fakes, and a store that loses one optimistic race on demand.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

import pytest

from bank.adapters.memory import memory_store
from bank.adapters.notifiers import RecordingNotifier
from bank.adapters.payments import FakePaymentGateway
from bank.adapters.store import Store
from bank.clock import FakeClock, SequentialIds
from bank.domain import BankService
from bank.domain.commands import OpenAccount


@dataclass
class Core:
    """The core with in-memory adapters: what a unit test drives."""

    service: BankService
    store: Store
    payments: FakePaymentGateway
    notifier: RecordingNotifier
    clock: FakeClock


def make_core(store: Store | None = None, uow=None, **kwargs) -> Core:
    store = store or memory_store()
    clock = FakeClock(1_000)
    payments, notifier = FakePaymentGateway(), RecordingNotifier()
    service = BankService(uow or store, payments, notifier, clock, SequentialIds(), **kwargs)
    return Core(service, store, payments, notifier, clock)


@pytest.fixture
def core() -> Core:
    c = make_core()
    c.service.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    c.service.open_account(OpenAccount("bob", "Bob", "USD", 500))
    c.service.open_account(OpenAccount("carol", "Carol", "EUR", 0))
    return c


class Interfering:
    """A unit-of-work factory whose next ``times`` commits are beaten by a 1-unit deposit to ``account``.

    That is exactly what another server thread committing first looks like to the core.
    """

    def __init__(self, store: Store, account: str, times: int) -> None:
        self.store, self.account, self.times, self.interfered = store, account, times, 0

    def __call__(self):
        uow = self.store()
        commit = uow.commit

        def commit_after_someone_else():
            if self.times > 0 and uow.ops():
                self.times -= 1
                self.interfered += 1
                with self.store() as other:
                    acct = other.accounts.get(self.account)
                    other.accounts.append_entry(acct.apply(1, f"interference-{self.interfered}", 0))
                    other.accounts.save(acct)
                    other.commit()
            commit()

        uow.commit = commit_after_someone_else
        return uow
