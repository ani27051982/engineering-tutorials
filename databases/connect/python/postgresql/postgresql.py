"""Connecting a Python application to PostgreSQL with psycopg 3, psycopg_pool and SQLAlchemy Core.

What this lesson teaches
    Everything an application needs around its SQL, in the order you meet it:
    1. connection settings from environment variables, connect and close with ``with``;
    2. parameterised queries (``%s`` placeholders) and WHY string formatting is a bug;
    3. fetching rows straight into a dataclass (``class_row``);
    4. a transaction: all rows or none;
    5. error handling: a unique violation is ``psycopg.errors.UniqueViolation``, SQLSTATE 23505;
    6. a connection pool (``psycopg_pool.ConnectionPool``) and what happens when it runs dry;
    7. the same query through SQLAlchemy Core, which binds parameters for you too.

The data
    One tiny ``books`` table in the schema ``t_connect_python`` (created if missing, the table is
    dropped and recreated on every run, so the lesson is re-runnable and touches nothing else).

Gotchas worth remembering
    - psycopg 3 always uses ``%s`` (or ``%(name)s``) whatever the column type, and the values travel
      separately from the SQL text (server-side binding). Never build SQL with f-strings or ``%``.
    - A connection is NOT in autocommit mode: the first statement opens a transaction. Leaving
      ``with psycopg.connect(...)`` commits on success, rolls back on an exception, then closes.
    - ``with conn.transaction()`` commits only if no transaction was open yet. After an earlier
      statement, even a SELECT, it is a savepoint: call ``conn.commit()`` as well.
    - After any error inside a transaction PostgreSQL refuses every further statement
      ("current transaction is aborted") until you roll back. MySQL and SQL Server do not.
    - ``pool.connection()`` gives the connection back at the end of the ``with`` block and commits
      (or rolls back) for you. Size the pool for the database, not for your thread count.

Run it (from databases/, PostgreSQL running, see docker-compose.yml)
    python connect/python/postgresql/postgresql.py
    PG_HOST=db.example.com PG_PASSWORD=secret python connect/python/postgresql/postgresql.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys
from dataclasses import dataclass
from decimal import Decimal

import psycopg
from psycopg.conninfo import make_conninfo
from psycopg.rows import class_row
from psycopg_pool import ConnectionPool, PoolTimeout

SCHEMA = "t_connect_python"
TABLE = f"{SCHEMA}.books"


# ---------------------------------------------------------------------------
# 1. Settings and connections
# ---------------------------------------------------------------------------


def settings(env: dict[str, str] | None = None) -> dict[str, object]:
    """Connection settings from the environment, with the docker-compose values as defaults.

    Twelve-factor style: the code never contains a host or a password, so the same file runs on a
    laptop, in CI (service containers) and in production.
    """
    env = os.environ if env is None else env
    return {
        "host": env.get("PG_HOST", "localhost"),
        "port": int(env.get("PG_PORT", "5432")),
        "user": env.get("PG_USER", "tutorial"),
        "password": env.get("PG_PASSWORD", "tutorial"),
        "dbname": env.get("PG_DATABASE", "tutorial"),
    }


def safe_url(s: dict[str, object]) -> str:
    """A URL for log lines, with the password masked (never log a real password)."""
    return f"postgresql://{s['user']}:***@{s['host']}:{s['port']}/{s['dbname']}"


def conninfo(s: dict[str, object]) -> str:
    """A libpq connection string; ``make_conninfo`` quotes values with spaces or quotes for us."""
    return make_conninfo(**{k: str(v) for k, v in s.items()}, application_name="t_connect_python")


def connect(**kwargs) -> psycopg.Connection:
    """Open one connection. Use it as ``with connect() as conn:`` so it is always closed."""
    return psycopg.connect(conninfo(settings()), **kwargs)


def reset(conn: psycopg.Connection) -> None:
    """Create the lesson's schema and an empty ``books`` table (drops only our own table)."""
    with conn.transaction():  # DDL is transactional in PostgreSQL: all of it or none
        conn.execute(f"CREATE SCHEMA IF NOT EXISTS {SCHEMA}")
        conn.execute(f"DROP TABLE IF EXISTS {TABLE}")
        conn.execute(
            f"""CREATE TABLE {TABLE} (
                    id     integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    isbn   varchar(13)  NOT NULL CONSTRAINT books_isbn_key UNIQUE,
                    title  varchar(200) NOT NULL,
                    author varchar(100) NOT NULL,
                    year   integer      NOT NULL,
                    price  numeric(6,2) NOT NULL)"""
        )


# ---------------------------------------------------------------------------
# 2. Parameterised queries and 3. rows into dataclasses
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Book:
    """One row of ``books``. Field names match the column names, which is what class_row needs."""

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


