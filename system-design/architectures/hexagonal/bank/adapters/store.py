"""The persistence adapter behind the ``UnitOfWork`` port: buffering, routing, atomic commit.

A :class:`Store` turns one or more **backends** (an in-memory backend from
:mod:`bank.adapters.memory`, or a sqlite3 backend from
:mod:`bank.adapters.sqlite_store`) into the unit-of-work factory the core
asks for. With one backend it is the plain in-memory or sqlite adapter; with
several it is the sharded adapter, routing every row by its account id.

What a unit of work does (the same for every backend):

* **Reads** go to the backend that owns the account and return copies, so a
  change the core makes is invisible to everyone until it is committed.
* **Writes** are buffered as operations. Each one remembers the version the
  row had when this unit of work read it.
* **commit** groups the operations by shard and applies them all or none.
  Each backend checks every version it is given (``UPDATE ... WHERE
  version = ?``); a mismatch raises :class:`ConcurrencyConflict` and the
  core retries the command on fresh data. That is optimistic concurrency.

Across shards the commit is a two-phase commit inside one process: lock the
shards in index order (no deadlock), ``prepare`` each (checks run, sqlite
statements execute inside an open transaction), then ``commit_prepared``
each. If any prepare fails, every prepared shard is aborted.

What if the process dies between two ``commit_prepared`` calls? The first
shard's transaction also carries a **redo record**: the writes of the other
shards. So the first commit decides for all of them, and :meth:`Store.recover`
(at start, or before the next commit after a failed one) writes what is
missing. It needs no "done" flag: every write checks a version or a unique
key, so writing something that did arrive is refused and changes nothing.
One record per shard is enough, because a shard's lock is held until the
whole commit is over. ``atomic=False`` commits shard by shard, the naive
version, so a test can show what it breaks.

Rebalancing (:meth:`Store.add_shard`, :meth:`Store.move_slots`) moves whole
slots with every row they own while holding all shard locks, then bumps the
router epoch. A unit of work that read before the move and commits after it
is routed to the new shard, and the version check there still protects it.
The order is copy, save the slot table (in shard 0), delete the old copies,
so a crash at any point leaves every account on the shard the saved table
names; leftovers of the other copy are deleted at the next start. The saved
table, not the configuration, says where the data is after a restart.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import json
import threading
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import asdict, dataclass, field
from typing import Any

from bank.adapters.sharding import SlotRouter, slot_of
from bank.domain.errors import AccountExists, ConcurrencyConflict, DuplicateCommand, InvalidCommand
from bank.domain.model import Account, CommandRecord, Entry, Event, Payout

ACCOUNT, ENTRY, COMMAND, PAYOUT, EVENT, EVENT_SENT = "account", "entry", "command", "payout", "event", "event_sent"


@dataclass(frozen=True)
class Op:
    """One buffered write. ``expected`` is the version read (None for an insert)."""

    kind: str
    route: str
    row: Any
    expected: int | None = None


_ROW = {ACCOUNT: Account, ENTRY: Entry, COMMAND: CommandRecord, PAYOUT: Payout, EVENT: Event, EVENT_SENT: Event}


def dump_ops(ops: list[Op]) -> str:
    """The redo record of a cross-shard commit: buffered writes as JSON."""
    return json.dumps([[op.kind, op.route, asdict(op.row), op.expected] for op in ops])


def load_ops(text: str) -> list[Op]:
    """The writes in a redo record."""
    return [Op(kind, route, _ROW[kind](**row), expected) for kind, route, row, expected in json.loads(text)]


@dataclass
class Bundle:
    """Every row owned by a set of accounts, as moved by a rebalance."""

    accounts: list[Account] = field(default_factory=list)
    entries: list[Entry] = field(default_factory=list)
    commands: list[CommandRecord] = field(default_factory=list)
    payouts: list[Payout] = field(default_factory=list)
    events: list[tuple[Event, bool]] = field(default_factory=list)

    def rows(self) -> int:
        """Total rows in the bundle."""
        return (len(self.accounts) + len(self.entries) + len(self.commands) + len(self.payouts)
                + len(self.events))


def new_version(row: Any, expected: int | None) -> int:
    """The version to store: at least one more than the version read, never less than the domain's."""
    return max(row.version, 1 if expected is None else expected + 1)


