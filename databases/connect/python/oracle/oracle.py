"""Connecting a Python application to Oracle Database with python-oracledb (thin mode) and SQLAlchemy Core.

What this lesson teaches
    Everything an application needs around its SQL, in the order you meet it:
    1. connection settings from environment variables, connect and close with ``with``;
    2. bind variables (``:name`` placeholders) and WHY string formatting is a bug;
    3. fetching rows into a dataclass (``rowfactory``), and getting NUMBER(6,2) back as Decimal;
    4. a transaction: ``commit`` / ``rollback`` (Oracle never autocommits unless you ask);
    5. error handling: a unique violation is ``oracledb.IntegrityError`` with ORA-00001;
    6. the driver's own connection pool, ``oracledb.create_pool``;
    7. the same query through SQLAlchemy Core.

The data
    One tiny table ``T_CONNECT_PYTHON_BOOKS`` in the connecting user's schema. The ``T_CONNECT_PYTHON_``
    prefix is this lesson's namespace; the table is dropped and recreated on every run.

Gotchas worth remembering
    - python-oracledb runs in "thin" mode by default: pure Python, no Oracle Client libraries.
      (Its predecessor cx_Oracle always needed Instant Client.)
    - Bind variables also matter for SPEED in Oracle: the same SQL text is parsed once and its plan
      is shared from the library cache. Literals in the text make every statement new ("hard parse").
    - A NUMBER with decimals is fetched as a Python ``float`` unless you say otherwise; for money
      use an output type handler (below) or ``oracledb.defaults.fetch_decimals = True``.
      NUMBER keeps no trailing zeros either: 45.00 comes back as Decimal('45'), so format for display.
    - VARCHAR2(200) holds 200 BYTES by default: 200 letters é need 400 in UTF-8 and fail with
      ORA-12899. Write VARCHAR2(200 CHAR) for text that people type.
    - Closing a connection (or leaving ``with``) rolls back anything not committed.
    - Oracle has no transaction-aborted state: like MySQL, only the failing statement is undone.
    - A pool hands out connections only up to ``max``; the default get mode waits forever. Use
      ``POOL_GETMODE_TIMEDWAIT`` with ``wait_timeout`` so a leak fails fast instead of hanging.

Run it (from databases/, Oracle running, see docker-compose.yml)
    python connect/python/oracle/oracle.py
    ORACLE_HOST=db.example.com ORACLE_PASSWORD=secret python connect/python/oracle/oracle.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys
from contextlib import suppress
from dataclasses import dataclass
from decimal import Decimal

import oracledb

TABLE = "t_connect_python_books"


# ---------------------------------------------------------------------------
# 1. Settings and connections
# ---------------------------------------------------------------------------


def settings(env: dict[str, str] | None = None) -> dict[str, object]:
    """Connection settings from the environment, with the docker-compose values as defaults."""
    env = os.environ if env is None else env
    return {
        "host": env.get("ORACLE_HOST", "localhost"),
        "port": int(env.get("ORACLE_PORT", "1521")),
        "service": env.get("ORACLE_SERVICE", "FREEPDB1"),
        "user": env.get("ORACLE_USER", "system"),
        "password": env.get("ORACLE_PASSWORD", "tutorial"),
    }


def dsn(s: dict[str, object]) -> str:
    """Easy Connect syntax: host:port/service_name (a SERVICE, not the old SID)."""
    return f"{s['host']}:{s['port']}/{s['service']}"


def safe_url(s: dict[str, object]) -> str:
    """A URL for log lines, with the password masked (never log a real password)."""
    return f"oracle://{s['user']}:***@{dsn(s)}"


def decimal_numbers(cursor, metadata):
    """Output type handler: fetch NUMBER columns that have decimals as Decimal, not float."""
    if metadata.type_code is oracledb.DB_TYPE_NUMBER and metadata.scale and metadata.scale > 0:
        return cursor.var(Decimal, arraysize=cursor.arraysize)
    return None


def connect() -> oracledb.Connection:
    """Open one connection. Use it as ``with connect() as conn:`` so it is always closed."""
    s = settings()
    conn = oracledb.connect(user=s["user"], password=s["password"], dsn=dsn(s))
    conn.outputtypehandler = decimal_numbers
    return conn


def reset(conn: oracledb.Connection) -> None:
    """An empty table. 23ai has DROP TABLE IF EXISTS; older releases needed a PL/SQL block."""
    with conn.cursor() as cur:
        cur.execute(f"DROP TABLE IF EXISTS {TABLE} PURGE")
        cur.execute(
            f"""CREATE TABLE {TABLE} (
                    id     NUMBER(10)    GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    isbn   VARCHAR2(13)  NOT NULL CONSTRAINT {TABLE}_isbn_key UNIQUE,
                    title  VARCHAR2(200 CHAR) NOT NULL,
                    author VARCHAR2(100 CHAR) NOT NULL,
                    year   NUMBER(4)     NOT NULL,
                    price  NUMBER(6,2)   NOT NULL)"""
        )  # DDL commits implicitly in Oracle


# ---------------------------------------------------------------------------
# 2. Bind variables and 3. rows into dataclasses
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Book:
    """One row of the books table."""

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
INSERT = f"INSERT INTO {TABLE} (isbn, title, author, year, price) VALUES (:isbn, :title, :author, :year, :price)"
SELECT = f"SELECT isbn, title, author, year, price, id FROM {TABLE}"


def binds(book: Book) -> dict[str, object]:
    return {"isbn": book.isbn, "title": book.title, "author": book.author, "year": book.year, "price": book.price}


def add_book(conn: oracledb.Connection, book: Book) -> int:
    """Insert one book; ``RETURNING ... INTO`` an output bind variable gives the identity value."""
    with conn.cursor() as cur:
        new_id = cur.var(int)
        cur.execute(INSERT + " RETURNING id INTO :new_id", {**binds(book), "new_id": new_id})
        return new_id.getvalue()[0]  # DML RETURNING gives a list (one value per affected row)


def add_books(conn: oracledb.Connection, books: list[Book]) -> int:
    """executemany sends all rows in one round trip (array DML)."""
    with conn.cursor() as cur:
        cur.executemany(INSERT, [binds(b) for b in books])
        return cur.rowcount


def _as_books(cur: oracledb.Cursor) -> list[Book]:
    # Oracle returns upper-case column names; a rowfactory turns each tuple into a Book.
    cur.rowfactory = lambda isbn, title, author, year, price, id: Book(isbn, title, author, int(year), price, int(id))
    return cur.fetchall()


def find_by_title(conn: oracledb.Connection, title: str) -> list[Book]:
    """The right way: :title is a bind variable, so quotes in the value are just characters."""
    with conn.cursor() as cur:
        cur.execute(SELECT + " WHERE title = :title ORDER BY id", title=title)
        return _as_books(cur)


def unsafe_sql(title: str) -> str:
    """DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself."""
    return f"SELECT id FROM {TABLE} WHERE title = '{title}'"


def find_by_title_unsafe(conn: oracledb.Connection, title: str) -> int:
    """Runs the string-formatted query to show the damage: returns how many rows it leaked."""
    with conn.cursor() as cur:
        return len(cur.execute(unsafe_sql(title)).fetchall())


def books_by_author(conn: oracledb.Connection, author_like: str) -> list[Book]:
    with conn.cursor() as cur:
        cur.execute(SELECT + " WHERE author LIKE :pattern ORDER BY year, id", pattern=author_like)
        return _as_books(cur)


def count_books(conn: oracledb.Connection) -> int:
    with conn.cursor() as cur:
        return cur.execute(f"SELECT COUNT(*) FROM {TABLE}").fetchone()[0]


# ---------------------------------------------------------------------------
# 4. Transactions and 5. error handling
# ---------------------------------------------------------------------------


def add_books_atomically(conn: oracledb.Connection, books: list[Book]) -> None:
    """All or nothing: commit once at the end, roll back if anything fails."""
    try:
        for book in books:
            add_book(conn, book)
        conn.commit()
    except Exception:
        with suppress(oracledb.Error):  # a lost connection cannot roll back either; report the first error
            conn.rollback()
        raise


def is_unique_violation(exc: BaseException) -> bool:
    """Match on the error code: ORA-00001 has ``code == 1`` (``full_code`` is 'ORA-00001')."""
    if not isinstance(exc, oracledb.IntegrityError):
        return False
    (error,) = exc.args
    return error.code == 1


def statement_level_rollback(conn: oracledb.Connection) -> list[str]:
    """Only the failing statement is undone; the row inserted before it is still in the transaction."""
    seen = []
    add_book(conn, Book("9780201633610", "Design Patterns", "Erich Gamma", 1994, Decimal("54.99")))
    try:
        add_book(conn, BOOKS[0])  # duplicate isbn
    except oracledb.IntegrityError:
        seen.append("second insert failed with a duplicate")
    seen.append(f"inside the transaction the first insert survived: {count_books(conn)} books")
    conn.rollback()
    seen.append(f"after rollback: {count_books(conn)} books")
    return seen


# ---------------------------------------------------------------------------
# 6. The driver's connection pool
# ---------------------------------------------------------------------------


def make_pool(max_size: int = 2, wait_ms: int = 200) -> oracledb.ConnectionPool:
    """A pool of 1 to ``max_size`` sessions; asking for more waits ``wait_ms`` and then fails."""
    s = settings()
    return oracledb.create_pool(
        user=s["user"], password=s["password"], dsn=dsn(s),
        min=1, max=max_size, increment=1,
        getmode=oracledb.POOL_GETMODE_TIMEDWAIT, wait_timeout=wait_ms,
    )


def session_id(conn: oracledb.Connection) -> tuple[int, int]:
    """SID plus SERIAL#: a SID alone is reused by later sessions, the pair is unique."""
    with conn.cursor() as cur:
        cur.execute("SELECT sid, serial# FROM v$session WHERE sid = SYS_CONTEXT('USERENV', 'SID')")
        return cur.fetchone()