def add_book(conn: psycopg.Connection, book: Book) -> int:
    """Insert one book and return the generated id (RETURNING saves a second round trip)."""
    row = conn.execute(
        f"INSERT INTO {TABLE} (isbn, title, author, year, price) VALUES (%s, %s, %s, %s, %s) RETURNING id",
        (book.isbn, book.title, book.author, book.year, book.price),
    ).fetchone()
    return row[0]


def add_books(conn: psycopg.Connection, books: list[Book]) -> int:
    """Insert many books with one prepared statement (executemany pipelines the rows)."""
    with conn.cursor() as cur:
        cur.executemany(
            f"INSERT INTO {TABLE} (isbn, title, author, year, price) "
            "VALUES (%(isbn)s, %(title)s, %(author)s, %(year)s, %(price)s)",
            [vars(b) for b in books],
        )
        return len(books)


def find_by_title(conn: psycopg.Connection, title: str) -> list[Book]:
    """The right way: the title is sent as a value, so quotes in it are just characters."""
    with conn.cursor(row_factory=class_row(Book)) as cur:
        cur.execute(f"SELECT id, isbn, title, author, year, price FROM {TABLE} WHERE title = %s ORDER BY id", (title,))
        return cur.fetchall()


def unsafe_sql(title: str) -> str:
    """DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself."""
    return f"SELECT id FROM {TABLE} WHERE title = '{title}'"


def find_by_title_unsafe(conn: psycopg.Connection, title: str) -> int:
    """Runs the string-formatted query to show the damage: returns how many rows it leaked."""
    # No driver can stop this: by the time it sees the text, the input is already part of the SQL.
    return len(conn.execute(unsafe_sql(title)).fetchall())


def books_by_author(conn: psycopg.Connection, author_like: str) -> list[Book]:
    """Rows come back as Book objects: no tuple indexes scattered through the code."""
    with conn.cursor(row_factory=class_row(Book)) as cur:
        cur.execute(
            f"SELECT id, isbn, title, author, year, price FROM {TABLE} WHERE author LIKE %s ORDER BY year, id",
            (author_like,),
        )
        return cur.fetchall()


def count_books(conn: psycopg.Connection) -> int:
    return conn.execute(f"SELECT count(*) FROM {TABLE}").fetchone()[0]


# ---------------------------------------------------------------------------
# 4. Transactions and 5. error handling
# ---------------------------------------------------------------------------


def add_books_atomically(conn: psycopg.Connection, books: list[Book]) -> None:
    """All or nothing: ``conn.transaction()`` rolls the batch back if anything raises.

    It commits at the end only if it also opened the transaction. If one is already open (any
    earlier SELECT opens one), the block is a savepoint and ``conn.commit()`` is still needed.
    """
    with conn.transaction():
        for book in books:
            add_book(conn, book)


def is_unique_violation(exc: BaseException) -> bool:
    """Match on the SQLSTATE class, not on the message text (messages are translated)."""
    return isinstance(exc, psycopg.errors.UniqueViolation) and exc.sqlstate == "23505"


def aborted_transaction_gotcha(conn: psycopg.Connection) -> list[str]:
    """After an error PostgreSQL ignores the rest of the transaction until ROLLBACK."""
    seen = []
    try:
        add_book(conn, BOOKS[0])  # duplicate isbn: fails
    except psycopg.errors.UniqueViolation:
        seen.append("insert failed: UniqueViolation")
    try:
        count_books(conn)  # even a harmless SELECT now fails
    except psycopg.errors.InFailedSqlTransaction:
        seen.append("next SELECT failed: InFailedSqlTransaction")
    conn.rollback()
    seen.append(f"after rollback: {count_books(conn)} books")
    conn.commit()
    return seen


# ---------------------------------------------------------------------------
# 6. Connection pool
# ---------------------------------------------------------------------------


def make_pool(max_size: int = 2, timeout: float = 0.5, startup_timeout: float = 5.0) -> ConnectionPool:
    """A small pool. ``wait=True`` waits for min_size sessions, so a bad password fails at startup.

    Without it the constructor returns at once, connects in the background and only logs errors.
    """
    pool = ConnectionPool(conninfo(settings()), min_size=1, max_size=max_size, timeout=timeout, open=False)
    pool.open(wait=True, timeout=startup_timeout)  # raises PoolTimeout and closes the pool
    return pool


def backend_pid(conn: psycopg.Connection) -> int:
    """The server process serving this session: the same pid means the same physical connection."""
    return conn.execute("SELECT pg_backend_pid()").fetchone()[0]


