"""Connecting a Python application to SQL Server with pymssql, a SQLAlchemy connection pool and SQLAlchemy Core.

What this lesson teaches
    Everything an application needs around its SQL, in the order you meet it:
    1. connection settings from environment variables, connect and close with ``with``;
    2. parameterised queries (``%s`` placeholders) and WHY string formatting is a bug;
    3. fetching rows into a dataclass (``as_dict=True`` + ``Book(**row)``);
    4. a transaction: ``commit`` / ``rollback``, and what ``SET XACT_ABORT ON`` changes;
    5. error handling: a unique violation is ``pymssql.IntegrityError`` with error 2627 (2601 for an index);
    6. a connection pool (pymssql has none of its own: SQLAlchemy's QueuePool does the job);
    7. the same query through SQLAlchemy Core.

The data
    One tiny ``dbo.books`` table in the database ``t_connect_python`` (created if missing; the table
    is dropped and recreated on every run, so the lesson is re-runnable and touches nothing else).

Gotchas worth remembering
    - pymssql (built on FreeTDS) substitutes parameters on the CLIENT, quoting each value. That is
      safe; your own f-string is not. pyodbc with Microsoft's ODBC Driver 18 binds on the server
      (``?`` placeholders) and is the other common choice.
    - ``tds_version="7.4"`` asks for the protocol version of SQL Server 2012 and later; an older
      FreeTDS default may mangle dates and big strings.
    - With autocommit off pymssql opens a transaction for you; closing the connection rolls it back.
    - By default (XACT_ABORT OFF) a constraint error undoes only the failing statement and the
      transaction stays open. ``SET XACT_ABORT ON`` makes any error roll back the whole transaction
      (only a plain RAISERROR does not; THROW does), which is what most applications actually want.
    - pymssql does not ask for encryption: against this container ``encrypt_option`` in
      sys.dm_exec_connections says FALSE, so rows cross the network as plain text. Pass
      ``encryption="require"`` to connect() for a server that is not on your own computer.
    - The error text from pymssql is bytes with a FreeTDS trailer; match on the number, not the text.

Run it (from databases/, SQL Server running, see docker-compose.yml)
    python connect/python/sqlserver/sqlserver.py
    MSSQL_HOST=db.example.com MSSQL_PASSWORD=secret python connect/python/sqlserver/sqlserver.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import os
import sys
from contextlib import suppress
from dataclasses import dataclass
from decimal import Decimal

import pymssql

DATABASE = "t_connect_python"
TABLE = "dbo.books"
UNIQUE_CONSTRAINT, UNIQUE_INDEX = 2627, 2601


# ---------------------------------------------------------------------------
# 1. Settings and connections
# ---------------------------------------------------------------------------


def settings(env: dict[str, str] | None = None) -> dict[str, object]:
    """Connection settings from the environment, with the docker-compose values as defaults."""
    env = os.environ if env is None else env
    return {
        "host": env.get("MSSQL_HOST", "localhost"),
        "port": int(env.get("MSSQL_PORT", "1433")),
        "user": env.get("MSSQL_USER", "sa"),
        "password": env.get("MSSQL_PASSWORD", "Tutorial_Pass1"),
    }


def safe_url(s: dict[str, object]) -> str:
    """A URL for log lines, with the password masked (never log a real password)."""
    return f"mssql://{s['user']}:***@{s['host']}:{s['port']}/{DATABASE}"


def connect(database: str = DATABASE, autocommit: bool = False) -> pymssql.Connection:
    """Open one connection. Use it as ``with connect() as conn:`` so it is always closed."""
    s = settings()
    return pymssql.connect(
        server=s["host"], port=str(s["port"]), user=s["user"], password=s["password"],
        database=database, autocommit=autocommit, tds_version="7.4", appname="t_connect_python",
    )


def reset() -> None:
    """Create the lesson's database and an empty ``books`` table (drops only our own table)."""
    # CREATE DATABASE cannot run inside a transaction, hence autocommit on the master connection.
    with connect(database="master", autocommit=True) as conn, conn.cursor() as cur:
        cur.execute(f"IF DB_ID('{DATABASE}') IS NULL CREATE DATABASE [{DATABASE}]")
    with connect(autocommit=True) as conn, conn.cursor() as cur:
        cur.execute(f"DROP TABLE IF EXISTS {TABLE}")
        cur.execute(
            f"""CREATE TABLE {TABLE} (
                    id     INT           IDENTITY(1,1) PRIMARY KEY,
                    isbn   VARCHAR(13)   NOT NULL CONSTRAINT books_isbn_key UNIQUE,
                    title  NVARCHAR(200) NOT NULL,
                    author NVARCHAR(100) NOT NULL,
                    year   INT           NOT NULL,
                    price  DECIMAL(6,2)  NOT NULL)"""
        )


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
COLUMNS = "id, isbn, title, author, year, price"


