"""In-memory persistence backend: dictionaries, one lock, copies in and out.

The fastest adapter behind the repository port and the one the core's unit
tests use. It must still behave exactly like the sqlite backend, which is
what ``tests/contract/test_repository_contract.py`` checks for both:
version checks on every update, unique keys, all-or-nothing commits, and
**copies** on every read and write. Handing out the stored object itself is
the classic in-memory adapter bug: the core changes it and the change is
"committed" without a commit
(``test_memory_adapter_returning_live_objects_leaks_uncommitted_changes``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import threading

from bank.adapters.store import ACCOUNT, COMMAND, ENTRY, EVENT, EVENT_SENT, PAYOUT, Bundle, Op, Store, new_version
from bank.domain.errors import AccountExists, ConcurrencyConflict, DuplicateCommand
from bank.domain.model import PENDING, Account, CommandRecord, Entry, Event, Payout


class MemoryBackend:
    """One shard in memory. ``share_rows=True`` reintroduces the live-object bug for a regression test."""

    kind = "memory"

    def __init__(self, name: str = "memory-0", share_rows: bool = False, check_versions: bool = True) -> None:
        """``check_versions=False`` is a last-writer-wins store, kept only to show the lost update."""
        self.name = name
        self.check_versions = check_versions
        self.lock = threading.RLock()
        self._copy = (lambda x: x) if share_rows else copy.deepcopy
        self.accounts: dict[str, Account] = {}
        self.ledger: dict[str, list[Entry]] = {}
        self.commands: dict[tuple[str, str], CommandRecord] = {}
        self.payouts: dict[tuple[str, str], Payout] = {}
        self.events: dict[str, tuple[Event, bool]] = {}
        self._prepared: tuple[list[Op], str | None] | None = None
        self._redo: str | None = None

    # -- reads (the caller holds the lock) ------------------------------------------
    def get_account(self, account_id: str) -> Account | None:
        account = self.accounts.get(account_id)
        return self._copy(account) if account else None

    def entries(self, account_id: str) -> list[Entry]:
        return list(self.ledger.get(account_id, []))

    def get_command(self, scope: str, key: str) -> CommandRecord | None:
        record = self.commands.get((scope, key))
        return self._copy(record) if record else None

    def get_payout(self, account_id: str, payout_id: str) -> Payout | None:
        payout = self.payouts.get((account_id, payout_id))
        return self._copy(payout) if payout else None

    def pending_payouts(self, limit: int) -> list[Payout]:
        rows = sorted((p for p in self.payouts.values() if p.status == PENDING), key=lambda p: (p.updated_ms, p.id))
        return [self._copy(p) for p in rows[:limit]]

    def pending_events(self, limit: int) -> list[Event]:
        rows = sorted((e for e, sent in self.events.values() if not sent), key=lambda e: (e.created_ms, e.id))
        return rows[:limit]

    def account_ids(self) -> list[str]:
        return sorted(self.accounts)

    # -- two-phase commit (the caller holds the lock) ------------------------------
    def prepare(self, ops: list[Op], redo: str | None = None) -> None:
        """Check every op against the committed state (and earlier ops of the batch); change nothing.

        ``redo`` is the redo record of the other shards' writes, stored by the same commit.
        """
        new_accounts, new_entries, new_commands, new_payouts, new_events = set(), set(), set(), set(), set()
        for op in ops:
            row = op.row
            if op.kind == ACCOUNT:
                if op.expected is None:
                    if row.id in self.accounts or row.id in new_accounts:
                        raise AccountExists(row.id)
                    new_accounts.add(row.id)
                elif row.id not in self.accounts or (self.check_versions
                                                     and self.accounts[row.id].version != op.expected):
                    raise ConcurrencyConflict(f"account {row.id} changed since it was read")
            elif op.kind == ENTRY:
                key = (row.account_id, row.n)
                if self.check_versions and (any(e.n == row.n for e in self.ledger.get(row.account_id, []))
                                            or key in new_entries):
                    raise ConcurrencyConflict(f"ledger line {key} already exists")
                new_entries.add(key)
            elif op.kind == COMMAND:
                key = (row.scope, row.key)
                if op.expected is None:
                    if key in self.commands or key in new_commands:
                        raise DuplicateCommand(f"{key} already has a result")
                    new_commands.add(key)
                elif key not in self.commands or self.commands[key].version != op.expected:
                    raise ConcurrencyConflict(f"command {key} changed since it was read")
            elif op.kind == PAYOUT:
                key = (row.account_id, row.id)
                if op.expected is None:
                    if key in self.payouts or key in new_payouts:
                        raise ConcurrencyConflict(f"payout {row.id} already exists")
                    new_payouts.add(key)
                elif key not in self.payouts or self.payouts[key].version != op.expected:
                    raise ConcurrencyConflict(f"payout {row.id} changed since it was read")
            elif op.kind == EVENT:
                if row.id in self.events or row.id in new_events:
                    raise ConcurrencyConflict(f"event {row.id} already exists")
                new_events.add(row.id)
        self._prepared = list(ops), redo

    def commit_prepared(self) -> None:
        """Apply the prepared ops (they were all checked, so nothing here can fail)."""
        ops, redo = self._prepared or ([], None)
        self._redo = redo or self._redo
        for op in ops:
            row = copy.deepcopy(op.row)
            if op.kind == ACCOUNT:
                row.version = new_version(row, op.expected)
                self.accounts[row.id] = row
            elif op.kind == ENTRY:
                self.ledger.setdefault(row.account_id, []).append(row)
            elif op.kind == COMMAND:
                row.version = new_version(row, op.expected)
                self.commands[(row.scope, row.key)] = row
            elif op.kind == PAYOUT:
                row.version = new_version(row, op.expected)
                self.payouts[(row.account_id, row.id)] = row
            elif op.kind == EVENT:
                self.events[row.id] = (row, False)
            elif op.kind == EVENT_SENT and row.id in self.events:
                self.events[row.id] = (self.events[row.id][0], True)
        self._prepared = None

    def abort(self) -> None:
        """Drop the prepared ops."""
        self._prepared = None

    def redo(self) -> str | None:
        """The redo record of the last cross-shard commit that started on this shard."""
        return self._redo

    # -- rebalancing (the caller holds the lock) -----------------------------------
    def load_topology(self) -> dict | None:
        """Nothing in memory outlives the process, so there is no saved slot table to find."""
        return None

    def save_topology(self, topology: dict) -> None:
        """Nothing to keep: the router of the running store has the table."""

    def export_accounts(self, ids: list[str]) -> Bundle:
        wanted = set(ids)
        return Bundle(
            accounts=[copy.deepcopy(self.accounts[a]) for a in ids],
            entries=[e for a in ids for e in self.ledger.get(a, [])],
            commands=[copy.deepcopy(r) for k, r in sorted(self.commands.items()) if k[0] in wanted],
            payouts=[copy.deepcopy(p) for k, p in sorted(self.payouts.items()) if k[0] in wanted],
            events=[(e, sent) for _, (e, sent) in sorted(self.events.items()) if e.account_id in wanted])

    def import_bundle(self, bundle: Bundle) -> None:
        for a in bundle.accounts:
            self.accounts[a.id] = copy.deepcopy(a)
        for e in bundle.entries:
            self.ledger.setdefault(e.account_id, []).append(e)
        for r in bundle.commands:
            self.commands[(r.scope, r.key)] = copy.deepcopy(r)
        for p in bundle.payouts:
            self.payouts[(p.account_id, p.id)] = copy.deepcopy(p)
        for e, sent in bundle.events:
            self.events[e.id] = (e, sent)

    def delete_accounts(self, ids: list[str]) -> None:
        wanted = set(ids)
        for a in ids:
            self.accounts.pop(a, None)
            self.ledger.pop(a, None)
        self.commands = {k: v for k, v in self.commands.items() if k[0] not in wanted}
        self.payouts = {k: v for k, v in self.payouts.items() if k[0] not in wanted}
        self.events = {k: v for k, v in self.events.items() if v[0].account_id not in wanted}

    def close(self) -> None:
        """Nothing to close."""


def memory_store(shards: int = 1, slots: int = 64, atomic: bool = True, share_rows: bool = False) -> Store:
    """The in-memory adapter (``shards > 1``: sharded by account id)."""
    return Store([MemoryBackend(f"memory-{i}", share_rows) for i in range(shards)], slots=slots, atomic=atomic)
