"""Unit tests for the lesson runner in tools/sqlrun.py: sessions, namespaces, run, compare, record, main.

Author: Animesh Kumar Dubey

No server is needed: the four drivers are replaced by small fakes that record the SQL they are
given and answer with scripted result sets, so every database's code path runs in every workflow.
"""

from __future__ import annotations

import json
import types

import pytest

import sqlrun
from sqlrun import LessonError, LessonResult, Session

pytestmark = pytest.mark.unit


# --------------------------------------------------------------------------------------
# Fake drivers
# --------------------------------------------------------------------------------------


class FakeCursor:
    """A DB-API cursor whose results come from its connection's ``answers``.

    ``answers`` maps a SQL prefix to a list of result sets (``None`` = no rows, a list = rows)
    or to an exception to raise.
    """

    def __init__(self, conn):
        self.conn = conn
        self.description = None
        self._sets: list = []
        self.closed = False

    def execute(self, sql, *args, **kwargs):
        self.conn.log.append(sql)
        answer = next((a for p, a in self.conn.answers.items() if sql.startswith(p)), [None])
        if isinstance(answer, Exception):
            raise answer
        self._sets = list(answer)
        self._load()

    def _load(self):
        current = self._sets[0] if self._sets else None
        self.description = [("c",)] if current is not None else None

    def fetchall(self):
        return [tuple(r) for r in self._sets[0]]

    def nextset(self):
        self._sets.pop(0)
        self._load()
        return True if self._sets else None

    def close(self):
        self.closed = True
        if self.conn.cursor_close_fails:
            raise RuntimeError("close failed")

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()
        return False


class FakeConn:
    def __init__(self, answers=None, cursor_close_fails=False, close_fails=False, **kwargs):
        self.answers = answers or {}
        self.cursor_close_fails = cursor_close_fails
        self.close_fails = close_fails
        self.kwargs = kwargs
        self.log: list[str] = []
        self.committed = False
        self.closed = False
        self.autocommit = None

    def cursor(self):
        return FakeCursor(self)

    def commit(self):
        self.committed = True

    def close(self):
        if self.close_fails:
            raise RuntimeError("close failed")
        self.closed = True


@pytest.fixture
def drivers(monkeypatch):
    """Install fake psycopg, pymysql, oracledb and pymssql; return the connections they made."""
    made: list[FakeConn] = []
    answers: dict = {}

    def connect(**kwargs):
        conn = FakeConn(answers=answers, **kwargs)
        made.append(conn)
        return conn

    psycopg = types.SimpleNamespace(connect=connect)
    pymysql = types.SimpleNamespace(connect=connect, constants=types.SimpleNamespace(CLIENT=types.SimpleNamespace(MULTI_STATEMENTS=65536)))
    oracledb = types.SimpleNamespace(connect=connect)
    pymssql = types.SimpleNamespace(connect=connect)
    for name, mod in (("psycopg", psycopg), ("pymysql", pymysql), ("oracledb", oracledb), ("pymssql", pymssql)):
        monkeypatch.setitem(__import__("sys").modules, name, mod)
    return types.SimpleNamespace(made=made, answers=answers)


# --------------------------------------------------------------------------------------
# Session.execute and close
# --------------------------------------------------------------------------------------


def test_oracle_strips_the_terminator_of_plain_sql_but_not_of_plsql():
    conn = FakeConn({"SELECT": [[(1,)]]})
    s = Session("oracle", conn)
    assert s.execute("SELECT 1 FROM dual;") == [[1]]
    assert s.execute("BEGIN NULL; END;") is None
    assert conn.log == ["SELECT 1 FROM dual", "BEGIN NULL; END;"]


@pytest.mark.parametrize("dialect", ["sqlserver", "mysql"])
def test_sqlserver_and_mysql_return_the_last_result_set(dialect):
    conn = FakeConn({"EXEC": [[(1,)], None, [(2,), (3,)]]})
    assert Session(dialect, conn).execute("EXEC p") == [[2], [3]]


def test_postgresql_reads_only_the_first_result_set():
    conn = FakeConn({"SELECT": [[(7,)], [(8,)]]})
    assert Session("postgresql", conn).execute("SELECT 7") == [[7]]


def test_statement_without_rows_returns_none_and_cursor_close_errors_are_ignored():
    conn = FakeConn(cursor_close_fails=True)
    assert Session("postgresql", conn).execute("CREATE TABLE t (n int)") is None