def add_book(conn: pymssql.Connection, book: Book) -> int:
    """Insert one book; ``OUTPUT INSERTED.id`` returns the identity value in the same round trip."""
    with conn.cursor() as cur:
        cur.execute(
            f"INSERT INTO {TABLE} (isbn, title, author, year, price) OUTPUT INSERTED.id VALUES (%s, %s, %s, %s, %s)",
            (book.isbn, book.title, book.author, book.year, book.price),
        )
        return cur.fetchone()[0]


def add_books(conn: pymssql.Connection, books: list[Book]) -> int:
    """executemany runs the INSERT once per row (pymssql has no array binding)."""
    with conn.cursor() as cur:
        cur.executemany(
            f"INSERT INTO {TABLE} (isbn, title, author, year, price) "
            "VALUES (%(isbn)s, %(title)s, %(author)s, %(year)s, %(price)s)",
            [{k: v for k, v in vars(b).items() if k != "id"} for b in books],
        )
        return len(books)


def find_by_title(conn: pymssql.Connection, title: str) -> list[Book]:
    """The right way: the driver quotes the value, so quotes in it are just characters."""
    with conn.cursor(as_dict=True) as cur:
        cur.execute(f"SELECT {COLUMNS} FROM {TABLE} WHERE title = %s ORDER BY id", (title,))
        return [Book(**row) for row in cur.fetchall()]


def unsafe_sql(title: str) -> str:
    """DO NOT DO THIS. Pasting input into SQL text lets the input change the query itself."""
    return f"SELECT id FROM {TABLE} WHERE title = '{title}'"


def find_by_title_unsafe(conn: pymssql.Connection, title: str) -> int:
    """Runs the string-formatted query to show the damage: returns how many rows it leaked."""
    with conn.cursor() as cur:
        cur.execute(unsafe_sql(title))
        return len(cur.fetchall())


def books_by_author(conn: pymssql.Connection, author_like: str) -> list[Book]:
    with conn.cursor(as_dict=True) as cur:
        cur.execute(f"SELECT {COLUMNS} FROM {TABLE} WHERE author LIKE %s ORDER BY year, id", (author_like,))
        return [Book(**row) for row in cur.fetchall()]


def count_books(conn: pymssql.Connection) -> int:
    with conn.cursor() as cur:
        cur.execute(f"SELECT COUNT(*) FROM {TABLE}")
        return cur.fetchone()[0]


# ---------------------------------------------------------------------------
# 4. Transactions and 5. error handling
# ---------------------------------------------------------------------------


def add_books_atomically(conn: pymssql.Connection, books: list[Book]) -> None:
    """All or nothing: commit once at the end, roll back if anything fails."""
    try:
        for book in books:
            add_book(conn, book)
        conn.commit()
    except Exception:
        with suppress(pymssql.Error):  # a lost connection cannot roll back either; report the first error
            conn.rollback()
        raise


def is_unique_violation(exc: BaseException) -> bool:
    """2627: UNIQUE or PRIMARY KEY constraint; 2601: unique index. Match on the number."""
    return isinstance(exc, pymssql.IntegrityError) and exc.args[0] in (UNIQUE_CONSTRAINT, UNIQUE_INDEX)


def first_sentence(exc: pymssql.Error) -> str:
    """The server's message without the FreeTDS trailer ('DB-Lib error message ...')."""
    text = exc.args[1].decode() if isinstance(exc.args[1], bytes) else str(exc.args[1])
    return text.split(". ")[0] + "."