@dataclass
class RebalanceReport:
    """What a rebalance moved."""

    slots_moved: int
    accounts_moved: int
    rows_moved: int
    shards: int
    accounts_per_shard: list[int]


def open_backends(make: Callable[[int], Any], shards: int) -> list:
    """Open shard 0, 1, ... with ``make``; data that is already there says how many there are.

    A shard added while the service ran is not in its configuration, so after a restart the saved count
    wins over a smaller ``shards``. A larger one is refused: only :meth:`Store.add_shard` moves the rows.
    """
    backends = [make(0)]
    try:
        saved = backends[0].load_topology()
        if saved is not None and shards > saved["shards"]:
            raise ValueError(f"the data has {saved['shards']} shards, not {shards}; add one while the service runs")
        for i in range(1, shards if saved is None else saved["shards"]):
            backends.append(make(i))
    except BaseException:
        for b in backends:
            b.close()
        raise
    return backends


class Store:
    """The repository adapter: a unit-of-work factory over one or more backends."""

    def __init__(self, backends: list, slots: int = 64, atomic: bool = True, name: str | None = None) -> None:
        """``backends`` are shard 0, 1, ... (:func:`open_backends`); ``slots`` fixes the routing granularity
        for good. Loads the slot table saved in shard 0 and finishes whatever a crash left half done."""
        self.backends = list(backends)
        self.router = SlotRouter(slots, len(self.backends))
        self.atomic = atomic
        self.kind = self.backends[0].kind
        self.name = name or (self.kind if len(self.backends) == 1 else f"sharded-{self.kind}")
        #: Test hook: called at "prepared:<shard>" (atomic mode) and "committed:<shard>" points of a commit,
        #: and at "copied" and "switched" of a rebalance.
        self.fault: Callable[[str], None] | None = None
        self._topology = threading.Lock()
        self._unfinished = False  # a commit reached its first shard but not all of them
        try:
            self._load_topology()
            self.recover()
        except BaseException:
            self.close()
            raise

    # -- factory ----------------------------------------------------------------
    def __call__(self) -> StoreUnitOfWork:
        """Open a unit of work (the store itself is the core's ``UnitOfWorkFactory``)."""
        return StoreUnitOfWork(self)

    # -- routing ----------------------------------------------------------------
    def shard_of(self, account_id: str) -> int:
        """Current shard index of an account."""
        return self.router.shard_of(account_id)

    def read(self, account_id: str, fn: Callable[[Any], Any]) -> Any:
        """Run ``fn(backend)`` on the account's shard; retried if a rebalance moved it meanwhile."""
        while True:
            epoch = self.router.epoch
            backend = self.backends[self.router.shard_of(account_id)]
            with backend.lock:
                if self.router.epoch == epoch:
                    return fn(backend)

    def read_all(self, fn: Callable[[Any], list]) -> list:
        """Concatenate ``fn(backend)`` over every shard."""
        out: list = []
        for backend in list(self.backends):
            with backend.lock:
                out.extend(fn(backend))
        return out

    # -- commit -----------------------------------------------------------------
    def commit(self, ops: list[Op]) -> None:
        """Apply ``ops`` atomically (one shard: one local transaction; several: in-process 2PC)."""
        while True:
            epoch = self.router.epoch
            groups: dict[int, list[Op]] = {}
            for op in ops:
                groups.setdefault(self.router.shard_of(op.route), []).append(op)
            order = sorted(groups)
            backends = [self.backends[i] for i in order]
            if not self.atomic:
                if self._commit_one_by_one(order, groups, epoch):
                    return
                continue
            if self._unfinished:
                self.recover()
            for b in backends:
                b.lock.acquire()
            try:
                if self.router.epoch != epoch or self._unfinished:
                    continue  # a rebalance moved slots, or a commit broke off, before we had the locks
                # Marking events as sent needs no redo record: an unmarked one is sent again and deduplicated.
                others = [op for i in order[1:] for op in groups[i] if op.kind != EVENT_SENT]
                prepared = []
                try:
                    for i, b in zip(order, backends):
                        b.prepare(groups[i], dump_ops(others) if others and i == order[0] else None)
                        prepared.append(b)
                        if self.fault:
                            self.fault(f"prepared:{i}")
                except BaseException:
                    for b in prepared:
                        b.abort()
                    raise
                try:
                    for i, b in zip(order, backends):
                        b.commit_prepared()
                        prepared.remove(b)
                        if self.fault:
                            self.fault(f"committed:{i}")
                except BaseException:
                    # After the first commit the decision stands: the next commit starts with recover().
                    if 0 < len(prepared) < len(backends):
                        self._unfinished = True
                    for b in prepared:
                        b.abort()
                    raise
                return
            finally:
                for b in reversed(backends):
                    b.lock.release()

    def _commit_one_by_one(self, order: list[int], groups: dict[int, list[Op]], epoch: int) -> bool:
        """The naive cross-shard commit: each shard commits on its own (a later failure cannot undo it)."""
        for i in order:
            b = self.backends[i]
            with b.lock:
                if self.router.epoch != epoch:
                    return False
                b.prepare(groups[i])
                b.commit_prepared()
                if self.fault:
                    self.fault(f"committed:{i}")
        return True

    # -- recovery ---------------------------------------------------------------
    def recover(self) -> int:
        """Finish cross-shard commits that stopped after their first shard; returns how many shards were behind."""
        with self._all_locked() as backends:
            finished = 0
            for redo in [b.redo() for b in backends]:
                groups: dict[int, list[Op]] = {}
                for op in load_ops(redo) if redo else []:
                    groups.setdefault(self.router.shard_of(op.route), []).append(op)
                for i, ops in sorted(groups.items()):
                    try:
                        backends[i].prepare(ops)
                    except (AccountExists, ConcurrencyConflict, DuplicateCommand):
                        continue  # this shard did commit: its rows have moved on
                    backends[i].commit_prepared()
                    finished += 1
            self._unfinished = False
            return finished

    @contextmanager
    def _all_locked(self) -> Iterator[list]:
        """Hold the lock of every shard, taken in index order like a commit does."""
        backends = list(self.backends)
        for b in backends:
            b.lock.acquire()
        try:
            yield backends
        finally:
            for b in reversed(backends):
                b.lock.release()

    # -- rebalancing ------------------------------------------------------------
    def _load_topology(self) -> None:
        saved = self.backends[0].load_topology()
        if saved is not None:
            if len(saved["owner"]) != self.router.slots or saved["shards"] != len(self.backends):
                raise ValueError(f"the data has {len(saved['owner'])} slots on {saved['shards']} shards, "
                                 f"not {self.router.slots} on {len(self.backends)}")
            self.router.owner = list(saved["owner"])
        for i, b in enumerate(self.backends):
            strays = [a for a in b.account_ids() if self.router.shard_of(a) != i]
            if strays and saved is None:
                raise ValueError(f"account {strays[0]} is not on its shard: were these files made with another "
                                 "number of shards or slots?")
            if strays:  # copies left behind by a rebalance that did not finish
                b.delete_accounts(strays)
        if saved is None:
            self._save_topology(self.router.owner)

    def _save_topology(self, owner: list[int]) -> None:
        self.backends[0].save_topology({"shards": len(self.backends), "owner": owner})

    def add_shard(self, backend) -> RebalanceReport:
        """Add an empty backend and move it its fair share of slots from the fullest shards."""
        with self._topology:
            new = len(self.backends)
            moves = self.router.plan_add_shard(new)
            if not moves:
                raise InvalidCommand(f"{self.router.slots} slots cannot be spread over {new + 1} shards")
            self.backends.append(backend)
            try:
                return self._move({slot: new for slot in moves})
            except BaseException:
                if new not in self.router.owner:  # nothing points at it: the table did not change
                    self.backends.remove(backend)
                raise

    def move_slots(self, slots: dict[int, int]) -> RebalanceReport:
        """Move chosen slots to chosen shards (for example a hot account's slot to its own shard)."""
        with self._topology:
            return self._move({s: t for s, t in slots.items() if self.router.owner[s] != t})

    def _move(self, target: dict[int, int]) -> RebalanceReport:
        with self._all_locked() as backends:
            if self._unfinished:
                self.recover()
            accounts = rows = 0
            by_source: dict[tuple[int, int], list[int]] = {}
            for slot, dst in target.items():
                by_source.setdefault((self.router.owner[slot], dst), []).append(slot)
            copied: list[tuple[int, int, list[str]]] = []
            try:
                for (src, dst), slots in sorted(by_source.items()):
                    wanted = set(slots)
                    ids = [a for a in backends[src].account_ids() if slot_of(a, self.router.slots) in wanted]
                    bundle = backends[src].export_accounts(ids)
                    leftovers = sorted(set(ids) & set(backends[dst].account_ids()))
                    if leftovers:  # copies an earlier move could not delete
                        backends[dst].delete_accounts(leftovers)
                    backends[dst].import_bundle(bundle)
                    copied.append((src, dst, ids))
                    accounts += len(ids)
                    rows += bundle.rows()
                if self.fault:
                    self.fault("copied")
                self._save_topology([target.get(s, o) for s, o in enumerate(self.router.owner)])
            except BaseException:
                for _, dst, ids in copied:  # the old table still stands: take the copies back
                    backends[dst].delete_accounts(ids)
                raise
            self.router.assign(target)
            if self.fault:
                self.fault("switched")
            for src, _, ids in copied:
                backends[src].delete_accounts(ids)
            return RebalanceReport(len(target), accounts, rows, len(backends),
                                   [len(b.account_ids()) for b in backends])

    # -- introspection ----------------------------------------------------------
    def accounts_per_shard(self) -> list[int]:
        """How many accounts each shard holds."""
        out = []
        for b in self.backends:
            with b.lock:
                out.append(len(b.account_ids()))
        return out

    def all_accounts(self) -> list[Account]:
        """Every committed account (for invariant checks: money is neither created nor lost)."""
        return sorted(self.read_all(lambda b: [b.get_account(a) for a in b.account_ids()]), key=lambda a: a.id)

    def close(self) -> None:
        """Close every backend."""
        for b in self.backends:
            b.close()


