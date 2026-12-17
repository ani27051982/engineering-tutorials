"""Unit tests for the statement splitter: each database's client rules, no server needed.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlrun import normalize, split_script

pytestmark = pytest.mark.unit


def sqls(dialect, text):
    return [s.sql.split("\n")[-1] if s.sql.startswith("--") else s.sql for s in split_script(dialect, text)]


def test_semicolons_inside_strings_and_comments_do_not_split():
    out = split_script("postgresql", "SELECT 'a;b';\n-- c;d\nSELECT /* e;f */ 2;")
    assert len(out) == 2
    assert out[0].sql == "SELECT 'a;b'"


def test_postgresql_dollar_quoted_body_is_one_statement():
    text = "CREATE FUNCTION f() RETURNS int AS $$ BEGIN RETURN 1; END; $$ LANGUAGE plpgsql;\nSELECT f();"
    out = split_script("postgresql", text)
    assert len(out) == 2 and out[0].sql.endswith("LANGUAGE plpgsql")


def test_mysql_delimiter_command():
    text = "DELIMITER //\nCREATE PROCEDURE p() BEGIN SELECT 1; SELECT 2; END //\nDELIMITER ;\nCALL p();"
    out = split_script("mysql", text)
    assert [s.sql for s in out] == ["CREATE PROCEDURE p() BEGIN SELECT 1; SELECT 2; END", "CALL p()"]


def test_oracle_plsql_block_ends_at_slash_line():
    text = "CREATE TABLE t (n NUMBER);\nBEGIN\n  INSERT INTO t VALUES (1);\n  COMMIT;\nEND;\n/\nSELECT q'[a;b]' FROM dual;"
    out = split_script("oracle", text)
    assert len(out) == 3
    assert out[1].sql.startswith("BEGIN") and out[1].sql.endswith("END;")


def test_sqlserver_go_batches_and_whole_modules():
    text = (
        "CREATE TABLE t (n INT);\nSELECT 1 AS [a;b];\nGO\n"
        "CREATE PROCEDURE p AS BEGIN SELECT 1; SELECT 2; END\nGO\n"
        "DECLARE @n INT = 1;\nSELECT @n;\nGO\n"
    )
    out = split_script("sqlserver", text)
    assert len(out) == 4
    assert out[2].sql.startswith("CREATE PROCEDURE") and "SELECT 2" in out[2].sql
    assert out[3].sql.startswith("DECLARE") and "SELECT @n" in out[3].sql


@pytest.mark.parametrize("dialect", ["postgresql", "mysql", "oracle", "sqlserver"])
def test_directives_attach_to_the_next_statement(dialect):
    text = "CREATE TABLE t (n INT);\n-- check: rows unordered\nSELECT n FROM t;\n-- expect-error\nSELECT nope FROM t;\n-- session: b\n-- show: plan\nSELECT 1 FROM t;"
    out = split_script(dialect, text)
    assert [s.check for s in out] == [None, "rows", None, None]
    assert out[1].unordered and out[2].expect_error
    assert out[3].session == "b" and out[3].show == "plan"


def test_normalize_makes_drivers_comparable():
    import datetime as dt
    import decimal

    assert normalize(decimal.Decimal("150000.00")) == 150000
    assert normalize(0.4000000001) == 0.4
    assert normalize(dt.datetime(2025, 1, 2)) == "2025-01-02"
    assert normalize(dt.datetime(2025, 1, 2, 3, 4, 5)) == "2025-01-02 03:04:05"
    assert normalize(True) == 1 and normalize(None) is None
