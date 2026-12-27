"""Integration tests for the Python connect lessons: every function against the real databases in DBS.

Author: Animesh Kumar Dubey

Each test starts from an empty ``books`` table / collection / key prefix in the lesson's own
namespace (``t_connect_python``), so the tests can run in any order and any number of times.
"""

import io
import sys
from decimal import Decimal
from pathlib import Path

import pytest
from psycopg_pool import PoolTimeout

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from conftest import DATABASES_DIR, load_lesson, require  # noqa: E402

pytestmark = pytest.mark.integration

ROOT = DATABASES_DIR / "connect" / "python"
SQL_DBS = ["postgresql", "mysql", "oracle", "sqlserver"]
LESSONS = {db: load_lesson(ROOT / db / f"{db}.py") for db in SQL_DBS + ["mongodb", "redis"]}


@pytest.fixture
def sql(request):
    """(lesson, open connection to an empty books table) for the parametrised database."""
    db = request.param
    require(db)
    lesson = LESSONS[db]
    if db in ("mysql", "sqlserver"):
        lesson.reset()
        conn = lesson.connect()
    else:
        conn = lesson.connect()
        lesson.reset(conn)
    yield lesson, conn
    try:
        conn.rollback()
    finally:
        conn.close()


def sql_params():
    return pytest.mark.parametrize("sql", SQL_DBS, indirect=True)


def make_pool(db):
    lesson = LESSONS[db]
    return lesson.make_pool(max_size=2) if db in ("postgresql", "oracle") else lesson.make_engine(pool_size=2)


def close_pool(db, pool):
    if db == "postgresql":
        pool.close()
    elif db == "oracle":
        pool.close(force=True)
    else:
        pool.dispose()


# ---------------------------------------------------------------------------
# The four SQL databases: the same facts, four drivers
# ---------------------------------------------------------------------------


@sql_params()
def test_insert_returns_generated_ids_and_executemany_adds_the_rest(sql):
    lesson, conn = sql
    assert lesson.add_book(conn, lesson.BOOKS[0]) == 1
    assert lesson.add_books(conn, lesson.BOOKS[1:]) == 3
    assert lesson.count_books(conn) == 4


@sql_params()
def test_parameters_are_values_and_formatted_strings_are_injectable(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS)
    assert lesson.find_by_title_unsafe(conn, lesson.INJECTION) == 4
    assert lesson.find_by_title(conn, lesson.INJECTION) == []
    (found,) = lesson.find_by_title(conn, "Hacker's Delight")
    assert found.author == "Henry S. Warren"


@sql_params()
def test_rows_become_books_with_exact_decimal_prices(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS)
    books = lesson.books_by_author(conn, "%")
    assert [b.year for b in books] == [2012, 2017, 2018, 2022]
    assert all(isinstance(b, lesson.Book) and isinstance(b.price, Decimal) for b in books)
    assert books[1].price == Decimal("39.99") and books[1].id == 2


@sql_params()
def test_a_failed_batch_leaves_nothing_behind(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS[:1])
    conn.commit()
    new = lesson.Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99"))
    with pytest.raises(Exception) as info:
        lesson.add_books_atomically(conn, [new, lesson.BOOKS[0]])
    assert lesson.is_unique_violation(info.value)
    assert lesson.count_books(conn) == 1
    lesson.add_books_atomically(conn, [new])
    assert lesson.count_books(conn) == 2


@sql_params()
def test_duplicate_isbn_raises_the_drivers_unique_violation(sql):
    lesson, conn = sql
    lesson.add_book(conn, lesson.BOOKS[0])
    with pytest.raises(Exception) as info:
        lesson.add_book(conn, lesson.BOOKS[0])
    assert lesson.is_unique_violation(info.value)


@sql_params()
def test_titles_hold_200_characters_in_any_script(sql):
    """Oracle's VARCHAR2(200) means 200 bytes unless it says CHAR; SQL Server's VARCHAR would store ?."""
    lesson, conn = sql
    for isbn, title in [("9780000000001", "é" * 200), ("9780000000002", "日本語の本" * 40)]:
        lesson.add_book(conn, lesson.Book(isbn, title, "Émile Zola", 2020, Decimal("10.50")))
        (found,) = lesson.find_by_title(conn, title)
        assert (found.isbn, found.title, found.author) == (isbn, title, "Émile Zola")


