"""Regression tests for the Python connect lessons: each demo prints exactly its golden output,
and named tests guard the mistakes that are easiest to reintroduce.

Author: Animesh Kumar Dubey

Golden files: tests/regression/golden/connect-python-<db>.txt. Rewrite them with
``GOLDEN_UPDATE=1`` (``make -C connect/python golden``) after an intended change and review the diff.
"""

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from conftest import DATABASES_DIR, assert_golden, capture, load_lesson, require  # noqa: E402

pytestmark = pytest.mark.regression

ROOT = DATABASES_DIR / "connect" / "python"
ALL = ["postgresql", "mysql", "oracle", "sqlserver", "mongodb", "redis"]
LESSONS = {db: load_lesson(ROOT / db / f"{db}.py") for db in ALL}


@pytest.mark.parametrize("db", ALL)
def test_demo_output_is_unchanged(db):
    require(db)
    assert_golden(f"connect-python-{db}", capture(LESSONS[db].demo))


@pytest.mark.parametrize("db", ALL)
def test_demo_is_repeatable(db):
    """Two runs print the same text: the namespace is reset, nothing random or time-based leaks out."""
    require(db)
    assert capture(LESSONS[db].demo) == capture(LESSONS[db].demo)


@pytest.mark.parametrize("db", ["postgresql", "mysql", "oracle", "sqlserver"])
def test_parameterised_lookup_never_regresses_to_string_formatting(db):
    """Bug guarded: someone 'simplifies' find_by_title into an f-string. The injection must find nothing."""
    require(db)
    out = capture(LESSONS[db].demo)
    assert "same input: 0 rows" in out
    assert "-> 4 rows: every book leaked" in out  # and the unsafe version still shows the danger


def test_oracle_prices_are_not_floats():
    """Bug guarded: dropping the output type handler turns NUMBER(6,2) into float (39.99 -> 39.990000000000002)."""
    require("oracle")
    out = capture(LESSONS["oracle"].demo)
    assert "price=Decimal('39.99')" in out


def test_mysql_rows_are_committed_before_the_connection_closes():
    """Bug guarded: forgetting conn.commit() in PyMySQL silently loses every insert at close."""
    require("mysql")
    lesson = LESSONS["mysql"]
    capture(lesson.demo)
    with lesson.connect() as conn:
        assert lesson.count_books(conn) == 7  # 4 + 2 (transaction section) + 1 (SQLAlchemy Core)


@pytest.mark.parametrize("db", ["postgresql", "oracle"])
def test_pool_gives_every_connection_back_after_a_timeout(db):
    """Bug guarded: exhaust_pool without its finally block leaks the held connections for good."""
    require(db)
    lesson = LESSONS[db]
    pool = lesson.make_pool(max_size=2)
    try:
        for _ in range(3):
            assert lesson.exhaust_pool(pool, 2) != "got a connection (unexpected)"
    finally:
        pool.close(force=True) if db == "oracle" else pool.close()


def test_mongodb_operator_injection_is_rejected():
    """Bug guarded: find_by_title losing its type check lets {'$ne': None} match every book."""
    require("mongodb")
    out = capture(LESSONS["mongodb"].demo)
    assert "rejected (title must be a string, got dict)" in out


def test_redis_reset_never_flushes_the_shared_server():
    """Bug guarded: replacing the SCAN-and-delete reset with FLUSHDB would wipe other lessons' keys."""
    require("redis")
    lesson = LESSONS["redis"]
    with lesson.connect() as r:
        r.set("t_connect_python_guard", "keep")
        try:
            capture(lesson.demo)
            assert r.get("t_connect_python_guard") == "keep"
        finally:
            r.delete("t_connect_python_guard")
