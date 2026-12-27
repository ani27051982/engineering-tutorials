"""Model 1: relational, normalised, on sqlite3.

Five tables in third normal form, foreign keys switched on, CHECK
constraints, a UNIQUE idempotency key per user and four secondary indexes.
Facts are stored once: a product's name lives only in ``products``, its rating
is computed from ``reviews`` and its units sold from ``order_lines`` at read
time. (One value is kept although the lines add up to it: ``orders.total_cents``,
the amount that was charged.) That is the relational bargain: writes are small,
there are no copies to disagree, and any question can be asked later with a
join, but reads pay for the joins and aggregates every time.

Every statement is one round trip (as it would be to a database server).
Rows touched are counted by the store itself: sqlite3 does not report rows
examined to Python, so for the aggregate queries the store runs the same
FROM and WHERE as a ``COUNT(*)`` grouped by the routing key, only to count
them (that accounting is not charged as a round trip).

Routing keys: ``u:<user>`` for users, orders and order lines (a sharded
deployment keeps a user's orders together), ``pr:<product>`` for products
and ``rv:<product>`` for reviews (kept with their product's page).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sqlite3
import threading

from sqlnosql.cost import Cost, FailureInjector, NotFound, OutOfStock
from sqlnosql.domain import Dataset
from sqlnosql.models.base import (HISTORY_LIMIT, MONTH_MS, PAGE_REVIEWS, TOP_N, check_items, first_order,
                                  line_view, order_view, rating_avg, request_hash, review_view)

SCHEMA = """
CREATE TABLE users (
    user_id   TEXT PRIMARY KEY,
    name      TEXT NOT NULL,
    email     TEXT NOT NULL UNIQUE,
    city      TEXT NOT NULL
);
CREATE TABLE products (
    product_id  TEXT PRIMARY KEY,
    name        TEXT NOT NULL,
    category    TEXT NOT NULL,
    price_cents INTEGER NOT NULL CHECK (price_cents > 0),
    stock       INTEGER NOT NULL CHECK (stock >= 0)
);
CREATE TABLE orders (
    order_id        TEXT PRIMARY KEY,
    user_id         TEXT NOT NULL REFERENCES users(user_id),
    created_ms      INTEGER NOT NULL,
    total_cents     INTEGER NOT NULL CHECK (total_cents > 0),
    idempotency_key TEXT,
    request_hash    TEXT,
    UNIQUE (user_id, idempotency_key)
);
CREATE TABLE order_lines (
    order_id         TEXT NOT NULL REFERENCES orders(order_id) ON DELETE CASCADE,
    line_no          INTEGER NOT NULL,
    product_id       TEXT NOT NULL REFERENCES products(product_id),
    qty              INTEGER NOT NULL CHECK (qty > 0),
    unit_price_cents INTEGER NOT NULL,
    PRIMARY KEY (order_id, line_no)
);
CREATE TABLE reviews (
    review_id  TEXT PRIMARY KEY,
    product_id TEXT NOT NULL REFERENCES products(product_id),
    user_id    TEXT NOT NULL REFERENCES users(user_id),
    rating     INTEGER NOT NULL CHECK (rating BETWEEN 1 AND 5),
    created_ms INTEGER NOT NULL
);
CREATE INDEX orders_by_user       ON orders(user_id, created_ms DESC, order_id DESC);
CREATE INDEX lines_by_product     ON order_lines(product_id);
CREATE INDEX reviews_by_product   ON reviews(product_id, created_ms DESC, review_id DESC);
CREATE INDEX products_by_category ON products(category);
"""


class SqlStore:
    """The normalised relational model on one in-memory sqlite3 database."""

    name = "sql"

    def __init__(self, fail: FailureInjector | None = None) -> None:
        """Create the schema; ``fail`` can crash ``place_order`` half way."""
        self.db = sqlite3.connect(":memory:", isolation_level=None, check_same_thread=False)
        self.db.execute("PRAGMA foreign_keys = ON")
        self.db.executescript(SCHEMA)
        self.fail = fail or FailureInjector()
        self.lock = threading.RLock()

    # -- loading --------------------------------------------------------------
    def load(self, ds: Dataset) -> None:
        """Bulk insert the dataset in one transaction."""
        with self.lock:
            db = self.db
            db.execute("BEGIN")
            db.executemany("INSERT INTO users VALUES (?,?,?,?)", [(u.user_id, u.name, u.email, u.city) for u in ds.users])
            db.executemany("INSERT INTO products VALUES (?,?,?,?,?)",
                           [(p.product_id, p.name, p.category, p.price_cents, p.stock) for p in ds.products])
            db.executemany("INSERT INTO orders VALUES (?,?,?,?,NULL,NULL)",
                           [(o.order_id, o.user_id, o.created_ms, o.total_cents) for o in ds.orders])
            db.executemany("INSERT INTO order_lines VALUES (?,?,?,?,?)",
                           [(o.order_id, i, ln.product_id, ln.qty, ln.unit_price_cents)
                            for o in ds.orders for i, ln in enumerate(o.lines)])
            db.executemany("INSERT INTO reviews VALUES (?,?,?,?,?)",
                           [(r.review_id, r.product_id, r.user_id, r.rating, r.created_ms) for r in ds.reviews])
            db.execute("COMMIT")

    def _q(self, cost: Cost, sql: str, params=()) -> list[tuple]:
        """One statement = one round trip."""
        cost.trip()
        return self.db.execute(sql, params).fetchall()

    def _count_by_user(self, cost: Cost, sql: str, params=(), per_row: int = 1) -> None:
        """Accounting only: ``sql`` returns (user_id, rows) pairs; charge them as reads."""
        for uid, n in self.db.execute(sql, params).fetchall():
            cost.read(f"u:{uid}", n * per_row)

    # -- 1. order history -------------------------------------------------------
    def order_history(self, user_id: str, limit: int = HISTORY_LIMIT) -> tuple[list[dict], Cost]:
        """One query: newest orders by the (user_id, created_ms) index, joined to lines and products."""
        cost = Cost(self.name, "order_history")
        with self.lock:
            rows = self._q(cost, """
                SELECT o.order_id, o.created_ms, o.total_cents, l.product_id, p.name, l.qty, l.unit_price_cents
                FROM orders o
                JOIN order_lines l ON l.order_id = o.order_id
                JOIN products p    ON p.product_id = l.product_id
                WHERE o.order_id IN (SELECT order_id FROM orders WHERE user_id = ?
                                     ORDER BY created_ms DESC, order_id DESC LIMIT ?)
                ORDER BY o.created_ms DESC, o.order_id DESC, l.line_no""", (user_id, limit))
        out: list[dict] = []
        for oid, created, total, pid, name, qty, price in rows:
            if not out or out[-1]["order_id"] != oid:
                out.append(order_view(oid, created, total, []))
                cost.read(f"u:{user_id}")  # the order row
            out[-1]["lines"].append(line_view(pid, name, qty, price))
            cost.read(f"u:{user_id}")  # the line row
            cost.read(f"pr:{pid}")  # the joined product row
        return out, cost

    # -- 2. product page --------------------------------------------------------
    def product_page(self, product_id: str, reviews: int = PAGE_REVIEWS) -> tuple[dict, Cost]:
        """Two queries: the product with COUNT and SUM over its reviews, then the newest reviews."""
        cost = Cost(self.name, "product_page")
        with self.lock:
            row = self._q(cost, """
                SELECT p.name, p.category, p.price_cents, p.stock, COUNT(r.review_id), COALESCE(SUM(r.rating), 0)
                FROM products p LEFT JOIN reviews r ON r.product_id = p.product_id
                WHERE p.product_id = ? GROUP BY p.product_id""", (product_id,))
            if not row:
                raise NotFound(product_id)
            name, cat, price, stock, count, total = row[0]
            cost.read(f"pr:{product_id}")
            cost.read(f"rv:{product_id}", count)  # one pass over every review of the product
            rows = self._q(cost, """
                SELECT review_id, user_id, rating, created_ms FROM reviews WHERE product_id = ?
                ORDER BY created_ms DESC, review_id DESC LIMIT ?""", (product_id, reviews))
            cost.read(f"rv:{product_id}", len(rows))
        return {"product_id": product_id, "name": name, "category": cat, "price_cents": price, "stock": stock,
                "rating_avg": rating_avg(total, count), "review_count": count,
                "reviews": [review_view(*r) for r in rows]}, cost

    # -- 3. top sellers ---------------------------------------------------------
    def top_sellers(self, category: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """A join and GROUP BY over every order line of the category, computed at read time."""
        cost = Cost(self.name, "top_sellers", scatter=True)
        with self.lock:
            rows = self._q(cost, """
                SELECT p.product_id, p.name, SUM(l.qty) AS units
                FROM products p JOIN order_lines l ON l.product_id = p.product_id
                WHERE p.category = ?
                GROUP BY p.product_id, p.name ORDER BY units DESC, p.product_id LIMIT ?""", (category, n))
            for (pid,) in self.db.execute("SELECT product_id FROM products WHERE category = ?", (category,)):
                cost.read(f"pr:{pid}")
            self._count_by_user(cost, """
                SELECT o.user_id, COUNT(*) FROM order_lines l
                JOIN products p ON p.product_id = l.product_id JOIN orders o ON o.order_id = l.order_id
                WHERE p.category = ? GROUP BY o.user_id""", (category,))
        return [{"product_id": p, "name": nm, "units": u} for p, nm, u in rows], cost

    # -- 4. place order ---------------------------------------------------------
    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    idempotency_key: str | None = None) -> tuple[dict, Cost]:
        """One ACID transaction: conditional stock updates, the order, its lines. All or nothing."""
        items = check_items(items)
        cost = Cost(self.name, "place_order")
        u = f"u:{user_id}"
        with self.lock:
            self._q(cost, "BEGIN IMMEDIATE")
            try:
                if idempotency_key is not None:
                    found = self._q(cost, "SELECT order_id, total_cents, request_hash FROM orders "
                                          "WHERE user_id = ? AND idempotency_key = ?", (user_id, idempotency_key))
                    cost.read(u)
                    if found:
                        first = first_order(*found[0], items)
                        self._q(cost, "COMMIT")
                        return first, cost
                pids = [p for p, _ in items]
                # The user is looked up in the same statement, so an unknown one is refused before any update.
                rows = self._q(cost, f"""SELECT product_id, price_cents, EXISTS (SELECT 1 FROM users WHERE user_id = ?)
                                         FROM products WHERE product_id IN ({','.join('?' * len(pids))})""",
                               (user_id, *pids))
                cost.read(u)
                for pid in pids:
                    cost.read(f"pr:{pid}")
                if rows and not rows[0][2]:
                    raise NotFound(user_id)
                prices = {pid: price for pid, price, _ in rows}
                if len(prices) != len(pids):
                    raise NotFound(next(p for p in pids if p not in prices))
                for pid, qty in items:
                    cur = self.db.execute("UPDATE products SET stock = stock - ? WHERE product_id = ? AND stock >= ?",
                                          (qty, pid, qty))
                    cost.trip()
                    cost.read(f"pr:{pid}")
                    if cur.rowcount == 0:
                        raise OutOfStock(pid)
                    cost.write(f"pr:{pid}")
                    self.fail.tick()
                total = sum(qty * prices[pid] for pid, qty in items)
                self._q(cost, "INSERT INTO orders VALUES (?,?,?,?,?,?)",
                        (order_id, user_id, now_ms, total, idempotency_key, request_hash(items)))
                cost.read(u)  # foreign key check on users
                cost.write(u)
                self.fail.tick()
                cost.trip()
                self.db.executemany("INSERT INTO order_lines VALUES (?,?,?,?,?)",
                                    [(order_id, i, pid, qty, prices[pid]) for i, (pid, qty) in enumerate(items)])
                for pid, _ in items:
                    cost.read(f"pr:{pid}")  # foreign key check on products
                cost.write(u, len(items))
                self.fail.tick()
                self._q(cost, "COMMIT")
            except sqlite3.IntegrityError as exc:
                self.db.execute("ROLLBACK")
                raise ValueError(f"order rejected by a constraint: {exc}") from exc
            except BaseException:
                # Whatever went wrong, no transaction stays open. (A crash closes the
                # connection: then the server rolls the open transaction back.)
                self.db.execute("ROLLBACK")
                raise
        return {"order_id": order_id, "total_cents": total, "duplicate": False}, cost

    # -- 5. add review ----------------------------------------------------------
    def add_review(self, review_id: str, user_id: str, product_id: str, rating: int,
                   now_ms: int) -> tuple[dict, Cost]:
        """One INSERT, then the new average: a second statement that reads every review of the product."""
        cost = Cost(self.name, "add_review")
        with self.lock:
            try:
                self._q(cost, "INSERT INTO reviews VALUES (?,?,?,?,?)",
                        (review_id, product_id, user_id, rating, now_ms))
            except sqlite3.IntegrityError as exc:
                raise NotFound(f"{user_id} or {product_id}") from exc
            cost.read(f"pr:{product_id}")
            cost.read(f"u:{user_id}")
            cost.write(f"rv:{product_id}")
            (count, total), = self._q(cost, "SELECT COUNT(*), SUM(rating) FROM reviews WHERE product_id = ?",
                                      (product_id,))
            cost.read(f"rv:{product_id}", count)
        return {"review_id": review_id, "product_id": product_id, "rating_avg": rating_avg(total, count),
                "review_count": count}, cost

    # -- 6. also bought ---------------------------------------------------------
    def also_bought(self, product_id: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """A self-join: buyers of X, their orders, their lines, grouped by product."""
        cost = Cost(self.name, "also_bought", scatter=True)
        with self.lock:
            rows = self._q(cost, """
                WITH buyers AS (SELECT DISTINCT o.user_id FROM order_lines l
                                JOIN orders o ON o.order_id = l.order_id WHERE l.product_id = ?)
                SELECT l.product_id, p.name, COUNT(DISTINCT o.user_id) AS buyers
                FROM buyers b JOIN orders o ON o.user_id = b.user_id
                JOIN order_lines l ON l.order_id = o.order_id
                JOIN products p ON p.product_id = l.product_id
                WHERE l.product_id <> ?
                GROUP BY l.product_id, p.name ORDER BY buyers DESC, l.product_id LIMIT ?""",
                          (product_id, product_id, n))
            self._count_by_user(cost, """SELECT o.user_id, COUNT(*) FROM order_lines l
                JOIN orders o ON o.order_id = l.order_id WHERE l.product_id = ? GROUP BY o.user_id""",
                                (product_id,), per_row=2)
            self._count_by_user(cost, """SELECT o.user_id, COUNT(*) + COUNT(DISTINCT o.order_id)
                FROM orders o JOIN order_lines l ON l.order_id = o.order_id
                WHERE o.user_id IN (SELECT o2.user_id FROM order_lines l2 JOIN orders o2
                                    ON o2.order_id = l2.order_id WHERE l2.product_id = ?)
                GROUP BY o.user_id""", (product_id,))
            for (pid,) in self.db.execute("""SELECT DISTINCT l.product_id FROM order_lines l
                JOIN orders o ON o.order_id = l.order_id
                WHERE o.user_id IN (SELECT o2.user_id FROM order_lines l2 JOIN orders o2
                                    ON o2.order_id = l2.order_id WHERE l2.product_id = ?)
                  AND l.product_id <> ?""", (product_id, product_id)):
                cost.read(f"pr:{pid}")
        return [{"product_id": p, "name": nm, "buyers": b} for p, nm, b in rows], cost

    # -- 7. report --------------------------------------------------------------
    def revenue_report(self) -> tuple[list[dict], Cost]:
        """Any GROUP BY over the joined tables: one statement, a full scan of orders and lines."""
        cost = Cost(self.name, "revenue_report", scatter=True)
        with self.lock:
            rows = self._q(cost, """
                SELECT p.category, o.created_ms / ? AS month, SUM(l.qty * l.unit_price_cents), SUM(l.qty)
                FROM order_lines l JOIN orders o ON o.order_id = l.order_id
                JOIN products p ON p.product_id = l.product_id
                GROUP BY p.category, month ORDER BY p.category, month""", (MONTH_MS,))
            self._count_by_user(cost, """SELECT o.user_id, COUNT(*) + COUNT(DISTINCT o.order_id)
                FROM orders o JOIN order_lines l ON l.order_id = o.order_id GROUP BY o.user_id""")
            for (pid,) in self.db.execute("SELECT product_id FROM products"):
                cost.read(f"pr:{pid}")
        return [{"category": c, "month": m, "revenue_cents": r, "units": u} for c, m, r, u in rows], cost

    # -- schema changes and helpers ---------------------------------------------
    def rename_product(self, product_id: str, name: str) -> Cost:
        """One row changes; every join sees the new name at once."""
        cost = Cost(self.name, "rename_product")
        with self.lock:
            cur = self.db.execute("UPDATE products SET name = ? WHERE product_id = ?", (name, product_id))
            cost.trip()
            cost.read(f"pr:{product_id}", cur.rowcount)
            cost.write(f"pr:{product_id}", cur.rowcount)
        return cost

    def add_column(self, ddl: str) -> Cost:
        """``ALTER TABLE ... ADD COLUMN ... DEFAULT``: a schema change sqlite applies without rewriting rows."""
        cost = Cost(self.name, "add_column")
        with self.lock:
            self._q(cost, ddl)
        return cost

    def stock(self, product_id: str) -> int:
        """Current stock (for tests and examples)."""
        with self.lock:
            return self.db.execute("SELECT stock FROM products WHERE product_id = ?", (product_id,)).fetchone()[0]

    def counts(self) -> dict[str, int]:
        """Rows per table."""
        with self.lock:
            return {t: self.db.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0]
                    for t in ("users", "products", "orders", "order_lines", "reviews")}