def sessions_used(pool: oracledb.ConnectionPool, borrows: int) -> int:
    """Borrow and return ``borrows`` times; count the distinct server sessions that served them."""
    ids = set()
    for _ in range(borrows):
        with pool.acquire() as conn:  # released back to the pool at the end of the block
            ids.add(session_id(conn))
    return len(ids)


def exhaust_pool(pool: oracledb.ConnectionPool, max_size: int) -> str:
    """Hold every connection, then ask for one more: TIMEDWAIT gives up with DPY-4005."""
    held = [pool.acquire() for _ in range(max_size)]
    try:
        with pool.acquire():
            return "got a connection (unexpected)"
    except oracledb.Error as exc:
        return exc.args[0].full_code
    finally:
        for conn in held:
            pool.release(conn)


# ---------------------------------------------------------------------------
# 7. SQLAlchemy Core
# ---------------------------------------------------------------------------


def core_demo(out) -> None:
    """The same table through SQLAlchemy Core: a Table object, select() and engine.begin()."""
    from sqlalchemy import Column, Integer, MetaData, Numeric, String, Table, create_engine, insert, select
    from sqlalchemy.engine import URL

    s = settings()
    url = URL.create("oracle+oracledb", username=s["user"], password=s["password"], host=s["host"],
                     port=s["port"], query={"service_name": s["service"]})
    # SQLAlchemy keeps its own QueuePool here. To reuse an oracledb pool instead, pass
    # creator=pool.acquire together with poolclass=NullPool.
    engine = create_engine(url, pool_size=2, max_overflow=0, pool_pre_ping=True)
    books = Table(
        TABLE, MetaData(),
        Column("id", Integer, primary_key=True), Column("isbn", String(13)), Column("title", String(200)),
        Column("author", String(100)), Column("year", Integer), Column("price", Numeric(6, 2)),
    )
    try:
        stmt = select(books.c.title, books.c.year).where(books.c.year >= 2017).order_by(books.c.year, books.c.id)
        compiled = stmt.compile(engine)
        print(f"  compiled SQL: {' '.join(str(compiled).split())}", file=out)
        print(f"  bound separately: {compiled.params}", file=out)
        with engine.begin() as conn:  # one transaction, committed when the block ends
            conn.execute(insert(books).values(isbn="9780135957059", title="The Pragmatic Programmer",
                                              author="David Thomas", year=2019, price=Decimal("49.95")))
            for title, year in conn.execute(stmt):
                print(f"  {year} {title}", file=out)
    finally:
        engine.dispose()


