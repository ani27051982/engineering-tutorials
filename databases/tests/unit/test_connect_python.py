"""Unit tests for the Python connect lessons (connect/python/<db>/<db>.py): no database needed.

Author: Animesh Kumar Dubey

They cover the pure parts every lesson shares: settings read from the environment with the
docker-compose defaults, passwords masked in log URLs, the unsafe SQL builder really building an
injectable string, row and document conversion, and error classification on hand-made exceptions.
"""

import sys
from decimal import Decimal
from pathlib import Path

import oracledb
import psycopg
import pymssql
import pymysql
import pytest
from bson.decimal128 import Decimal128
from pymongo.errors import BulkWriteError, DuplicateKeyError

# tests/ on sys.path, so `from conftest import` works in pytest's prepend and importlib modes alike.
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from conftest import DATABASES_DIR, load_lesson  # noqa: E402

pytestmark = pytest.mark.unit

ROOT = DATABASES_DIR / "connect" / "python"
SQL_DBS = ["postgresql", "mysql", "oracle", "sqlserver"]
LESSONS = {db: load_lesson(ROOT / db / f"{db}.py") for db in SQL_DBS + ["mongodb", "redis"]}

SQL_ENV = {
    "postgresql": ({"PG_HOST": "db", "PG_PORT": "6543", "PG_PASSWORD": "s3cret"}, "port", 6543),
    "mysql": ({"MYSQL_HOST": "db", "MYSQL_PORT": "3307", "MYSQL_PASSWORD": "s3cret"}, "port", 3307),
    "oracle": ({"ORACLE_HOST": "db", "ORACLE_PORT": "1522", "ORACLE_PASSWORD": "s3cret"}, "port", 1522),
    "sqlserver": ({"MSSQL_HOST": "db", "MSSQL_PORT": "1434", "MSSQL_PASSWORD": "s3cret"}, "port", 1434),
}
DEFAULT_PORTS = {"postgresql": 5432, "mysql": 3306, "oracle": 1521, "sqlserver": 1433}


@pytest.mark.parametrize("db", SQL_DBS)
def test_settings_default_to_the_docker_compose_values(db):
    s = LESSONS[db].settings({})
    assert s["port"] == DEFAULT_PORTS[db]
    assert s["host"] in ("localhost", "127.0.0.1")


@pytest.mark.parametrize("db", SQL_DBS)
def test_settings_come_from_the_environment_and_ports_become_ints(db):
    env, field, value = SQL_ENV[db]
    s = LESSONS[db].settings(env)
    assert s["host"] == "db"
    assert s[field] == value and isinstance(s[field], int)


@pytest.mark.parametrize("db", SQL_DBS)
def test_safe_url_never_contains_the_password(db):
    env, _, _ = SQL_ENV[db]
    shown = LESSONS[db].safe_url(LESSONS[db].settings(env))
    assert "s3cret" not in shown and "***" in shown


@pytest.mark.parametrize("db", SQL_DBS)
def test_unsafe_sql_lets_the_input_rewrite_the_where_clause(db):
    lesson = LESSONS[db]
    text = lesson.unsafe_sql(lesson.INJECTION)
    assert text.endswith("WHERE title = 'x' OR '1'='1'")


@pytest.mark.parametrize("db", SQL_DBS)
def test_sample_books_have_unique_isbns_and_exact_prices(db):
    books = LESSONS[db].BOOKS
    assert len({b.isbn for b in books}) == len(books)
    assert all(isinstance(b.price, Decimal) for b in books)


def test_postgresql_conninfo_quotes_values():
    info = LESSONS["postgresql"].conninfo({"host": "h", "port": 1, "user": "u", "password": "p w'x", "dbname": "d"})
    assert "password='p w\\'x'" in info


