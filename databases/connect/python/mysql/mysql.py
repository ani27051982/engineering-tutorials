"""Connecting a Python application to MySQL with PyMySQL, a SQLAlchemy connection pool and SQLAlchemy Core.

What this lesson teaches
    Everything an application needs around its SQL, in the order you meet it:
    1. connection settings from environment variables, connect and close with ``with``;
    2. parameterised queries (``%s`` placeholders) and WHY string formatting is a bug;
    3. fetching rows into a dataclass (``DictCursor`` + ``Book(**row)``);
    4. a transaction: ``begin`` / ``commit`` / ``rollback``;
    5. error handling: a unique violation is ``pymysql.err.IntegrityError`` with error code 1062;
    6. a connection pool (PyMySQL has none of its own: SQLAlchemy's QueuePool does the job);
    7. the same query through SQLAlchemy Core.

The data
    One tiny ``books`` table in the database ``t_connect_python`` (created if missing; the table is
    dropped and recreated on every run, so the lesson is re-runnable and touches nothing else).

Gotchas worth remembering
    - PyMySQL interpolates parameters on the CLIENT: it escapes each value for the connection's
      character set and then sends one SQL string. That is safe; your own f-string is not, because
      you skip the escaping. (mysql-connector-python can use server-side prepared statements.)
    - ``with pymysql.connect(...) as conn`` only CLOSES the connection. It does not commit:
      uncommitted work is rolled back by the server. psycopg commits; PyMySQL does not.
    - A failed statement in MySQL rolls back only that statement. The transaction stays open with
      the earlier rows in it, so you must decide to roll back (PostgreSQL forces you to). A
      deadlock (error 1213) is different: it rolls back the whole transaction, so start again.
    - DDL (CREATE, DROP, ALTER) commits the open transaction implicitly.
    - The server closes idle connections after ``wait_timeout`` (8 hours by default); a pool needs
      ``pool_pre_ping`` or ``pool_recycle`` so it never lends out a dead connection.

Run it (from databases/, MySQL running, see docker-compose.yml)
    python connect/python/mysql/mysql.py
    MYSQL_HOST=db.example.com MYSQL_PASSWORD=secret python connect/python/mysql/mysql.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys
from contextlib import suppress
from dataclasses import dataclass
from decimal import Decimal

import pymysql
import pymysql.cursors
from pymysql.constants import ER

DATABASE = "t_connect_python"
TABLE = "books"


# ---------------------------------------------------------------------------
# 1. Settings and connections
# ---------------------------------------------------------------------------


def settings(env: dict[str, str] | None = None) -> dict[str, object]:
    """Connection settings from the environment, with the docker-compose values as defaults."""
    env = os.environ if env is None else env
    return {
        "host": env.get("MYSQL_HOST", "127.0.0.1"),
        "port": int(env.get("MYSQL_PORT", "3306")),
        "user": env.get("MYSQL_USER", "root"),
        "password": env.get("MYSQL_PASSWORD", "tutorial"),
    }


def safe_url(s: dict[str, object]) -> str:
    """A URL for log lines, with the password masked (never log a real password)."""
    return f"mysql://{s['user']}:***@{s['host']}:{s['port']}/{DATABASE}"


def connect(database: str | None = DATABASE, **kwargs) -> pymysql.connections.Connection:
    """Open one connection. Use it as ``with connect() as conn:`` so it is always closed.

    ``utf8mb4`` is real UTF-8 (MySQL's old ``utf8`` stops at 3 bytes and cannot store emoji).
    """
    return pymysql.connect(**settings(), database=database, charset="utf8mb4", autocommit=False, **kwargs)


def reset() -> None:
    """Create the lesson's database and an empty ``books`` table (drops only our own table)."""
    with connect(database=None) as conn, conn.cursor() as cur:
        cur.execute(f"CREATE DATABASE IF NOT EXISTS {DATABASE}")
        cur.execute(f"DROP TABLE IF EXISTS {DATABASE}.{TABLE}")
        cur.execute(
            f"""CREATE TABLE {DATABASE}.{TABLE} (
                    id     INT          AUTO_INCREMENT PRIMARY KEY,
                    isbn   VARCHAR(13)  NOT NULL,
                    title  VARCHAR(200) NOT NULL,
                    author VARCHAR(100) NOT NULL,
                    year   INT          NOT NULL,
                    price  DECIMAL(6,2) NOT NULL,
                    CONSTRAINT books_isbn_key UNIQUE (isbn))"""
        )  # DDL commits by itself: no conn.commit() needed (or possible to undo)


# ---------------------------------------------------------------------------
# 2. Parameterised queries and 3. rows into dataclasses
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Book:
    """One row of ``books``. Field names match the column names, so ``Book(**row)`` works."""

    isbn: str
    title: str
    author: str
    year: int
    price: Decimal
    id: int | None = None


BOOKS = [
    Book("9780134685991", "Effective Java", "Joshua Bloch", 2018, Decimal("45.00")),
    Book("9781449373320", "Designing Data-Intensive Applications", "Martin Kleppmann", 2017, Decimal("39.99")),
    Book("9780321842688", "Hacker's Delight", "Henry S. Warren", 2012, Decimal("49.99")),
    Book("9781492056355", "Fluent Python", "Luciano Ramalho", 2022, Decimal("59.99")),
]
INJECTION = "x' OR '1'='1"
INSERT = f"INSERT INTO {TABLE} (isbn, title, author, year, price) VALUES (%s, %s, %s, %s, %s)"
COLUMNS = "id, isbn, title, author, year, price"


def add_book(conn, book: Book) -> int:
    """Insert one book and return the AUTO_INCREMENT id (``lastrowid``, MySQL has no RETURNING)."""
    with conn.cursor() as cur:
        cur.execute(INSERT, (book.isbn, book.title, book.author, book.year, book.price))
        return cur.lastrowid


def add_books(conn, books: list[Book]) -> int:
    """executemany: PyMySQL rewrites an INSERT ... VALUES into ONE multi-row INSERT (fast)."""
    with conn.cursor() as cur:
        return cur.executemany(INSERT, [(b.isbn, b.title, b.author, b.year, b.price) for b in books])


def find_by_title(conn, title: str) -> list[Book]:
    """The right way: the driver escapes the value, so quotes in it are just characters."""
    with conn.cursor(pymysql.cursors.DictCursor) as cur:
        cur.execute(f"SELECT {COLUMNS} FROM {TABLE} WHERE title = %s ORDER BY id", (title,))
        return [Book(**row) for row in cur.fetchall()]


def unsafe_sql(title: str) -> str:
    """DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself."""
    return f"SELECT id FROM {TABLE} WHERE title = '{title}'"


def find_by_title_unsafe(conn, title: str) -> int:
    """Runs the string-formatted query to show the damage: returns how many rows it leaked."""
    with conn.cursor() as cur:
        return cur.execute(unsafe_sql(title))


def books_by_author(conn, author_like: str) -> list[Book]:
    """DictCursor gives column-name keys, and the dataclass gives them types and a repr."""
    with conn.cursor(pymysql.cursors.DictCursor) as cur:
        cur.execute(f"SELECT {COLUMNS} FROM {TABLE} WHERE author LIKE %s ORDER BY year, id", (author_like,))
        return [Book(**row) for row in cur.fetchall()]


def count_books(conn) -> int:
    with conn.cursor() as cur:
        cur.execute(f"SELECT COUNT(*) FROM {TABLE}")
        return cur.fetchone()[0]


# ---------------------------------------------------------------------------
# 4. Transactions and 5. error handling
# ---------------------------------------------------------------------------


def add_books_atomically(conn, books: list[Book]) -> None:
    """All or nothing. MySQL keeps the transaction open after an error, so WE roll back."""
    conn.begin()
    try:
        for book in books:
            add_book(conn, book)
        conn.commit()
    except Exception:
        with suppress(pymysql.MySQLError):  # a lost connection cannot roll back either; report the first error
            conn.rollback()
        raise


def is_unique_violation(exc: BaseException) -> bool:
    """Match on the error code (1062, ER_DUP_ENTRY), not on the message text."""
    return isinstance(exc, pymysql.err.IntegrityError) and exc.args[0] == ER.DUP_ENTRY


def statement_level_rollback(conn) -> list[str]:
    """Only the failing statement is undone; the row inserted before it is still in the transaction."""
    seen = []
    conn.begin()
    add_book(conn, Book("9780201633610", "Design Patterns", "Erich Gamma", 1994, Decimal("54.99")))
    try:
        add_book(conn, BOOKS[0])  # duplicate isbn
    except pymysql.err.IntegrityError:
        seen.append("second insert failed with a duplicate")
    seen.append(f"inside the transaction the first insert survived: {count_books(conn)} books")
    conn.rollback()
    seen.append(f"after rollback: {count_books(conn)} books")
    conn.commit()  # end the read transaction the SELECT above opened
    return seen


# ---------------------------------------------------------------------------
# 6. Connection pool (SQLAlchemy's QueuePool) and 7. SQLAlchemy Core
# ---------------------------------------------------------------------------


def make_engine(pool_size: int = 2, timeout: float = 0.2):
    """An Engine owns a QueuePool. PyMySQL has no pool, so this is how MySQL apps usually pool."""
    from sqlalchemy import create_engine
    from sqlalchemy.engine import URL

    s = settings()
    # URL.create escapes special characters in the password; a hand-written URL string would not.
    url = URL.create("mysql+pymysql", username=s["user"], password=s["password"], host=s["host"],
                     port=s["port"], database=DATABASE, query={"charset": "utf8mb4"})
    return create_engine(
        url,
        pool_size=pool_size,   # connections kept open
        max_overflow=0,        # no extra connections beyond pool_size
        pool_timeout=timeout,  # seconds to wait for a free connection before TimeoutError
        pool_pre_ping=True,    # test a connection before lending it (survives wait_timeout)
        pool_recycle=3600,     # and replace any connection older than an hour
    )


def sessions_used(engine, borrows: int) -> int:
    """Borrow and return ``borrows`` times; count the distinct server sessions that served them."""
    from sqlalchemy import text

    ids = set()
    for _ in range(borrows):
        with engine.connect() as conn:  # back to the pool (rolled back) at the end of the block
            ids.add(conn.execute(text("SELECT CONNECTION_ID()")).scalar_one())
    return len(ids)


def exhaust_pool(engine, pool_size: int) -> str:
    """Hold every connection, then ask for one more: the caller waits pool_timeout, then fails."""
    from sqlalchemy.exc import TimeoutError as PoolTimeout

    held = [engine.connect() for _ in range(pool_size)]
    try:
        with engine.connect():
            return "got a connection (unexpected)"
    except PoolTimeout:
        return "sqlalchemy.exc.TimeoutError"
    finally:
        for conn in held:
            conn.close()  # close() on a pooled connection returns it to the pool


def core_demo(engine, out) -> None:
    """The same table through SQLAlchemy Core: a Table object, select() and engine.begin()."""
    from sqlalchemy import Column, Integer, MetaData, Numeric, String, Table, insert, select

    books = Table(
        TABLE, MetaData(),
        Column("id", Integer, primary_key=True), Column("isbn", String(13)), Column("title", String(200)),
        Column("author", String(100)), Column("year", Integer), Column("price", Numeric(6, 2)),
    )
    stmt = select(books.c.title, books.c.year).where(books.c.year >= 2017).order_by(books.c.year, books.c.id)
    compiled = stmt.compile(engine)
    print(f"  compiled SQL: {' '.join(str(compiled).split())}", file=out)
    print(f"  bound separately: {compiled.params}", file=out)
    with engine.begin() as conn:  # one transaction, committed when the block ends
        conn.execute(insert(books).values(isbn="9780135957059", title="The Pragmatic Programmer",
                                          author="David Thomas", year=2019, price=Decimal("49.95")))
        for title, year in conn.execute(stmt):
            print(f"  {year} {title}", file=out)


# ---------------------------------------------------------------------------
# The walkthrough
# ---------------------------------------------------------------------------


def describe(book: Book) -> str:
    return f"#{book.id} {book.title} by {book.author} ({book.year}) {book.price}"


def demo(out) -> None:
    """Walk through the lesson. Deterministic: the table is recreated, ids start at 1 every run."""
    print("== 1. connect and close", file=out)
    reset()
    with connect() as conn:  # closes at the end of the block; it does NOT commit
        with conn.cursor() as cur:
            cur.execute("SELECT DATABASE(), CURRENT_USER()")
            db, user = cur.fetchone()
        print(f"  connected to database {db} as {user}", file=out)
        print(f"  server major version: {'.'.join(conn.get_server_info().split('.')[:2])}", file=out)
        print(f"  autocommit by default: {conn.get_autocommit()}", file=out)
    print(f"  closed after the with block: {not conn.open}", file=out)

    with connect() as conn:
        print("== 2. parameterised queries", file=out)
        print(f"  first insert returned id {add_book(conn, BOOKS[0])}", file=out)
        print(f"  executemany inserted {add_books(conn, BOOKS[1:])} more", file=out)
        print(f"  title with a quote, as a parameter: {len(find_by_title(conn, BOOKS[2].title))} row", file=out)
        print(f"  string formatting builds: {unsafe_sql(INJECTION)}", file=out)
        print(f"    -> {find_by_title_unsafe(conn, INJECTION)} rows: every book leaked (SQL injection)", file=out)
        print(f"  parameterised, same input: {len(find_by_title(conn, INJECTION))} rows", file=out)
        conn.commit()  # without this, closing the connection would throw the four rows away

        print("== 3. rows into dataclasses", file=out)
        for book in books_by_author(conn, "%"):
            print(f"  {describe(book)}", file=out)
        print(f"  {books_by_author(conn, 'Martin%')[0]!r}", file=out)

        print("== 4. transactions", file=out)
        try:
            add_books_atomically(conn, [
                Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
                BOOKS[1],  # duplicate isbn: the whole batch must disappear
            ])
        except pymysql.err.IntegrityError:
            print(f"  batch with a duplicate rolled back: still {count_books(conn)} books", file=out)
        add_books_atomically(conn, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        print(f"  clean batch committed: now {count_books(conn)} books", file=out)
        print("  note: the failed batch still used AUTO_INCREMENT values, so ids have a gap", file=out)
        conn.commit()

        print("== 5. error handling", file=out)
        try:
            add_book(conn, BOOKS[0])
        except pymysql.MySQLError as exc:
            print(f"  {type(exc).__name__}: code {exc.args[0]}, {exc.args[1]}", file=out)
            print(f"  is_unique_violation: {is_unique_violation(exc)}", file=out)
        conn.rollback()
        for line in statement_level_rollback(conn):
            print(f"  {line}", file=out)

    print("== 6. connection pool (SQLAlchemy QueuePool)", file=out)
    engine = make_engine(pool_size=2)
    try:
        print(f"  5 borrows were served by at most 2 server sessions: {sessions_used(engine, 5) <= 2}", file=out)
        print(f"  borrowing a third with pool_size=2: {exhaust_pool(engine, 2)}", file=out)
        print("== 7. SQLAlchemy Core", file=out)
        core_demo(engine, out)
    finally:
        engine.dispose()  # closes the pooled connections


def main() -> None:
    print(f"connecting to {safe_url(settings())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