def test_an_error_after_the_first_result_set_is_raised():
    """A batch such as ``SELECT 1; SELECT 1/0`` reports its error from nextset()."""

    class LaterStatementFails(FakeCursor):
        def nextset(self):
            raise RuntimeError("divide by zero")

    conn = FakeConn({"SELECT": [[(1,)], [(2,)]]})
    conn.cursor = lambda: LaterStatementFails(conn)
    with pytest.raises(RuntimeError, match="divide by zero"):
        Session("sqlserver", conn).execute("SELECT 1; SELECT 1/0")


def test_close_commits_on_oracle_only_and_swallows_errors():
    ora, pg = FakeConn(), FakeConn()
    Session("oracle", ora).close()
    Session("postgresql", pg).close()
    assert ora.committed and ora.closed
    assert pg.closed and not pg.committed
    Session("mysql", FakeConn(close_fails=True)).close()  # must not raise


# --------------------------------------------------------------------------------------
# Connections and namespaces
# --------------------------------------------------------------------------------------


@pytest.mark.parametrize("dialect, key, value", [
    ("postgresql", "dbname", "tutorial"),
    ("mysql", "client_flag", 65536),
    ("oracle", "dsn", "localhost:1521/FREEPDB1"),
    ("sqlserver", "tds_version", "7.4"),
])
def test_admin_connection_uses_the_compose_defaults(drivers, monkeypatch, dialect, key, value):
    monkeypatch.setitem(sqlrun.CONNECTIONS["oracle"], "host", "localhost")
    monkeypatch.setitem(sqlrun.CONNECTIONS["oracle"], "port", 1521)
    conn = sqlrun._connect_admin(dialect)
    assert conn.kwargs[key] == value


def test_admin_connection_rejects_an_unknown_dialect(monkeypatch):
    monkeypatch.setitem(sqlrun.CONNECTIONS, "db2", {})
    with pytest.raises(ValueError):
        sqlrun._connect_admin("db2")


def test_postgresql_namespace_is_a_fresh_schema(drivers):
    factory = sqlrun.open_lesson_sessions("postgresql", "t_x")
    admin = drivers.made[0]
    assert admin.log == ["DROP SCHEMA IF EXISTS t_x CASCADE", "CREATE SCHEMA t_x"]
    assert admin.closed
    s = factory("a")
    assert isinstance(s, Session) and s.dialect == "postgresql"
    assert s.conn.kwargs["options"] == "-c search_path=t_x,public"


def test_mysql_namespace_is_a_fresh_database(drivers):
    factory = sqlrun.open_lesson_sessions("mysql", "t_x")
    assert drivers.made[0].log == ["DROP DATABASE IF EXISTS t_x", "CREATE DATABASE t_x"]
    assert factory("a").conn.kwargs["database"] == "t_x"


def test_sqlserver_namespace_drops_with_rollback_then_creates(drivers):
    factory = sqlrun.open_lesson_sessions("sqlserver", "t_x")
    log = drivers.made[0].log
    assert "SET SINGLE_USER WITH ROLLBACK IMMEDIATE" in log[0] and log[1] == "CREATE DATABASE [t_x]"
    assert factory("b").conn.kwargs["database"] == "t_x"


def test_oracle_namespace_kills_old_sessions_and_recreates_the_user(drivers):
    drivers.answers.update({
        "SELECT sid": [[(11, 22), (33, 44)]],
        "ALTER SYSTEM KILL SESSION '33,44'": RuntimeError("ORA-00030: session gone"),
        "DROP USER": RuntimeError("ORA-01918: user 'T_X' does not exist"),
    })
    factory = sqlrun.open_lesson_sessions("oracle", "t_x")
    log = drivers.made[0].log
    assert "ALTER SYSTEM KILL SESSION '11,22' IMMEDIATE" in log
    assert any(q.startswith("CREATE USER t_x") for q in log)
    assert log[-1] == "GRANT DBA TO t_x"
    s = factory("a")
    assert s.conn.kwargs["user"] == "t_x" and s.conn.autocommit is False
    assert s.conn.log == ["ALTER SESSION SET NLS_DATE_FORMAT = 'YYYY-MM-DD'"]


def test_oracle_namespace_reraises_other_drop_errors(drivers):
    drivers.answers["SELECT sid"] = [[]]
    drivers.answers["DROP USER"] = RuntimeError("ORA-01940: cannot drop a user that is connected")
    with pytest.raises(RuntimeError, match="ORA-01940"):
        sqlrun.open_lesson_sessions("oracle", "t_x")
    assert drivers.made[0].closed