def xact_abort_difference(conn: pymssql.Connection) -> list[str]:
    """The same failing pair of inserts with XACT_ABORT OFF (default) and ON."""
    seen = []
    extra = Book("9780201633610", "Design Patterns", "Erich Gamma", 1994, Decimal("54.99"))
    for setting in ("OFF", "ON"):
        with conn.cursor() as cur:
            cur.execute(f"SET XACT_ABORT {setting}")
        add_book(conn, extra)
        try:
            add_book(conn, BOOKS[0])  # duplicate isbn
        except pymssql.IntegrityError:
            pass
        with conn.cursor() as cur:
            cur.execute("SELECT @@TRANCOUNT")
            open_tx = cur.fetchone()[0]
        seen.append(f"XACT_ABORT {setting}: transaction still open: {open_tx > 0}, books visible: {count_books(conn)}")
        conn.rollback()
    with conn.cursor() as cur:
        cur.execute("SET XACT_ABORT OFF")
    conn.commit()
    seen.append(f"after rollback: {count_books(conn)} books")
    return seen


# ---------------------------------------------------------------------------
# 6. Connection pool (SQLAlchemy's QueuePool) and 7. SQLAlchemy Core
# ---------------------------------------------------------------------------


def make_engine(pool_size: int = 2, timeout: float = 0.2):
    """An Engine owns a QueuePool. pymssql has no pool, so this is how such apps usually pool."""
    from sqlalchemy import create_engine
    from sqlalchemy.engine import URL

    s = settings()
    # URL.create escapes special characters in the password; a hand-written URL string would not.
    url = URL.create("mssql+pymssql", username=s["user"], password=s["password"], host=s["host"],
                     port=s["port"], database=DATABASE)
    return create_engine(
        url, connect_args={"tds_version": "7.4"},
        pool_size=pool_size, max_overflow=0, pool_timeout=timeout, pool_pre_ping=True,
    )


def sessions_used(engine, borrows: int) -> int:
    """Borrow and return ``borrows`` times; count the distinct server sessions (@@SPID) that served them."""
    from sqlalchemy import text

    spids = set()
    for _ in range(borrows):
        with engine.connect() as conn:  # back to the pool (rolled back) at the end of the block
            spids.add(conn.execute(text("SELECT @@SPID")).scalar_one())
    return len(spids)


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
    from sqlalchemy import Column, Integer, MetaData, Numeric, String, Table, Unicode, insert, select

    books = Table(
        "books", MetaData(schema="dbo"),
        Column("id", Integer, primary_key=True), Column("isbn", String(13)), Column("title", Unicode(200)),
        Column("author", Unicode(100)), Column("year", Integer), Column("price", Numeric(6, 2)),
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
    with connect() as conn:  # closes at the end of the block (uncommitted work is rolled back)
        with conn.cursor() as cur:
            cur.execute("SELECT DB_NAME(), SUSER_SNAME(), CAST(SERVERPROPERTY('ProductMajorVersion') AS INT)")
            db, user, major = cur.fetchone()
        print(f"  connected to database {db} as {user}", file=out)
        print(f"  server major version: {major} (16 = SQL Server 2022)", file=out)
        print(f"  autocommit by default: {conn.autocommit_state == 1}", file=out)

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
        except pymssql.IntegrityError:
            print(f"  batch with a duplicate rolled back: still {count_books(conn)} books", file=out)
        add_books_atomically(conn, [
            Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99")),
            Book("9780132350884", "Clean Code", "Robert C. Martin", 2008, Decimal("37.49")),
        ])
        print(f"  clean batch committed: now {count_books(conn)} books", file=out)
        print("  note: the failed batch still used IDENTITY values, so ids have a gap", file=out)

        print("== 5. error handling", file=out)
        try:
            add_book(conn, BOOKS[0])
        except pymssql.Error as exc:
            print(f"  {type(exc).__name__}: error {exc.args[0]}, {first_sentence(exc)}", file=out)
            print(f"  is_unique_violation: {is_unique_violation(exc)}", file=out)
        conn.rollback()
        for line in xact_abort_difference(conn):
            print(f"  {line}", file=out)

    print("== 6. connection pool (SQLAlchemy QueuePool)", file=out)
    engine = make_engine(pool_size=2)
    try:
        print(f"  5 borrows were served by at most 2 server sessions: {sessions_used(engine, 5) <= 2}", file=out)
        print(f"  borrowing a third with pool_size=2: {exhaust_pool(engine, 2)}", file=out)
        print("== 7. SQLAlchemy Core", file=out)
        core_demo(engine, out)
    finally:
        engine.dispose()


def main() -> None:
    print(f"connecting to {safe_url(settings())}")
    demo(sys.stdout)


if __name__ == "__main__":
    main()