@pytest.mark.parametrize("db", SQL_DBS)
def test_pool_reuses_sessions_times_out_when_full_and_recovers(db):
    require(db)
    lesson = LESSONS[db]
    if db in ("mysql", "sqlserver"):
        lesson.reset()
    else:
        with lesson.connect() as conn:
            lesson.reset(conn)
    pool = make_pool(db)
    try:
        assert lesson.sessions_used(pool, 5) <= 2
        assert lesson.exhaust_pool(pool, 2) != "got a connection (unexpected)"
        # every held connection was given back: the pool serves again
        assert lesson.sessions_used(pool, 3) <= 2
    finally:
        close_pool(db, pool)


@pytest.mark.parametrize("db", SQL_DBS)
def test_sqlalchemy_core_inserts_and_selects_through_bound_parameters(db):
    require(db)
    lesson = LESSONS[db]
    out = io.StringIO()
    if db in ("mysql", "sqlserver"):
        lesson.reset()
        engine = lesson.make_engine()
        try:
            lesson.core_demo(engine, out)
        finally:
            engine.dispose()
    else:
        with lesson.connect() as conn:
            lesson.reset(conn)
        lesson.core_demo(out)
    text = out.getvalue()
    assert "2019 The Pragmatic Programmer" in text
    assert "2017" not in text.split("bound separately")[0]  # the value is not in the SQL text


# ---------------------------------------------------------------------------
# Where the SQL databases differ after an error
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("sql", ["postgresql"], indirect=True)
def test_postgresql_refuses_every_statement_after_an_error_until_rollback(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS)
    conn.commit()
    lines = lesson.aborted_transaction_gotcha(conn)
    assert lines == ["insert failed: UniqueViolation", "next SELECT failed: InFailedSqlTransaction",
                     "after rollback: 4 books"]


@pytest.mark.parametrize("sql", ["postgresql"], indirect=True)
def test_postgresql_batch_inside_an_open_transaction_is_only_a_savepoint(sql):
    """A SELECT has opened a transaction, so the end of the block does not commit."""
    lesson, conn = sql
    lesson.count_books(conn)
    lesson.add_books_atomically(conn, lesson.BOOKS)
    with lesson.connect() as other:
        assert lesson.count_books(other) == 0
        other.rollback()
        conn.commit()
        assert lesson.count_books(other) == len(lesson.BOOKS)


def test_postgresql_pool_fails_at_startup_on_a_wrong_password(monkeypatch):
    require("postgresql")
    lesson = LESSONS["postgresql"]
    monkeypatch.setenv("PG_PASSWORD", "wrong")
    with pytest.raises(PoolTimeout):
        lesson.make_pool(startup_timeout=1.0)


@pytest.mark.parametrize("sql", ["mysql", "oracle"], indirect=True)
def test_mysql_and_oracle_undo_only_the_failing_statement(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS)
    conn.commit()
    lines = lesson.statement_level_rollback(conn)
    assert "inside the transaction the first insert survived: 5 books" in lines
    assert lines[-1] == "after rollback: 4 books"


@pytest.mark.parametrize("sql", ["sqlserver"], indirect=True)
def test_sqlserver_xact_abort_on_rolls_back_the_whole_transaction(sql):
    lesson, conn = sql
    lesson.add_books(conn, lesson.BOOKS)
    conn.commit()
    off, on, after = lesson.xact_abort_difference(conn)
    assert off.endswith("still open: True, books visible: 5")
    assert on.endswith("still open: False, books visible: 4")
    assert after == "after rollback: 4 books"


def test_postgresql_with_block_commits_but_mysql_with_block_does_not():
    for db in ("postgresql", "mysql"):
        require(db)
    pg, my = LESSONS["postgresql"], LESSONS["mysql"]
    with pg.connect() as conn:
        pg.reset(conn)
    with pg.connect() as conn:
        pg.add_book(conn, pg.BOOKS[0])  # no commit: leaving the block commits
    with pg.connect() as conn:
        assert pg.count_books(conn) == 1

    my.reset()
    with my.connect() as conn:
        my.add_book(conn, my.BOOKS[0])  # no commit: leaving the block only closes
    with my.connect() as conn:
        assert my.count_books(conn) == 0


@pytest.mark.parametrize("sql", ["oracle"], indirect=True)
def test_oracle_numbers_with_decimals_are_fetched_as_decimal(sql):
    lesson, conn = sql
    lesson.add_book(conn, lesson.BOOKS[1])
    (book,) = lesson.books_by_author(conn, "Martin%")
    assert isinstance(book.price, Decimal) and book.price == Decimal("39.99")
    assert isinstance(book.year, int)


# ---------------------------------------------------------------------------
# MongoDB
# ---------------------------------------------------------------------------