def test_reusing_a_namespace_does_not_touch_it(drivers):
    sqlrun.open_lesson_sessions("postgresql", "t_x", fresh=False)
    assert drivers.made[0].log == []


# --------------------------------------------------------------------------------------
# run_lesson
# --------------------------------------------------------------------------------------


class ScriptedSession:
    """Answers statements from a dict (the statement's last line -> rows, None, or an exception);
    the leading directive comments the splitter keeps are left out of the log."""

    def __init__(self, answers, log, name):
        self.answers, self.log, self.name = answers, log, name
        self.closed = False

    def execute(self, sql):
        last = sql.split("\n")[-1]
        self.log.append((self.name, last))
        answer = self.answers.get(last)
        if isinstance(answer, Exception):
            raise answer
        return answer

    def close(self):
        self.closed = True


@pytest.fixture
def lesson(tmp_path, monkeypatch):
    """A lesson folder under a temporary DATABASES_DIR with scripted sessions."""
    monkeypatch.setattr(sqlrun, "DATABASES_DIR", tmp_path)
    folder = tmp_path / "sql" / "demo"
    folder.mkdir(parents=True)
    state = types.SimpleNamespace(answers={}, log=[], sessions=[], namespaces=[], folder=folder)

    def fake_open(dialect, ns, fresh=True):
        state.namespaces.append((dialect, ns))

        def factory(name):
            s = ScriptedSession(state.answers, state.log, name)
            state.sessions.append(s)
            return s

        return factory

    monkeypatch.setattr(sqlrun, "open_lesson_sessions", fake_open)
    return state


SCRIPT = """-- check: names unordered
SELECT name FROM t;
-- show: plan
EXPLAIN SELECT 1;
-- expect-error
INSERT INTO t VALUES (NULL);
-- session: b
UPDATE t SET n = 1;
"""


def test_run_lesson_collects_checks_shows_and_expected_errors(lesson):
    (lesson.folder / "postgresql.sql").write_text(SCRIPT)
    (lesson.folder / "noseed").write_text("")
    lesson.answers.update({
        "SELECT name FROM t": [["b"], ["a"]],
        "EXPLAIN SELECT 1": [["Seq Scan"]],
        "INSERT INTO t VALUES (NULL)": RuntimeError("null value violates not-null\nDETAIL: more"),
    })
    echoed: list[str] = []
    result = sqlrun.run_lesson(lesson.folder, "postgresql", echoed.append)
    assert lesson.namespaces == [("postgresql", "t_sql_demo")]
    assert result.checks == {"names": [["b"], ["a"]]}
    assert result.unordered == {"names"}
    assert result.errors_seen == ["null value violates not-null"]
    assert result.statements == 3
    assert [name for name, _ in lesson.log] == ["a", "a", "a", "b"]
    assert all(s.closed for s in lesson.sessions)
    assert echoed[0] == "-- names (2 rows)\n   b\n   a"
    assert echoed[1] == "-- plan (shown, not checked) (1 row)\n   Seq Scan"
    assert echoed[2] == "-- expected error at postgresql.sql:5: null value violates not-null"


def test_run_lesson_loads_the_seed_first(lesson):
    seed = lesson.folder.parent / "seed"
    seed.mkdir()
    (seed / "mysql.sql").write_text("CREATE TABLE t (n int);\nINSERT INTO t VALUES (1);\n")
    (lesson.folder / "mysql.sql").write_text("-- check: n\nSELECT n FROM t;\n")
    lesson.answers["SELECT n FROM t"] = [[1]]
    result = sqlrun.run_lesson(lesson.folder, "mysql")
    assert [sql for _, sql in lesson.log] == ["CREATE TABLE t (n int)", "INSERT INTO t VALUES (1)", "SELECT n FROM t"]
    assert result.checks == {"n": [[1]]} and result.statements == 3


def test_run_lesson_needs_the_script(lesson):
    with pytest.raises(FileNotFoundError):
        sqlrun.run_lesson(lesson.folder, "oracle")


def test_a_failing_statement_names_file_and_line(lesson):
    (lesson.folder / "postgresql.sql").write_text("SELECT 1;\nSELECT broken;\n")
    (lesson.folder / "noseed").write_text("")
    lesson.answers["SELECT broken"] = RuntimeError("column does not exist")
    with pytest.raises(LessonError, match=r"postgresql postgresql.sql:2 failed: column does not exist"):
        sqlrun.run_lesson(lesson.folder, "postgresql")
    assert all(s.closed for s in lesson.sessions)