def test_unique_violation_is_recognised_by_code_not_by_message():
    assert LESSONS["postgresql"].is_unique_violation(psycopg.errors.UniqueViolation("anything"))
    assert not LESSONS["postgresql"].is_unique_violation(psycopg.errors.ForeignKeyViolation("x"))
    assert LESSONS["mysql"].is_unique_violation(pymysql.err.IntegrityError(1062, "Duplicate entry"))
    assert not LESSONS["mysql"].is_unique_violation(pymysql.err.IntegrityError(1452, "foreign key"))
    assert LESSONS["sqlserver"].is_unique_violation(pymssql.IntegrityError(2627, b"Violation"))
    assert LESSONS["sqlserver"].is_unique_violation(pymssql.IntegrityError(2601, b"Cannot insert"))
    assert not LESSONS["sqlserver"].is_unique_violation(pymssql.IntegrityError(547, b"FK"))
    assert LESSONS["mongodb"].is_unique_violation(DuplicateKeyError("E11000", 11000))
    bulk = BulkWriteError({"writeErrors": [{"code": 11000, "index": 0}], "nInserted": 0})
    assert LESSONS["mongodb"].is_unique_violation(bulk)
    assert not LESSONS["mongodb"].is_unique_violation(ValueError())


class LostConnection:
    """A connection that dies inside a batch: its rollback fails as well."""

    def __init__(self, error):
        self.error, self.rollbacks = error, 0

    def begin(self):
        pass

    def rollback(self):
        self.rollbacks += 1
        if self.error:
            raise self.error


ROLLBACK_ERRORS = {"mysql": pymysql.err.InterfaceError(0, ""), "oracle": oracledb.InterfaceError("not connected"),
                   "sqlserver": pymssql.InterfaceError("Connection is closed.")}


@pytest.mark.parametrize("db", sorted(ROLLBACK_ERRORS))
@pytest.mark.parametrize("rollback_fails", [False, True])
def test_a_failed_batch_rolls_back_and_reports_the_first_error(db, rollback_fails, monkeypatch):
    """Any error undoes the batch, also one that is not from the driver, and a rollback that
    fails (lost connection) must not replace it."""
    lesson = LESSONS[db]
    first = ValueError("bad row") if not rollback_fails else type(ROLLBACK_ERRORS[db])("connection lost")

    def add_book(conn, book):
        raise first

    monkeypatch.setattr(lesson, "add_book", add_book)
    conn = LostConnection(ROLLBACK_ERRORS[db] if rollback_fails else None)
    with pytest.raises(Exception) as caught:
        lesson.add_books_atomically(conn, lesson.BOOKS)
    assert caught.value is first
    assert conn.rollbacks == 1


def test_sqlserver_first_sentence_drops_the_freetds_trailer():
    exc = pymssql.IntegrityError(2627, b"Violation of UNIQUE KEY constraint 'k'. Cannot insert.DB-Lib error message 20018")
    assert LESSONS["sqlserver"].first_sentence(exc) == "Violation of UNIQUE KEY constraint 'k'."


def test_mongodb_documents_store_money_as_decimal128_and_convert_back():
    lesson = LESSONS["mongodb"]
    book = lesson.BOOKS[1]
    doc = lesson.to_document(book)
    assert isinstance(doc["price"], Decimal128)
    assert lesson.from_document(doc) == book


def test_mongodb_safe_filter_rejects_a_dict_before_touching_the_server():
    with pytest.raises(TypeError):
        LESSONS["mongodb"].find_by_title(None, {"$ne": None})


def test_mongodb_safe_url_masks_the_password():
    lesson = LESSONS["mongodb"]
    assert lesson.safe_url("mongodb://app:pw@h:27017/?replicaSet=rs0") == "mongodb://app:***@h:27017/?replicaSet=rs0"
    assert lesson.url({}) == lesson.DEFAULT_URL


def test_redis_keys_share_one_prefix():
    lesson = LESSONS["redis"]
    assert lesson.key("book", "123") == "t_connect_python:book:123"
    assert lesson.key("books", "by_year").startswith(lesson.PREFIX)


def test_redis_hash_round_trip_restores_types():
    lesson = LESSONS["redis"]
    book = lesson.BOOKS[0]
    h = lesson.to_hash(book)
    assert all(isinstance(v, str) for v in h.values())
    assert lesson.from_hash(h) == book


def test_redis_unsafe_script_puts_input_into_code():
    lesson = LESSONS["redis"]
    assert "Hacker's" in lesson.unsafe_script("Hacker's")
    assert "ARGV" in lesson.ADD_UNIQUE and "KEYS" in lesson.ADD_UNIQUE


def test_redis_lesson_named_redis_py_still_imports_the_real_package():
    lesson = LESSONS["redis"]
    assert lesson.redis.__name__ == "redis" and hasattr(lesson.redis, "ConnectionPool")
    assert lesson.safe_url("redis://:pw@h:6379/0") == "redis://:***@h:6379/0"