@pytest.fixture
def mongo():
    require("mongodb")
    lesson = LESSONS["mongodb"]
    client = lesson.connect()
    books = lesson.reset(client)
    yield lesson, client, books
    client.drop_database(lesson.DB_NAME)
    client.close()


def test_mongodb_operator_injection_leaks_and_the_safe_filter_does_not(mongo):
    lesson, _, books = mongo
    lesson.add_books(books, lesson.BOOKS)
    assert lesson.find_by_title_unsafe(books, lesson.INJECTION) == 4
    with pytest.raises(TypeError):
        lesson.find_by_title(books, lesson.INJECTION)
    assert [b.isbn for b in lesson.find_by_title(books, "Hacker's Delight")] == ["9780321842688"]
    assert lesson.books_by_author(books, ".*") == []


def test_mongodb_documents_come_back_as_books(mongo):
    lesson, _, books = mongo
    lesson.add_books(books, lesson.BOOKS)
    found = lesson.books_by_author(books, "")
    assert [b.year for b in found] == [2012, 2017, 2018, 2022]
    assert found[1] == lesson.BOOKS[1]


def test_mongodb_transaction_aborts_the_whole_batch_on_a_duplicate(mongo):
    lesson, client, books = mongo
    lesson.add_books(books, lesson.BOOKS)
    new = lesson.Book("9780134757599", "Refactoring", "Martin Fowler", 2018, Decimal("47.99"))
    with pytest.raises(lesson.DuplicateKeyError) as info:
        lesson.add_books_atomically(client, books, [new, lesson.BOOKS[0]])
    assert lesson.is_unique_violation(info.value)
    assert books.count_documents({}) == 4
    lesson.add_books_atomically(client, books, [new])
    assert books.count_documents({}) == 5


def test_mongodb_pool_options_and_shared_client(mongo):
    lesson, _, books = mongo
    lesson.add_books(books, lesson.BOOKS)
    with lesson.pooled_client(max_pool_size=2) as client:
        assert client.options.pool_options.max_pool_size == 2
        assert lesson.concurrent_reads(client, 10) == 10


# ---------------------------------------------------------------------------
# Redis
# ---------------------------------------------------------------------------


@pytest.fixture
def red():
    require("redis")
    lesson = LESSONS["redis"]
    r = lesson.connect()
    lesson.reset(r)
    yield lesson, r
    lesson.reset(r)
    r.close()


def test_redis_reset_deletes_only_keys_with_the_prefix(red):
    lesson, r = red
    guard = "t_connect_python_guard"  # same letters, but no ':' so not in the namespace
    r.set(guard, "keep")
    try:
        lesson.add_book(r, lesson.BOOKS[0])
        assert lesson.reset(r) == 2  # the hash and the index
        assert r.get(guard) == "keep"
    finally:
        r.delete(guard)


def test_redis_script_refuses_a_duplicate_and_keeps_the_index_in_step(red):
    lesson, r = red
    for book in lesson.BOOKS:
        lesson.add_book(r, book)
    with pytest.raises(lesson.DuplicateBook):
        lesson.add_book(r, lesson.BOOKS[0])
    assert lesson.count_books(r) == 4
    assert [b.year for b in lesson.books_by_year(r)] == [2012, 2017, 2018, 2022]


def test_redis_arguments_are_binary_safe(red):
    lesson, r = red
    assert lesson.round_trip(r, lesson.NASTY)
    assert r.exists("FLUSHALL") == 0 and r.dbsize() > 0


def test_redis_exec_has_no_rollback_and_watch_detects_conflicts(red):
    lesson, r = red
    for book in lesson.BOOKS:
        lesson.add_book(r, book)
    error, price = lesson.no_rollback(r)
    assert error == "hash value is not an integer" and price == "44.00"
    assert lesson.raise_price(r, lesson.BOOKS[3].isbn, Decimal("1.01")) == Decimal("61.00")
    assert lesson.watch_conflict(r, lesson.BOOKS[2].isbn) == "WatchError, price stays 1.00"


def test_redis_pools_fail_fast_or_wait_when_full(red):
    lesson, _ = red
    pool = lesson.redis.ConnectionPool.from_url(lesson.url(), max_connections=2)
    assert lesson.exhaust(pool, 2).startswith("MaxConnectionsError")
    assert lesson.redis.Redis(connection_pool=pool).ping()  # connections were released
    pool.disconnect()
    blocking = lesson.redis.BlockingConnectionPool.from_url(lesson.url(), max_connections=1, timeout=0.1)
    assert lesson.exhaust(blocking, 1) == "ConnectionError: No connection available."
    blocking.disconnect()