def test_an_expected_error_that_does_not_happen_fails(lesson):
    (lesson.folder / "postgresql.sql").write_text("-- expect-error\nSELECT 1;\n")
    (lesson.folder / "noseed").write_text("")
    with pytest.raises(LessonError, match="expected an error, the statement succeeded"):
        sqlrun.run_lesson(lesson.folder, "postgresql")


def test_a_check_name_may_be_used_once(lesson):
    (lesson.folder / "postgresql.sql").write_text("-- check: x\nSELECT 1;\n-- check: x\nSELECT 2;\n")
    (lesson.folder / "noseed").write_text("")
    with pytest.raises(LessonError, match="check name 'x' used twice"):
        sqlrun.run_lesson(lesson.folder, "postgresql")


# --------------------------------------------------------------------------------------
# format_check, expected.json, compare, record
# --------------------------------------------------------------------------------------


def test_format_check_aligns_columns_and_prints_null():
    assert sqlrun.format_check("t", [[1, None], [100, "x"]]) == "-- t (2 rows)\n   1   | NULL\n   100 | x"
    assert sqlrun.format_check("empty", []) == "-- empty (0 rows)"


def test_expected_results_merge_the_per_database_override(tmp_path):
    assert sqlrun.load_expected(tmp_path, "mysql") == {}
    (tmp_path / "expected.json").write_text(json.dumps({"a": [[1]], "b": [[2]]}))
    (tmp_path / "expected.mysql.json").write_text(json.dumps({"b": [[3]]}))
    assert sqlrun.load_expected(tmp_path, "mysql") == {"a": [[1]], "b": [[3]]}
    assert sqlrun.load_expected(tmp_path, "oracle") == {"a": [[1]], "b": [[2]]}


def test_compare_reports_every_kind_of_difference(tmp_path):
    (tmp_path / "expected.json").write_text(json.dumps({
        "same": [[1]], "sorted": [[1], [2]], "changed": [[1]], "missing": [[0]],
    }))
    res = LessonResult("postgresql", checks={
        "same": [[1]], "sorted": [[2], [1]], "changed": [[9]], "extra": [[5]],
    }, unordered={"sorted"})
    problems = sqlrun.compare(tmp_path, res)
    assert problems == [
        "postgresql: check 'changed' differs\n  expected [[1]]\n  actual   [[9]]",
        "postgresql: check 'extra' has no expected result",
        "postgresql: expected check 'missing' was not produced",
    ]
    assert sqlrun.compare(tmp_path, LessonResult("postgresql", checks={
        "same": [[1]], "sorted": [[2], [1]], "changed": [[1]], "missing": [[0]]}, unordered={"sorted"})) == []


def test_record_writes_expected_json_one_row_per_line(tmp_path):
    res = LessonResult("postgresql", checks={"a": [[1, "x"], [2, "y"]], "none": []})
    path = sqlrun.record(tmp_path, res, override=False)
    assert path == tmp_path / "expected.json"
    assert path.read_text() == '{\n  "a": [\n    [1, "x"],\n    [2, "y"]\n  ],\n  "none": []\n}\n'
    assert json.loads(path.read_text()) == res.checks


def test_record_override_keeps_only_the_differences(tmp_path):
    (tmp_path / "expected.json").write_text(json.dumps({"a": [[1]], "b": [[2]]}))
    path = sqlrun.record(tmp_path, LessonResult("oracle", checks={"a": [[1]], "b": [[3]]}), override=True)
    assert path == tmp_path / "expected.oracle.json"
    assert json.loads(path.read_text()) == {"b": [[3]]}
    # once the database agrees again, the override file goes away
    sqlrun.record(tmp_path, LessonResult("oracle", checks={"a": [[1]], "b": [[2]]}), override=True)
    assert not path.exists()
    sqlrun.record(tmp_path, LessonResult("oracle", checks={"a": [[1]]}), override=True)
    assert not path.exists()


# --------------------------------------------------------------------------------------
# Splitter edge cases not covered by test_sqlrun_splitter.py
# --------------------------------------------------------------------------------------


def test_unknown_dialect_is_rejected():
    with pytest.raises(ValueError, match="unknown dialect"):
        sqlrun.split_script("db2", "SELECT 1;")


def test_check_needs_a_name():
    with pytest.raises(ValueError, match="needs a name"):
        sqlrun.split_script("postgresql", "-- check:\nSELECT 1;")