def sessions_used(pool: ConnectionPool, borrows: int) -> int:
    """Borrow and return ``borrows`` times; count the distinct server sessions that served them.

    A plain ``connect()`` would start a new server process every time (a few milliseconds and a
    few MB of server memory each). A pool keeps its sessions open and lends them out again.
    """
    pids = set()
    for _ in range(borrows):
        with pool.connection() as conn:  # returned (and committed) at the end of the block
            pids.add(backend_pid(conn))
    return len(pids)


def exhaust_pool(pool: ConnectionPool, max_size: int) -> str:
    """Hold every connection, then ask for one more: the caller waits ``timeout`` and gets PoolTimeout."""
    held = [pool.getconn() for _ in range(max_size)]
    try:
        with pool.connection(timeout=0.2):
            return "got a connection (unexpected)"
    except PoolTimeout:
        return "PoolTimeout"
    finally:
        for conn in held:
            pool.putconn(conn)  # always give connections back, or the pool leaks them


# ---------------------------------------------------------------------------
# 7. SQLAlchemy Core
# ---------------------------------------------------------------------------


def core_demo(out) -> None:
    """The same table through SQLAlchemy Core: a Table object, select() and engine.begin()."""
    from sqlalchemy import Column, Integer, MetaData, Numeric, String, Table, create_engine, insert, select
    from sqlalchemy.engine import URL

    s = settings()
    # URL.create escapes special characters in the password; a hand-written URL string would not.
    url = URL.create("postgresql+psycopg", username=s["user"], password=s["password"],
                     host=s["host"], port=s["port"], database=s["dbname"])
    engine = create_engine(url, pool_size=2, max_overflow=0, pool_pre_ping=True)
    books = Table(
        "books", MetaData(schema=SCHEMA),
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
        engine.dispose()  # closes the engine's pooled connections


# ---------------------------------------------------------------------------
# The walkthrough
# ---------------------------------------------------------------------------


def describe(book: Book) -> str:
    return f"#{book.id} {book.title} by {book.author} ({book.year}) {book.price}"


def demo(out) -> None:
    """Walk through the lesson. Deterministic: the table is recreated, ids start at 1 every run."""
    print("== 1. connect and close", file=out)
    with connect() as conn:  # commits and closes at the end of the block
        print(f"  connected to database {conn.info.dbname} as {conn.info.user}", file=out)
        print(f"  server major version: {conn.info.server_version // 10000}", file=out)
        print(f"  autocommit by default: {conn.autocommit}", file=out)
        reset(conn)
    print(f"  closed after the with block: {conn.closed}", file=out)

    with connect() as conn:
        print("== 2. parameterised queries", file=out)
        print(f"  first insert returned id {add_book(conn, BOOKS[0])}", file=out)
        print(f"  executemany inserted {add_books(conn, BOOKS[1:])} more", file=out)
        print(f"  title with a quote, as a parameter: {len(find_by_title(conn, BOOKS[2].title))} row", file=out)
        print(f"  string formatting builds: {unsafe_sql(INJECTION)}", file=out)
        print(f"    -> {find_by_title_unsafe(conn, INJECTION)} rows: every book leaked (SQL injection)", file=out)
        print(f"  parameterised, same input: {len(find_by_title(conn, INJECTION))} rows", file=out)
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
        except psycopg.errors.UniqueViolation:
            print(f"  batch with a duplicate rolled back: still {count_books(conn)} books", file=out)
        add_books_atomically(conn, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        conn.commit()  # the SELECTs above had opened a transaction, so the batch was a savepoint
        print(f"  clean batch committed: now {count_books(conn)} books", file=out)
        print("  note: the failed batch still used identity values, so ids have a gap", file=out)
        conn.commit()

        print("== 5. error handling", file=out)
        try:
            with conn.transaction():
                add_book(conn, BOOKS[0])
        except psycopg.Error as exc:
            print(f"  {type(exc).__name__}: sqlstate {exc.sqlstate}, constraint {exc.diag.constraint_name}", file=out)
            print(f"  is_unique_violation: {is_unique_violation(exc)}", file=out)
        for line in aborted_transaction_gotcha(conn):
            print(f"  {line}", file=out)

    print("== 6. connection pool", file=out)
    with make_pool(max_size=2) as pool:
        print(f"  5 borrows were served by at most 2 server sessions: {sessions_used(pool, 5) <= 2}", file=out)
        print(f"  borrowing a third with max_size=2: {exhaust_pool(pool, 2)}", file=out)
    print(f"  pool closed: {pool.closed}", file=out)

    print("== 7. SQLAlchemy Core", file=out)
    core_demo(out)


def main() -> None:
    print(f"connecting to {safe_url(settings())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
