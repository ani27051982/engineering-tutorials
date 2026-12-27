"""The relational model sharded by key: what a single database gave for free, and what it costs now.

``ShardedSql`` keeps one sqlite3 database per shard. Users, their orders and
order lines live on the shard of the user id (``u:<user>``); products and
their reviews on the shard of the product id (``p:<product>``). So:

* the order history is **one shard** (plus a lookup of product names on the
  product shards, unless the catalogue is replicated);
* top sellers per category and the revenue report have no shard key: they are
  **scatter-gather** queries. The merge must add up partial sums from every
  shard; merging each shard's own top N gives wrong totals
  (``test_merging_each_shards_top_n_undercounts_units``);
* placing an order touches the user's shard and every product's shard: a
  **cross-shard transaction**, done here with two-phase commit and a
  coordinator decision log. A coordinator that crashes after deciding leaves
  prepared shards **in doubt** and blocked until :meth:`ShardedSql.recover`;
* foreign keys between shards cannot be declared any more: ``order_lines``
  points at products that live elsewhere.

Scatter-gather calls go through :meth:`ShardedSql._call` with a per-shard
timeout, retries with jittered exponential backoff and a circuit breaker on a
virtual clock, so a slow shard costs a bounded, reproducible amount of time
and a dead one is skipped at once by the next query.

Each shard has a writer connection and a reader connection on one shared
in-memory database, so readers see only committed data. A prepared (in-doubt)
transaction keeps its locks: here they refuse readers of the whole table, because
that is how sqlite's shared cache locks. A multi-version database (PostgreSQL)
would block other writers of the same rows and let plain readers see the old values.

Only the reads (:meth:`ShardedSql.order_history`, :meth:`ShardedSql.top_sellers`)
go through the guarded call; the two-phase commit talks to its shards directly and
has no timeout in this model.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random
import sqlite3

from sqlnosql.clock import FakeClock
from sqlnosql.cost import NotFound, OutOfStock, StoreError
from sqlnosql.domain import Dataset
from sqlnosql.models.base import check_items
from sqlnosql.models.sql import SCHEMA
from sqlnosql.partitioning import HashRing, node_names


def _shard_schema() -> str:
    """The same tables without the foreign keys that would cross shards.

    ``orders.user_id -> users`` and ``order_lines.order_id -> orders`` stay (same
    shard); ``order_lines.product_id -> products`` and ``reviews.user_id -> users``
    go, because the rows they point at live on other shards.
    """
    head, tail = SCHEMA.split("CREATE TABLE reviews")
    head = head.replace("product_id       TEXT NOT NULL REFERENCES products(product_id)",
                        "product_id       TEXT NOT NULL")
    tail = tail.replace("user_id    TEXT NOT NULL REFERENCES users(user_id)", "user_id    TEXT NOT NULL")
    return head + "CREATE TABLE reviews" + tail


#: The sharded schema (see :func:`_shard_schema`).
SHARD_SCHEMA = _shard_schema()


class ShardTimeout(StoreError):
    """A shard did not answer within the timeout, after every retry."""

    code = "shard_timeout"


class ShardBlocked(StoreError):
    """A shard holds an in-doubt transaction: its locks refuse writes and reads until recovery."""

    code = "shard_blocked"


_INSTANCES = itertools.count()


class CoordinatorCrash(StoreError):
    """The two-phase-commit coordinator stopped after logging its decision."""

    code = "coordinator_crash"


class ShardedSql:
    """``n`` sqlite3 shards behind a consistent-hash router."""

    def __init__(self, shards: int, clock: FakeClock | None = None, seed: int = 7, timeout_ms: float = 50.0,
                 retries: int = 2, base_backoff_ms: float = 10.0, shard_latency_ms: float = 2.0,
                 breaker_ms: float = 1_000.0) -> None:
        """Create the shards; timeouts, retries and latencies are on the virtual ``clock``."""
        self.ring = HashRing(node_names(shards))
        self.names = list(self.ring.nodes)
        self.db: dict[str, sqlite3.Connection] = {}
        self.reader: dict[str, sqlite3.Connection] = {}
        instance = next(_INSTANCES)
        for n in self.names:
            uri = f"file:sharded-{instance}-{n}?mode=memory&cache=shared"
            db = sqlite3.connect(uri, uri=True, isolation_level=None, check_same_thread=False)
            db.execute("PRAGMA foreign_keys = ON")
            db.executescript(SHARD_SCHEMA)
            self.db[n] = db
            self.reader[n] = sqlite3.connect(uri, uri=True, isolation_level=None, check_same_thread=False)
        self.clock = clock or FakeClock(0)
        self.rng = random.Random(seed)
        self.timeout_ms, self.retries, self.base_backoff_ms = timeout_ms, retries, base_backoff_ms
        self.shard_latency_ms = shard_latency_ms
        self.slow_until: dict[str, float] = {}  # shard -> virtual time until which it answers slowly
        self.slow_ms = 200.0
        self.breaker_ms = breaker_ms
        self.open_until: dict[str, float] = {}  # circuit breaker: shard -> fail fast until this time
        self.decisions: dict[str, str] = {}  # coordinator log: txid -> commit | abort
        self.in_doubt: dict[str, str] = {}  # shard -> txid of its prepared transaction
        self.stats = {"calls": 0, "timeouts": 0, "retries": 0, "fast_failures": 0, "two_phase_commits": 0,
                      "local_commits": 0}

    def user_shard(self, user_id: str) -> str:
        """Shard of a user, its orders and its order lines."""
        return self.ring.owner(f"u:{user_id}")

    def product_shard(self, product_id: str) -> str:
        """Shard of a product and its reviews."""
        return self.ring.owner(f"p:{product_id}")

    def load(self, ds: Dataset) -> None:
        """Place every row on its shard."""
        for db in self.db.values():
            db.execute("BEGIN")
        for u in ds.users:
            self.db[self.user_shard(u.user_id)].execute("INSERT INTO users VALUES (?,?,?,?)",
                                                        (u.user_id, u.name, u.email, u.city))
        for p in ds.products:
            self.db[self.product_shard(p.product_id)].execute(
                "INSERT INTO products VALUES (?,?,?,?,?)", (p.product_id, p.name, p.category, p.price_cents, p.stock))
        for o in ds.orders:
            db = self.db[self.user_shard(o.user_id)]
            db.execute("INSERT INTO orders VALUES (?,?,?,?,NULL,NULL)", (o.order_id, o.user_id, o.created_ms, o.total_cents))
            db.executemany("INSERT INTO order_lines VALUES (?,?,?,?,?)",
                           [(o.order_id, i, ln.product_id, ln.qty, ln.unit_price_cents) for i, ln in enumerate(o.lines)])
        for r in ds.reviews:
            self.db[self.product_shard(r.product_id)].execute(
                "INSERT INTO reviews VALUES (?,?,?,?,?)", (r.review_id, r.product_id, r.user_id, r.rating, r.created_ms))
        for db in self.db.values():
            db.execute("COMMIT")

    # -- one call to one shard, with a timeout and jittered retries -------------
    def _call(self, shard: str, sql: str, params=()) -> list[tuple]:
        """Run a read on ``shard``; a slow shard times out and is retried after a jittered backoff.

        After the last retry fails the breaker opens: for ``breaker_ms`` every call
        to that shard fails at once instead of waiting for timeouts again. A shard
        whose rows are locked by an in-doubt transaction answers :class:`ShardBlocked`:
        waiting does not help there, only :meth:`recover` does.
        """
        if self.clock.now_ms() < self.open_until.get(shard, -1.0):
            self.stats["fast_failures"] += 1
            raise ShardTimeout(f"{shard}: circuit open")
        for attempt in range(self.retries + 1):
            self.stats["calls"] += 1
            slow = self.clock.now_ms() < self.slow_until.get(shard, -1.0)
            took = self.slow_ms if slow else self.shard_latency_ms
            if took <= self.timeout_ms:
                self.clock.advance(took)
                return self._read_committed(shard, sql, params)
            self.clock.advance(self.timeout_ms)
            self.stats["timeouts"] += 1
            if attempt < self.retries:
                self.stats["retries"] += 1
                # Jitter of +/-50% around the exponential step: retries from many clients do not line up.
                self.clock.advance(self.base_backoff_ms * 2 ** attempt * self.rng.uniform(0.5, 1.5))
        self.open_until[shard] = self.clock.now_ms() + self.breaker_ms
        raise ShardTimeout(f"{shard} did not answer within {self.timeout_ms:g} ms, {self.retries} retries")

    def _scatter(self, sql: str, params=(), partial_ok: bool = False) -> tuple[list[tuple], list[str]]:
        """Ask every shard (sequentially on the virtual clock); return rows and shards that failed."""
        rows, missing = [], []
        for shard in self.names:
            try:
                rows.extend(self._call(shard, sql, params))
            except (ShardTimeout, ShardBlocked):
                if not partial_ok:
                    raise
                missing.append(shard)
        return rows, missing

    # -- reads ------------------------------------------------------------------
    def order_history(self, user_id: str, limit: int = 5) -> tuple[list[dict], dict]:
        """One shard for the orders and lines, then the product shards for the names."""
        home = self.user_shard(user_id)
        rows = self._call(home, """
            SELECT o.order_id, o.created_ms, o.total_cents, l.product_id, l.qty, l.unit_price_cents
            FROM orders o JOIN order_lines l ON l.order_id = o.order_id
            WHERE o.order_id IN (SELECT order_id FROM orders WHERE user_id = ?
                                 ORDER BY created_ms DESC, order_id DESC LIMIT ?)
            ORDER BY o.created_ms DESC, o.order_id DESC, l.line_no""", (user_id, limit))
        by_shard: dict[str, set[str]] = {}
        for r in rows:
            by_shard.setdefault(self.product_shard(r[3]), set()).add(r[3])
        names: dict[str, str] = {}
        for shard, pids in sorted(by_shard.items()):
            q = f"SELECT product_id, name FROM products WHERE product_id IN ({','.join('?' * len(pids))})"
            names.update(self._call(shard, q, sorted(pids)))
        out: list[dict] = []
        for oid, created, total, pid, qty, price in rows:
            if not out or out[-1]["order_id"] != oid:
                out.append({"order_id": oid, "day": created // 86_400_000, "total_cents": total, "lines": []})
            out[-1]["lines"].append({"product_id": pid, "name": names[pid], "qty": qty, "unit_price_cents": price})
        shards = {home} | set(by_shard)
        return out, {"shards_contacted": len(shards), "round_trips": 1 + len(by_shard)}

    def top_sellers(self, category: str, n: int = 5, merge: str = "partial_sums",
                    partial_ok: bool = False) -> tuple[list[dict], dict]:
        """Scatter-gather: products of the category, then units per product from every user shard.

        ``merge="partial_sums"`` adds every shard's sums (correct). ``"per_shard_top_n"``
        keeps only each shard's own top ``n`` before merging, the classic bug: a
        product that is 6th on every shard can be 1st overall, and every total is low.
        """
        products, missing = self._scatter("SELECT product_id, name FROM products WHERE category = ?", (category,),
                                          partial_ok)
        names = dict(products)
        pids = sorted(names)
        q = (f"SELECT product_id, SUM(qty) AS units FROM order_lines WHERE product_id IN ({','.join('?' * len(pids))})"
             f" GROUP BY product_id ORDER BY units DESC, product_id"
             + (" LIMIT ?" if merge == "per_shard_top_n" else ""))
        params = (*pids, n) if merge == "per_shard_top_n" else pids
        total: dict[str, int] = {}
        for shard in self.names:
            if shard in missing:
                continue  # it already failed in this query: do not wait for it twice
            try:
                for pid, units in self._call(shard, q, params):
                    total[pid] = total.get(pid, 0) + units
            except (ShardTimeout, ShardBlocked):
                if not partial_ok:
                    raise
                missing.append(shard)
        ranked = sorted(total.items(), key=lambda kv: (-kv[1], kv[0]))[:n]
        return ([{"product_id": p, "name": names[p], "units": u} for p, u in ranked],
                {"shards_contacted": len(self.names), "round_trips": 2 * len(self.names),
                 "missing_shards": sorted(set(missing)), "partial": bool(missing)})

    # -- cross-shard order placement with two-phase commit -----------------------
    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    crash_after_decision: bool = False) -> dict:
        """Two-phase commit over the user's shard and every product's shard.

        Phase 1 opens a transaction on each participant and applies its part
        (conditional stock updates, the order and its lines); any failure rolls
        every participant back. Then the decision is written to the coordinator
        log, and phase 2 commits each participant. With ``crash_after_decision``
        the coordinator stops right after logging "commit": the participants stay
        prepared (in doubt) and refuse other writes until :meth:`recover`.
        The order id names the transaction in the log, so a cross-shard order commits
        only once. An order on one shard is not logged: there only the primary key of
        that shard refuses the id a second time.
        """
        items = check_items(items)
        if self.decisions.get(order_id) == "commit":
            raise ValueError(f"order {order_id} was already placed")
        home = self.user_shard(user_id)
        parts: dict[str, list[tuple[str, int]]] = {}
        for pid, qty in items:
            parts.setdefault(self.product_shard(pid), []).append((pid, qty))
        participants = sorted({home, *parts})
        for s in participants:
            if s in self.in_doubt:
                raise ShardBlocked(f"{s} holds in-doubt transaction {self.in_doubt[s]}")
        prepared: list[str] = []
        prices: dict[str, int] = {}
        try:
            for shard in sorted(parts):
                db = self.db[shard]
                db.execute("BEGIN IMMEDIATE")
                prepared.append(shard)
                for pid, qty in parts[shard]:
                    row = db.execute("SELECT price_cents FROM products WHERE product_id = ?", (pid,)).fetchone()
                    if row is None:
                        raise NotFound(pid)
                    if db.execute("UPDATE products SET stock = stock - ? WHERE product_id = ? AND stock >= ?",
                                  (qty, pid, qty)).rowcount == 0:
                        raise OutOfStock(pid)
                    prices[pid] = row[0]
            db = self.db[home]
            if home not in prepared:
                db.execute("BEGIN IMMEDIATE")
                prepared.append(home)
            if db.execute("SELECT 1 FROM users WHERE user_id = ?", (user_id,)).fetchone() is None:
                raise NotFound(user_id)
            total = sum(qty * prices[pid] for pid, qty in items)
            db.execute("INSERT INTO orders VALUES (?,?,?,?,NULL,NULL)", (order_id, user_id, now_ms, total))
            db.executemany("INSERT INTO order_lines VALUES (?,?,?,?,?)",
                           [(order_id, i, pid, qty, prices[pid]) for i, (pid, qty) in enumerate(items)])
        except BaseException as exc:  # whatever went wrong, no participant keeps its locks
            for shard in prepared:
                self.db[shard].execute("ROLLBACK")
            self.decisions[order_id] = "abort"
            if isinstance(exc, sqlite3.IntegrityError):  # the order id is taken on this shard
                raise ValueError(f"order rejected by a constraint: {exc}") from exc
            raise
        if len(participants) == 1:
            self.db[home].execute("COMMIT")
            self.stats["local_commits"] += 1
            return {"order_id": order_id, "participants": participants, "two_phase": False, "total_cents": total}
        self.decisions[order_id] = "commit"  # the commit point: durable in the coordinator's log
        self.stats["two_phase_commits"] += 1
        if crash_after_decision:
            for shard in participants:
                self.in_doubt[shard] = order_id
            raise CoordinatorCrash(f"coordinator stopped after deciding to commit {order_id}")
        for shard in participants:
            self.db[shard].execute("COMMIT")
        return {"order_id": order_id, "participants": participants, "two_phase": True, "total_cents": total}

    def recover(self) -> dict[str, str]:
        """A new coordinator reads the log and finishes every in-doubt transaction."""
        done = {}
        for shard, txid in sorted(self.in_doubt.items()):
            verdict = self.decisions.get(txid, "abort")  # no decision logged = presumed abort
            self.db[shard].execute("COMMIT" if verdict == "commit" else "ROLLBACK")
            done[shard] = verdict
        self.in_doubt.clear()
        return done

    # -- helpers ----------------------------------------------------------------
    def _read_committed(self, shard: str, sql: str, params=()) -> list[tuple]:
        """A read by another session: committed data only; an in-doubt transaction's locks block it."""
        try:
            return self.reader[shard].execute(sql, params).fetchall()
        except sqlite3.OperationalError as exc:
            raise ShardBlocked(f"{shard}: {exc}") from exc

    def stock(self, product_id: str) -> int:
        """Committed stock (raises :class:`ShardBlocked` while the row is locked in doubt)."""
        return self._read_committed(self.product_shard(product_id),
                                    "SELECT stock FROM products WHERE product_id = ?", (product_id,))[0][0]

    def has_order(self, user_id: str, order_id: str) -> bool:
        """Whether the order is committed (raises :class:`ShardBlocked` while it is in doubt)."""
        return bool(self._read_committed(self.user_shard(user_id), "SELECT 1 FROM orders WHERE order_id = ?",
                                         (order_id,)))

    def rows_per_shard(self) -> dict[str, int]:
        """Orders per shard (to show how even the user-id hash is)."""
        return {s: self._read_committed(s, "SELECT COUNT(*) FROM orders")[0][0] for s in self.names}