def test_leading_block_comments_are_skipped_for_keyword_tests():
    assert sqlrun._strip_comments("/* a */ -- b\nSELECT 1") == "SELECT 1"
    assert sqlrun._strip_comments("/* never closed") == ""
    assert sqlrun._strip_comments("-- only a comment") == ""


def test_sqlserver_plain_batch_honours_directives_quotes_and_sessions():
    text = (
        "-- check: first\n"
        "SELECT 'a;b' AS [x;y];\n"
        "/* c;\nd */\n"
        "-- show: plan\n"
        "SELECT \"q;\";\n"
        "-- expect-error\n"
        "SELECT 1/0;\n"
        "-- session: b\n"
        "SELECT 2 -- trailing; comment\n"
        "GO\n"
        "SELECT 3\n"
    )
    out = sqlrun.split_script("sqlserver", text)
    assert [s.check for s in out] == ["first", None, None, None, None]
    assert out[0].sql == "-- check: first\nSELECT 'a;b' AS [x;y]"
    assert [s.line for s in out] == [1, 3, 7, 9, 12]
    assert out[1].show == "plan"
    assert out[2].expect_error
    assert [s.session for s in out] == ["a", "a", "a", "b", "b"]
    assert out[4].sql == "SELECT 3"


def test_sqlserver_whole_batch_takes_inner_directives():
    out = sqlrun.split_script("sqlserver", "DECLARE @n int = 1;\n-- check: n\nSELECT @n;\nGO\n")
    assert len(out) == 1 and out[0].check == "n"


# --------------------------------------------------------------------------------------
# main (the command line)
# --------------------------------------------------------------------------------------


@pytest.fixture
def cli(tmp_path, monkeypatch):
    monkeypatch.setattr(sqlrun, "DATABASES_DIR", tmp_path)
    monkeypatch.chdir(tmp_path)
    folder = tmp_path / "sql" / "demo"
    folder.mkdir(parents=True)
    (folder / "postgresql.sql").write_text("-- check: one\nSELECT 1;\n")
    (folder / "mysql.sql").write_text("SELECT 1;\n")
    (folder / "expected.json").write_text(json.dumps({"one": [[1]]}))
    outcomes: dict = {}

    def fake_run(lesson_dir, dialect, echo=None):
        outcome = outcomes.get(dialect, {"one": [[1]]})
        if isinstance(outcome, Exception):
            raise outcome
        if echo:
            echo(f"ran {dialect}")
        return LessonResult(dialect, checks=outcome, statements=1)

    monkeypatch.setattr(sqlrun, "run_lesson", fake_run)
    return types.SimpleNamespace(folder=folder, outcomes=outcomes)


def test_main_split_prints_each_statement(cli, capsys):
    assert sqlrun.main(["split", "sql/demo", "--db", "postgresql"]) == 0
    assert capsys.readouterr().out == "--- line 1 check=one session=a error=False\n-- check: one\nSELECT 1\n"


def test_main_run_prints_every_database_of_the_folder(cli, capsys):
    assert sqlrun.main(["run", str(cli.folder)]) == 0
    out = capsys.readouterr().out
    assert "== sql/demo on postgresql\nran postgresql" in out
    assert "== sql/demo on mysql\nran mysql" in out


def test_main_check_reports_ok_and_mismatch(cli, capsys, monkeypatch):
    monkeypatch.chdir(cli.folder)  # "sql/demo" is not below the cwd: resolved from DATABASES_DIR
    cli.outcomes["mysql"] = {"one": [[2]]}
    assert sqlrun.main(["check", "sql/demo"]) == 1
    out = capsys.readouterr().out
    assert "ok (1 statements, 1 checks)" in out
    assert "mysql: check 'one' differs" in out and "MISMATCH (1 statements, 1 checks)" in out


def test_main_counts_failed_lessons(cli, capsys):
    cli.outcomes["postgresql"] = LessonError("boom")
    assert sqlrun.main(["check", "sql/demo", "--db", "postgresql"]) == 1
    assert "FAILED: boom" in capsys.readouterr().out


def test_main_record_writes_expected_json(cli, capsys):
    cli.outcomes["postgresql"] = {"one": [[1]], "two": [[2]]}
    assert sqlrun.main(["record", "sql/demo", "--db", "postgresql"]) == 0
    assert "wrote sql/demo/expected.json" in capsys.readouterr().out
    assert json.loads((cli.folder / "expected.json").read_text()) == {"one": [[1]], "two": [[2]]}