class StoreUnitOfWork:
    """One unit of work: copies on read, buffered writes, one atomic commit."""

    def __init__(self, store: Store) -> None:
        self._store = store
        self._accounts: dict[str, tuple[Account, int | None]] = {}
        self._payouts: dict[tuple[str, str], tuple[Payout, int | None]] = {}
        self._commands: dict[tuple[str, str], tuple[CommandRecord, int | None]] = {}
        self._entries: list[Entry] = []
        self._events: list[Event] = []
        self._sent: list[Event] = []
        self._read: dict[tuple, int] = {}
        self.accounts = _Accounts(self)
        self.payouts = _Payouts(self)
        self.commands = _Commands(self)
        self.outbox = _Outbox(self)

    def __enter__(self) -> StoreUnitOfWork:
        return self

    def __exit__(self, *exc: object) -> None:
        self.rollback()

    def rollback(self) -> None:
        """Forget every buffered write."""
        for buf in (self._accounts, self._payouts, self._commands, self._read):
            buf.clear()
        self._entries.clear()
        self._events.clear()
        self._sent.clear()

    def ops(self) -> list[Op]:
        """The buffered writes as operations, in a stable order."""
        ops = [Op(ACCOUNT, a.id, a, exp) for a, exp in self._accounts.values()]
        ops += [Op(ENTRY, e.account_id, e) for e in self._entries]
        ops += [Op(COMMAND, r.scope, r, exp) for r, exp in self._commands.values()]
        ops += [Op(PAYOUT, p.account_id, p, exp) for p, exp in self._payouts.values()]
        ops += [Op(EVENT, e.account_id, e) for e in self._events]
        ops += [Op(EVENT_SENT, e.account_id, e) for e in self._sent]
        return ops

    def commit(self) -> None:
        """Apply every buffered write or none (raises ConcurrencyConflict, DuplicateCommand, AccountExists)."""
        ops = self.ops()
        if ops:
            self._store.commit(ops)
        self.rollback()

    def _expected(self, kind: str, key: Any) -> int:
        try:
            return self._read[(kind, key)]
        except KeyError:
            raise ValueError(f"save() of a {kind} this unit of work never read: {key}") from None