# ---------------------------------------------------------------------------
# The walkthrough
# ---------------------------------------------------------------------------


def describe(book: Book) -> str:
    return f"#{book.id} {book.title} by {book.author} ({book.year}) {book.price}"


def demo(out) -> None:
    """Walk through the lesson. Deterministic: the table is recreated, ids start at 1 every run."""
    print("== 1. connect and close", file=out)
    with connect() as conn:  # closes at the end of the block (uncommitted work is rolled back)
        with conn.cursor() as cur:
            cur.execute("SELECT SYS_CONTEXT('USERENV', 'CON_NAME'), USER FROM dual")
            container, user = cur.fetchone()
        print(f"  connected to pluggable database {container} as {user}", file=out)
        print(f"  server major version: {conn.version.split('.')[0]}", file=out)
        print(f"  thin mode (no Oracle Client needed): {conn.thin}", file=out)
        print(f"  autocommit by default: {conn.autocommit}", file=out)
        reset(conn)

    with connect() as conn:
        print("== 2. bind variables", file=out)
        print(f"  first insert returned id {add_book(conn, BOOKS[0])}", file=out)
        print(f"  executemany inserted {add_books(conn, BOOKS[1:])} more", file=out)
        print(f"  title with a quote, as a bind variable: {len(find_by_title(conn, BOOKS[2].title))} row", file=out)
        print(f"  string formatting builds: {unsafe_sql(INJECTION)}", file=out)
        print(f"    -> {find_by_title_unsafe(conn, INJECTION)} rows: every book leaked (SQL injection)", file=out)
        print(f"  bind variable, same input: {len(find_by_title(conn, INJECTION))} rows", file=out)
        conn.commit()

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
        except oracledb.IntegrityError:
            print(f"  batch with a duplicate rolled back: still {count_books(conn)} books", file=out)
        add_books_atomically(conn, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        print(f"  clean batch committed: now {count_books(conn)} books", file=out)
        print("  note: the failed batch still used identity values, so ids have a gap", file=out)

        print("== 5. error handling", file=out)
        try:
            add_book(conn, BOOKS[0])
        except oracledb.DatabaseError as exc:
            (error,) = exc.args
            print(f"  {type(exc).__name__}: {error.full_code}, code {error.code}", file=out)
            print(f"  is_unique_violation: {is_unique_violation(exc)}", file=out)
        conn.rollback()
        for line in statement_level_rollback(conn):
            print(f"  {line}", file=out)

    print("== 6. connection pool (oracledb.create_pool)", file=out)
    pool = make_pool(max_size=2)
    try:
        print(f"  5 borrows were served by at most 2 server sessions: {sessions_used(pool, 5) <= 2}", file=out)
        print(f"  borrowing a third with max=2: {exhaust_pool(pool, 2)}", file=out)
    finally:
        pool.close(force=True)

    print("== 7. SQLAlchemy Core", file=out)
    core_demo(out)


def main() -> None:
    print(f"connecting to {safe_url(settings())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
