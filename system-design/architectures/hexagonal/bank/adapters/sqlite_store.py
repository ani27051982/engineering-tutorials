"""sqlite3 persistence backend: the same contract as the in-memory one, on a real SQL database.

Each shard is one sqlite3 database (a file, or ``:memory:`` for tests and the
simulation) behind one connection and one lock. Reads run in autocommit
mode, without a transaction, like ``READ COMMITTED``. A commit is:

``BEGIN IMMEDIATE`` (take the write lock), then one statement per operation,
each checking what the in-memory backend checks:

* ``UPDATE accounts SET ..., version = ? WHERE id = ? AND version = ?``:
  zero rows changed means someone committed first: :class:`ConcurrencyConflict`;
* ``INSERT`` into a primary key that exists: ``IntegrityError``, translated
  to :class:`AccountExists` or :class:`DuplicateCommand`;

then ``COMMIT`` (or ``ROLLBACK`` on any error). ``prepare`` runs everything
up to the ``COMMIT`` and leaves the transaction open, so the store can
prepare several shards before committing any of them.

``statements`` counts every SQL statement sent (through
``set_trace_callback``); the testing-pyramid example reports it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import sqlite3
import threading
from pathlib import Path

from bank.adapters.store import ACCOUNT, COMMAND, ENTRY, EVENT, EVENT_SENT, PAYOUT, Bundle, Op, Store, new_version
from bank.domain.errors import AccountExists, ConcurrencyConflict, DuplicateCommand
from bank.domain.model import PENDING, Account, CommandRecord, Entry, Event, Payout

SCHEMA = """
CREATE TABLE IF NOT EXISTS accounts (
    id TEXT PRIMARY KEY, owner TEXT NOT NULL, currency TEXT NOT NULL,
    balance INTEGER NOT NULL CHECK (balance >= 0), version INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS entries (
    account_id TEXT NOT NULL, n INTEGER NOT NULL, ref TEXT NOT NULL, amount INTEGER NOT NULL,
    balance_after INTEGER NOT NULL, at_ms INTEGER NOT NULL, PRIMARY KEY (account_id, n));
CREATE TABLE IF NOT EXISTS commands (
    scope TEXT NOT NULL, key TEXT NOT NULL, fingerprint TEXT NOT NULL, status TEXT NOT NULL, code TEXT,
    body TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY (scope, key));
CREATE TABLE IF NOT EXISTS payouts (
    id TEXT PRIMARY KEY, account_id TEXT NOT NULL, beneficiary TEXT NOT NULL, amount INTEGER NOT NULL,
    currency TEXT NOT NULL, status TEXT NOT NULL, external_ref TEXT, reason TEXT, attempts INTEGER NOT NULL,
    updated_ms INTEGER NOT NULL, key TEXT NOT NULL, version INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS payouts_pending ON payouts (updated_ms, id) WHERE status = 'pending';
CREATE TABLE IF NOT EXISTS outbox (
    id TEXT PRIMARY KEY, account_id TEXT NOT NULL, type TEXT NOT NULL, payload TEXT NOT NULL,
    created_ms INTEGER NOT NULL, sent INTEGER NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS outbox_pending ON outbox (created_ms, id) WHERE sent = 0;
"""

_PAYOUT_COLS = "id, account_id, beneficiary, amount, currency, status, external_ref, reason, attempts, updated_ms, " \
               "key, version"


def _payout(row) -> Payout:
    return Payout(*row)


def _command(row) -> CommandRecord:
    scope, key, fp, status, code, body, version = row
    return CommandRecord(scope, key, fp, status, code, json.loads(body), version)


def _event(row) -> Event:
    eid, account_id, kind, payload, created = row
    return Event(eid, account_id, kind, json.loads(payload), created)


class SqliteBackend:
    """One shard in a sqlite3 database."""

    kind = "sqlite"

    def __init__(self, path: str | Path = ":memory:", name: str = "sqlite-0", synchronous: str = "NORMAL") -> None:
        """Open (and create) the database; files use WAL mode."""
        self.name = name
        self.path = str(path)
        self.lock = threading.RLock()
        self.statements = 0
        self.conn = sqlite3.connect(self.path, isolation_level=None, check_same_thread=False)
        if self.path != ":memory:":
            self.conn.execute("PRAGMA journal_mode=WAL")
            self.conn.execute(f"PRAGMA synchronous={synchronous}")
        self.conn.executescript(SCHEMA)
        self.conn.set_trace_callback(self._count)

    def _count(self, _statement: str) -> None:
        self.statements += 1

    # -- reads (the caller holds the lock) ------------------------------------------
    def get_account(self, account_id: str) -> Account | None:
        row = self.conn.execute("SELECT id, owner, currency, balance, version FROM accounts WHERE id = ?",
                                (account_id,)).fetchone()
        return Account(*row) if row else None

    def entries(self, account_id: str) -> list[Entry]:
        rows = self.conn.execute("SELECT account_id, n, ref, amount, balance_after, at_ms FROM entries "
                                 "WHERE account_id = ? ORDER BY n", (account_id,)).fetchall()
        return [Entry(*r) for r in rows]

    def get_command(self, scope: str, key: str) -> CommandRecord | None:
        row = self.conn.execute("SELECT scope, key, fingerprint, status, code, body, version FROM commands "
                                "WHERE scope = ? AND key = ?", (scope, key)).fetchone()
        return _command(row) if row else None

    def get_payout(self, account_id: str, payout_id: str) -> Payout | None:
        row = self.conn.execute(f"SELECT {_PAYOUT_COLS} FROM payouts WHERE id = ? AND account_id = ?",
                                (payout_id, account_id)).fetchone()
        return _payout(row) if row else None

    def pending_payouts(self, limit: int) -> list[Payout]:
        rows = self.conn.execute(f"SELECT {_PAYOUT_COLS} FROM payouts WHERE status = ? ORDER BY updated_ms, id "
                                 "LIMIT ?", (PENDING, limit)).fetchall()
        return [_payout(r) for r in rows]

    def pending_events(self, limit: int) -> list[Event]:
        rows = self.conn.execute("SELECT id, account_id, type, payload, created_ms FROM outbox WHERE sent = 0 "
                                 "ORDER BY created_ms, id LIMIT ?", (limit,)).fetchall()
        return [_event(r) for r in rows]

    def account_ids(self) -> list[str]:
        return [r[0] for r in self.conn.execute("SELECT id FROM accounts ORDER BY id")]

    # -- two-phase commit (the caller holds the lock) ------------------------------
    def prepare(self, ops: list[Op]) -> None:
        """BEGIN IMMEDIATE and run every statement; on any failure roll back and raise."""
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            for op in ops:
                self._apply(op)
        except BaseException:
            self.conn.execute("ROLLBACK")
            raise

    def commit_prepared(self) -> None:
        self.conn.execute("COMMIT")

    def abort(self) -> None:
        if self.conn.in_transaction:
            self.conn.execute("ROLLBACK")

    def _apply(self, op: Op) -> None:
        row, c = op.row, self.conn
        try:
            if op.kind == ACCOUNT:
                version = new_version(row, op.expected)
                if op.expected is None:
                    c.execute("INSERT INTO accounts VALUES (?, ?, ?, ?, ?)",
                              (row.id, row.owner, row.currency, row.balance, version))
                elif c.execute("UPDATE accounts SET owner = ?, currency = ?, balance = ?, version = ? "
                               "WHERE id = ? AND version = ?",
                               (row.owner, row.currency, row.balance, version, row.id, op.expected)).rowcount != 1:
                    raise ConcurrencyConflict(f"account {row.id} changed since it was read")
            elif op.kind == ENTRY:
                c.execute("INSERT INTO entries VALUES (?, ?, ?, ?, ?, ?)",
                          (row.account_id, row.n, row.ref, row.amount, row.balance_after, row.at_ms))
            elif op.kind == COMMAND:
                version = new_version(row, op.expected)
                values = (row.fingerprint, row.status, row.code, json.dumps(row.body, sort_keys=True), version)
                if op.expected is None:
                    c.execute("INSERT INTO commands VALUES (?, ?, ?, ?, ?, ?, ?)", (row.scope, row.key, *values))
                elif c.execute("UPDATE commands SET fingerprint = ?, status = ?, code = ?, body = ?, version = ? "
                               "WHERE scope = ? AND key = ? AND version = ?",
                               (*values, row.scope, row.key, op.expected)).rowcount != 1:
                    raise ConcurrencyConflict(f"command {(row.scope, row.key)} changed since it was read")
            elif op.kind == PAYOUT:
                version = new_version(row, op.expected)
                values = (row.account_id, row.beneficiary, row.amount, row.currency, row.status, row.external_ref,
                          row.reason, row.attempts, row.updated_ms, row.key, version)
                if op.expected is None:
                    c.execute(f"INSERT INTO payouts ({_PAYOUT_COLS}) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                              (row.id, *values))
                elif c.execute("UPDATE payouts SET account_id = ?, beneficiary = ?, amount = ?, currency = ?, "
                               "status = ?, external_ref = ?, reason = ?, attempts = ?, updated_ms = ?, key = ?, "
                               "version = ? WHERE id = ? AND version = ?",
                               (*values, row.id, op.expected)).rowcount != 1:
                    raise ConcurrencyConflict(f"payout {row.id} changed since it was read")
            elif op.kind == EVENT:
                c.execute("INSERT INTO outbox VALUES (?, ?, ?, ?, ?, 0)",
                          (row.id, row.account_id, row.type, json.dumps(row.payload, sort_keys=True),
                           row.created_ms))
            elif op.kind == EVENT_SENT:
                c.execute("UPDATE outbox SET sent = 1 WHERE id = ?", (row.id,))
        except sqlite3.IntegrityError as err:
            if op.kind == ACCOUNT:
                raise AccountExists(row.id) from err
            if op.kind == COMMAND:
                raise DuplicateCommand(f"{(row.scope, row.key)} already has a result") from err
            raise ConcurrencyConflict(f"{op.kind} {op.route}: {err}") from err

    # -- rebalancing (the caller holds the lock) -----------------------------------
    def export_accounts(self, ids: list[str]) -> Bundle:
        bundle = Bundle()
        for a in ids:
            bundle.accounts.append(self.get_account(a))
            bundle.entries.extend(self.entries(a))
            bundle.commands.extend(_command(r) for r in self.conn.execute(
                "SELECT scope, key, fingerprint, status, code, body, version FROM commands WHERE scope = ? "
                "ORDER BY key", (a,)))
            bundle.payouts.extend(_payout(r) for r in self.conn.execute(
                f"SELECT {_PAYOUT_COLS} FROM payouts WHERE account_id = ? ORDER BY id", (a,)))
            bundle.events.extend((_event(r[:5]), bool(r[5])) for r in self.conn.execute(
                "SELECT id, account_id, type, payload, created_ms, sent FROM outbox WHERE account_id = ? "
                "ORDER BY id", (a,)))
        return bundle

    def import_bundle(self, bundle: Bundle) -> None:
        c = self.conn
        c.execute("BEGIN IMMEDIATE")
        try:
            c.executemany("INSERT INTO accounts VALUES (?, ?, ?, ?, ?)",
                          [(a.id, a.owner, a.currency, a.balance, a.version) for a in bundle.accounts])
            c.executemany("INSERT INTO entries VALUES (?, ?, ?, ?, ?, ?)",
                          [(e.account_id, e.n, e.ref, e.amount, e.balance_after, e.at_ms) for e in bundle.entries])
            c.executemany("INSERT INTO commands VALUES (?, ?, ?, ?, ?, ?, ?)",
                          [(r.scope, r.key, r.fingerprint, r.status, r.code, json.dumps(r.body, sort_keys=True),
                            r.version) for r in bundle.commands])
            c.executemany(f"INSERT INTO payouts ({_PAYOUT_COLS}) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                          [(p.id, p.account_id, p.beneficiary, p.amount, p.currency, p.status, p.external_ref,
                            p.reason, p.attempts, p.updated_ms, p.key, p.version) for p in bundle.payouts])
            c.executemany("INSERT INTO outbox VALUES (?, ?, ?, ?, ?, ?)",
                          [(e.id, e.account_id, e.type, json.dumps(e.payload, sort_keys=True), e.created_ms,
                            int(sent)) for e, sent in bundle.events])
            c.execute("COMMIT")
        except BaseException:
            c.execute("ROLLBACK")
            raise

    def delete_accounts(self, ids: list[str]) -> None:
        c = self.conn
        c.execute("BEGIN IMMEDIATE")
        for a in ids:
            for sql in ("DELETE FROM accounts WHERE id = ?", "DELETE FROM entries WHERE account_id = ?",
                        "DELETE FROM commands WHERE scope = ?", "DELETE FROM payouts WHERE account_id = ?",
                        "DELETE FROM outbox WHERE account_id = ?"):
                c.execute(sql, (a,))
        c.execute("COMMIT")

    def close(self) -> None:
        """Close the connection."""
        self.conn.close()


def sqlite_store(shards: int = 1, directory: str | Path | None = None, slots: int = 64, atomic: bool = True,
                 synchronous: str = "NORMAL") -> Store:
    """The sqlite3 adapter: one database per shard, in ``directory`` (``None``: in memory)."""
    backends = []
    for i in range(shards):
        path = ":memory:" if directory is None else Path(directory) / f"shard-{i}.db"
        backends.append(SqliteBackend(path, f"sqlite-{i}", synchronous))
    return Store(backends, slots=slots, atomic=atomic)