class _Accounts:
    def __init__(self, uow: StoreUnitOfWork) -> None:
        self._uow = uow

    def get(self, account_id: str) -> Account | None:
        if account_id in self._uow._accounts:
            return copy.deepcopy(self._uow._accounts[account_id][0])
        account = self._uow._store.read(account_id, lambda b: b.get_account(account_id))
        if account is not None:
            self._uow._read.setdefault((ACCOUNT, account_id), account.version)
        return account

    def add(self, account: Account) -> None:
        self._uow._accounts[account.id] = (copy.deepcopy(account), None)

    def save(self, account: Account) -> None:
        pending = self._uow._accounts.get(account.id)
        expected = pending[1] if pending else self._uow._expected(ACCOUNT, account.id)
        self._uow._accounts[account.id] = (copy.deepcopy(account), expected)

    def append_entry(self, entry: Entry) -> None:
        self._uow._entries.append(entry)

    def entries(self, account_id: str) -> list[Entry]:
        return self._uow._store.read(account_id, lambda b: b.entries(account_id))


class _Payouts:
    def __init__(self, uow: StoreUnitOfWork) -> None:
        self._uow = uow

    def get(self, account_id: str, payout_id: str) -> Payout | None:
        key = (account_id, payout_id)
        if key in self._uow._payouts:
            return copy.deepcopy(self._uow._payouts[key][0])
        payout = self._uow._store.read(account_id, lambda b: b.get_payout(account_id, payout_id))
        if payout is not None:
            self._uow._read.setdefault((PAYOUT, key), payout.version)
        return payout

    def add(self, payout: Payout) -> None:
        self._uow._payouts[(payout.account_id, payout.id)] = (copy.deepcopy(payout), None)

    def save(self, payout: Payout) -> None:
        key = (payout.account_id, payout.id)
        pending = self._uow._payouts.get(key)
        expected = pending[1] if pending else self._uow._expected(PAYOUT, key)
        self._uow._payouts[key] = (copy.deepcopy(payout), expected)

    def pending(self, limit: int) -> list[Payout]:
        rows = self._uow._store.read_all(lambda b: b.pending_payouts(limit))
        return sorted(rows, key=lambda p: (p.updated_ms, p.id))[:limit]


class _Commands:
    def __init__(self, uow: StoreUnitOfWork) -> None:
        self._uow = uow

    def get(self, scope: str, key: str) -> CommandRecord | None:
        k = (scope, key)
        if k in self._uow._commands:
            return copy.deepcopy(self._uow._commands[k][0])
        record = self._uow._store.read(scope, lambda b: b.get_command(scope, key))
        if record is not None:
            self._uow._read.setdefault((COMMAND, k), record.version)
        return record

    def add(self, record: CommandRecord) -> None:
        self._uow._commands[(record.scope, record.key)] = (copy.deepcopy(record), None)

    def save(self, record: CommandRecord) -> None:
        k = (record.scope, record.key)
        pending = self._uow._commands.get(k)
        expected = pending[1] if pending else self._uow._expected(COMMAND, k)
        self._uow._commands[k] = (copy.deepcopy(record), expected)


class _Outbox:
    def __init__(self, uow: StoreUnitOfWork) -> None:
        self._uow = uow

    def add(self, event: Event) -> None:
        self._uow._events.append(copy.deepcopy(event))

    def pending(self, limit: int) -> list[Event]:
        rows = self._uow._store.read_all(lambda b: b.pending_events(limit))
        return sorted(rows, key=lambda e: (e.created_ms, e.id))[:limit]

    def mark_sent(self, events: list[Event]) -> None:
        self._uow._sent.extend(events)
