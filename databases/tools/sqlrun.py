#!/usr/bin/env python3
"""Run a SQL lesson against a real database and show or check what its queries return.

Author: Animesh Kumar Dubey

Every SQL lesson in ``databases/`` is a folder with one script per database
(``postgresql.sql``, ``mysql.sql``, ``oracle.sql``, ``sqlserver.sql``) and an
``expected.json``. This file is the lesson runner, and it is the lesson's entry
point (its ``main``): it

1. gives the lesson a fresh, private namespace on the server (a schema in
   PostgreSQL, a database in MySQL and SQL Server, a user in Oracle), so lessons
   never see each other's tables and can be run again and again;
2. loads the shared sample data (``databases/sql/seed/<db>.sql``) into it, unless
   the lesson folder has a ``noseed`` file;
3. splits the script into statements exactly the way that database's own client
   does (psql ``$$`` quoting, the mysql ``DELIMITER`` command, the SQL*Plus ``/``
   line after a PL/SQL block, the sqlcmd ``GO`` line) and runs them in order;
4. prints, or compares with ``expected.json``, the rows of every query that is
   marked with a ``-- check: <name>`` comment.

Directives are ordinary SQL comments, so every script still runs unchanged in
psql, mysql, SQL*Plus / SQLcl or sqlcmd:

``-- check: <name>``          record the rows of the next statement under <name>
``-- check: <name> unordered`` the same, but compare the rows as a sorted list
``-- expect-error``           the next statement must fail (constraint demos etc.)
``-- show: <name>``            print the rows of the next statement in ``run`` mode, never compare
                              them (EXPLAIN plans, server settings: anything that varies)
``-- session: b``             run what follows on a second connection (``a`` is the default)

Examples::

    python3 tools/sqlrun.py run   sql/ranking --db postgresql     # print every check
    python3 tools/sqlrun.py check sql/ranking                      # every database the folder has
    python3 tools/sqlrun.py record sql/ranking --db postgresql     # write expected.json

Connection settings come from environment variables (see ``CONNECTIONS``); the
defaults match ``databases/docker-compose.yml``.
"""

from __future__ import annotations

import argparse
import datetime as _dt
import decimal
import json
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Iterable

DATABASES_DIR = Path(__file__).resolve().parent.parent
DIALECTS = ("postgresql", "mysql", "oracle", "sqlserver")

# Defaults match docker-compose.yml; CI sets the same values.
CONNECTIONS = {
    "postgresql": {
        "host": os.environ.get("PG_HOST", "localhost"),
        "port": int(os.environ.get("PG_PORT", "5432")),
        "user": os.environ.get("PG_USER", "tutorial"),
        "password": os.environ.get("PG_PASSWORD", "tutorial"),
        "dbname": os.environ.get("PG_DATABASE", "tutorial"),
    },
    "mysql": {
        "host": os.environ.get("MYSQL_HOST", "127.0.0.1"),
        "port": int(os.environ.get("MYSQL_PORT", "3306")),
        # root, because every lesson gets its own database (CREATE DATABASE)
        "user": os.environ.get("MYSQL_USER", "root"),
        "password": os.environ.get("MYSQL_PASSWORD", "tutorial"),
    },
    "oracle": {
        "host": os.environ.get("ORACLE_HOST", "localhost"),
        "port": int(os.environ.get("ORACLE_PORT", "1521")),
        "service": os.environ.get("ORACLE_SERVICE", "FREEPDB1"),
        # SYSTEM creates one user (= schema) per lesson
        "user": os.environ.get("ORACLE_USER", "system"),
        "password": os.environ.get("ORACLE_PASSWORD", "tutorial"),
    },
    "sqlserver": {
        "host": os.environ.get("MSSQL_HOST", "localhost"),
        "port": int(os.environ.get("MSSQL_PORT", "1433")),
        "user": os.environ.get("MSSQL_USER", "sa"),
        "password": os.environ.get("MSSQL_PASSWORD", "Tutorial_Pass1"),
    },
}

LESSON_PASSWORD = "Lesson_Pass1"


# --------------------------------------------------------------------------------------
# Splitting scripts into statements
# --------------------------------------------------------------------------------------


@dataclass
class Statement:
    """One unit sent to the server, plus the directives that preceded it."""

    sql: str
    line: int
    check: str | None = None
    unordered: bool = False
    expect_error: bool = False
    session: str = "a"
    show: str | None = None


_PLSQL_START = re.compile(
    r"^\s*(?:CREATE\s+(?:OR\s+REPLACE\s+)?(?:(?:NON)?EDITIONABLE\s+)?"
    r"(?:PROCEDURE|FUNCTION|TRIGGER|PACKAGE|TYPE)\b|DECLARE\b|BEGIN\b)",
    re.IGNORECASE,
)
_TSQL_WHOLE_BATCH = re.compile(
    r"^\s*(?:CREATE\s+(?:OR\s+ALTER\s+)?(?:PROC|PROCEDURE|FUNCTION|TRIGGER|VIEW|SCHEMA)\b"
    r"|ALTER\s+(?:PROC|PROCEDURE|FUNCTION|TRIGGER|VIEW)\b|DECLARE\b|BEGIN\b|IF\b|WHILE\b)",
    re.IGNORECASE,
)
# Directives are lower case and need a colon ("-- check: name"), except "-- expect-error", which stands
# alone. That way an ordinary comment such as "-- shows the plan" or "-- Session b waits" is just a comment.
_DIRECTIVE = re.compile(r"^\s*--\s*(check|show|session|expect-error)(?:(?<=error)\s*$|\s*:\s*)(.*?)\s*$")


def _first_line(sql: str, line: int) -> int:
    """The line a statement starts on: ``line`` is where its text (with leading newlines) began."""
    return line + sql[: len(sql) - len(sql.lstrip())].count("\n")


def _strip_comments(sql: str) -> str:
    """The statement without leading comments and blank lines (for keyword tests)."""
    out = sql
    while True:
        s = out.lstrip()
        if s.startswith("--"):
            nl = s.find("\n")
            out = "" if nl < 0 else s[nl + 1 :]
        elif s.startswith("/*"):
            end = s.find("*/")
            out = "" if end < 0 else s[end + 2 :]
        else:
            return s


class _Scanner:
    """Walks a script once, honouring quotes and comments, and cuts it into statements.

    The rules per dialect are the ones the database's own command-line client uses,
    which is what lets the same file run in psql, mysql, SQL*Plus and sqlcmd.
    """

    def __init__(self, dialect: str, text: str):
        if dialect not in DIALECTS:
            raise ValueError(f"unknown dialect {dialect!r}")
        self.dialect = dialect
        self.text = text.replace("\r\n", "\n")
        self.statements: list[Statement] = []
        self.pending: dict[str, Any] = {}
        self.session = "a"

    # -- helpers -------------------------------------------------------------------
    def _emit(self, sql: str, line: int) -> None:
        body = sql.strip()
        if not _strip_comments(body).strip():
            return
        self.statements.append(
            Statement(
                sql=body,
                line=_first_line(sql, line),
                check=self.pending.get("check"),
                unordered=self.pending.get("unordered", False),
                expect_error=self.pending.get("expect_error", False),
                session=self.session,
                show=self.pending.get("show"),
            )
        )
        self.pending = {}

    def _directive(self, comment_line: str) -> None:
        m = _DIRECTIVE.match(comment_line)
        if not m:
            return
        kind, arg = m.group(1).lower(), m.group(2)
        if kind == "check":
            parts = arg.split()
            if not parts:
                raise ValueError(f"-- check: needs a name ({comment_line!r})")
            self.pending["check"] = parts[0]
            self.pending["unordered"] = "unordered" in (p.lower() for p in parts[1:])
        elif kind == "show":
            self.pending["show"] = arg or "output"
        elif kind == "expect-error":
            self.pending["expect_error"] = True
        elif kind == "session":
            self.session = (arg or "a").strip().lower()

    # -- main loop -------------------------------------------------------------------
    def split(self) -> list[Statement]:
        text = self.text
        n = len(text)
        i = 0
        buf: list[str] = []
        start_line = 1
        line = 1
        delimiter = ";"
        at_line_start = True

        def buf_text() -> str:
            return "".join(buf)

        while i < n:
            ch = text[i]

            # Whole-line commands of the clients: DELIMITER (mysql), GO (sqlcmd), / (SQL*Plus)
            if at_line_start:
                eol = text.find("\n", i)
                eol = n if eol < 0 else eol
                raw_line = text[i:eol]
                stripped = raw_line.strip()
                if self.dialect == "mysql" and re.match(r"(?i)^DELIMITER\s+\S+$", stripped):
                    self._emit(buf_text(), start_line)
                    buf = []
                    delimiter = stripped.split()[1]
                    i = eol + 1
                    line += 1
                    start_line = line
                    continue
                if self.dialect == "sqlserver" and re.match(r"(?i)^GO$", stripped):
                    self._flush_tsql_batch(buf_text(), start_line)
                    buf = []
                    i = eol + 1
                    line += 1
                    start_line = line
                    continue
                if self.dialect == "oracle" and stripped == "/":
                    self._emit(buf_text(), start_line)
                    buf = []
                    i = eol + 1
                    line += 1
                    start_line = line
                    continue
                if stripped.startswith("--") and not _strip_comments(buf_text()).strip():
                    # a comment line before any SQL of the next statement: maybe a directive
                    self._directive(stripped)
                at_line_start = False

            if ch == "\n":
                buf.append(ch)
                line += 1
                i += 1
                at_line_start = True
                continue

            # comments
            if text.startswith("--", i) or (self.dialect == "mysql" and ch == "#"):
                eol = text.find("\n", i)
                eol = n if eol < 0 else eol
                buf.append(text[i:eol])
                i = eol
                continue
            if text.startswith("/*", i):
                end = text.find("*/", i + 2)
                end = n if end < 0 else end + 2
                chunk = text[i:end]
                buf.append(chunk)
                line += chunk.count("\n")
                i = end
                continue

            # quoted text
            if ch in ("'", '"') or (ch == "`" and self.dialect == "mysql") or (
                ch == "[" and self.dialect == "sqlserver"
            ):
                close = "]" if ch == "[" else ch
                j = i + 1
                while j < n:
                    if text[j] == close:
                        if j + 1 < n and text[j + 1] == close:  # doubled quote = escaped quote
                            j += 2
                            continue
                        break
                    if self.dialect == "mysql" and text[j] == "\\" and ch != "`":
                        j += 2
                        continue
                    j += 1
                chunk = text[i : j + 1]
                buf.append(chunk)
                line += chunk.count("\n")
                i = j + 1
                continue
            if self.dialect == "oracle" and ch in "qQ" and i + 2 < n and text[i + 1] == "'":
                # q'[ ... ]' alternative quoting
                opener = text[i + 2]
                closer = {"[": "]", "(": ")", "{": "}", "<": ">"}.get(opener, opener)
                end = text.find(closer + "'", i + 3)
                end = n if end < 0 else end + 2
                chunk = text[i:end]
                buf.append(chunk)
                line += chunk.count("\n")
                i = end
                continue
            if self.dialect == "postgresql" and ch == "$":
                m = re.match(r"\$[A-Za-z_]*\$", text[i:])
                if m:
                    tag = m.group(0)
                    end = text.find(tag, i + len(tag))
                    end = n if end < 0 else end + len(tag)
                    chunk = text[i:end]
                    buf.append(chunk)
                    line += chunk.count("\n")
                    i = end
                    continue

            # statement terminators
            if text.startswith(delimiter, i) and self.dialect != "sqlserver":
                current = buf_text()
                if self.dialect == "oracle" and _PLSQL_START.match(_strip_comments(current)):
                    # inside a PL/SQL block ';' is part of the code; the '/' line ends it
                    buf.append(ch)
                    i += 1
                    continue
                self._emit(current, start_line)
                buf = []
                i += len(delimiter)
                start_line = line
                continue

            buf.append(ch)
            i += 1

        tail = buf_text()
        if self.dialect == "sqlserver":
            self._flush_tsql_batch(tail, start_line)
        else:
            self._emit(tail, start_line)
        return self.statements

    def _flush_tsql_batch(self, batch: str, line: int) -> None:
        """A GO batch: kept whole when it is a module or uses variables/control flow,
        otherwise split on ';' so each checked query is its own statement."""
        body = _strip_comments(batch)
        if not body.strip():
            return
        if _TSQL_WHOLE_BATCH.match(body):
            # directives inside a whole batch apply to the batch (its last result set)
            self._collect_inner_directives(batch)
            self._emit(batch, line)
            return
        parts = _split_simple(batch, line, self.session)
        if parts and self.pending:
            first = parts[0]
            first.check = first.check or self.pending.get("check")
            first.unordered = first.unordered or self.pending.get("unordered", False)
            first.expect_error = first.expect_error or self.pending.get("expect_error", False)
            first.show = first.show or self.pending.get("show")
        self.pending = {}
        if parts:
            self.session = parts[-1].session
        self.statements.extend(parts)

    def _collect_inner_directives(self, batch: str) -> None:
        for raw in batch.split("\n"):
            if raw.strip().startswith("--"):
                self._directive(raw.strip())


def _split_simple(batch: str, line: int, session: str = "a") -> list[Statement]:
    """Split a plain T-SQL batch on ';' honouring quotes, [brackets] and comments."""
    out: list[Statement] = []
    buf: list[str] = []
    i, n = 0, len(batch)
    cur_line = line
    start = line
    at_line_start = True
    pending: dict[str, Any] = {}

    def emit(text: str, ln: int) -> None:
        nonlocal pending
        if _strip_comments(text).strip():
            out.append(
                Statement(
                    text.strip(), _first_line(text, ln), pending.get("check"), pending.get("unordered", False),
                    pending.get("expect_error", False), session, pending.get("show"),
                )
            )
            pending = {}

    while i < n:
        ch = batch[i]
        if at_line_start:
            eol = batch.find("\n", i)
            eol = n if eol < 0 else eol
            stripped = batch[i:eol].strip()
            if stripped.startswith("--") and not _strip_comments("".join(buf)).strip():
                m = _DIRECTIVE.match(stripped)
                if m:
                    kind, arg = m.group(1).lower(), m.group(2)
                    if kind == "check":
                        parts = arg.split()
                        pending["check"] = parts[0]
                        pending["unordered"] = "unordered" in (p.lower() for p in parts[1:])
                    elif kind == "show":
                        pending["show"] = arg or "output"
                    elif kind == "expect-error":
                        pending["expect_error"] = True
                    else:
                        session = (arg or "a").strip().lower()
            at_line_start = False
        if ch == "\n":
            buf.append(ch)
            cur_line += 1
            i += 1
            at_line_start = True
            continue
        if batch.startswith("--", i):
            eol = batch.find("\n", i)
            eol = n if eol < 0 else eol
            buf.append(batch[i:eol])
            i = eol
            continue
        if batch.startswith("/*", i):
            end = batch.find("*/", i + 2)
            end = n if end < 0 else end + 2
            buf.append(batch[i:end])
            cur_line += batch[i:end].count("\n")
            i = end
            continue
        if ch in ("'", '"', "["):
            close = "]" if ch == "[" else ch
            j = i + 1
            while j < n:
                if batch[j] == close:
                    if j + 1 < n and batch[j + 1] == close:
                        j += 2
                        continue
                    break
                j += 1
            buf.append(batch[i : j + 1])
            cur_line += batch[i : j + 1].count("\n")
            i = j + 1
            continue
        if ch == ";":
            emit("".join(buf), start)
            buf = []
            start = cur_line
            i += 1
            continue
        buf.append(ch)
        i += 1
    emit("".join(buf), start)
    return out


def split_script(dialect: str, text: str) -> list[Statement]:
    """Split ``text`` into the statements that ``dialect``'s own client would send."""
    return _Scanner(dialect, text).split()


# --------------------------------------------------------------------------------------
# Normalising values so four databases can be compared with one expected.json
# --------------------------------------------------------------------------------------


def normalize(value: Any) -> Any:
    """Turn a driver value into plain JSON.

    * integers stay integers; other numbers are rounded to 2 decimals (and become an
      integer when that loses nothing), because AVG/division precision differs per database;
    * dates become ``YYYY-MM-DD``; date-times become ``YYYY-MM-DD HH:MM:SS``, or just the
      date when the time is midnight (Oracle's DATE always carries a time);
    * booleans become 1/0 (MySQL and older Oracle have no boolean type);
    * LOBs, bytes and JSON documents become text.
    """
    if value is None:
        return None
    if isinstance(value, bool):
        return 1 if value else 0
    if isinstance(value, int):
        return value
    if isinstance(value, (float, decimal.Decimal)):
        rounded = round(float(value), 2)
        return int(rounded) if rounded == int(rounded) else rounded
    if isinstance(value, _dt.datetime):
        if value.time() == _dt.time(0, 0):
            return value.date().isoformat()
        return value.replace(microsecond=0, tzinfo=None).isoformat(sep=" ")
    if isinstance(value, _dt.date):
        return value.isoformat()
    if isinstance(value, _dt.time):
        return value.replace(microsecond=0).isoformat()
    if isinstance(value, _dt.timedelta):
        return str(value)
    if isinstance(value, (bytes, bytearray, memoryview)):
        return bytes(value).decode("utf-8", "replace")
    if isinstance(value, (dict, list)):
        return json.dumps(value, sort_keys=True, separators=(",", ":"))
    if hasattr(value, "read"):  # Oracle LOB
        return normalize(value.read())
    if isinstance(value, str):
        return value.rstrip() if value.endswith(" ") and len(value.rstrip()) else value
    return str(value)


def normalize_rows(rows: Iterable[Iterable[Any]]) -> list[list[Any]]:
    return [[normalize(v) for v in row] for row in rows]


# --------------------------------------------------------------------------------------
# Connections and per-lesson namespaces
# --------------------------------------------------------------------------------------


def namespace_for(lesson_dir: Path) -> str:
    """``databases/sql/ranking`` -> ``t_sql_ranking`` (valid in all four databases)."""
    rel = lesson_dir.resolve().relative_to(DATABASES_DIR)
    return "t_" + "_".join(p for p in rel.parts).replace("-", "_").lower()


class Session:
    """A connection plus the per-dialect way of running one statement."""

    def __init__(self, dialect: str, conn: Any):
        self.dialect = dialect
        self.conn = conn

    def execute(self, sql: str) -> list[list[Any]] | None:
        """Run one statement; return the rows of its (last) result set, if any."""
        if self.dialect == "oracle":
            text = sql
            if not _PLSQL_START.match(_strip_comments(text)):
                text = text.rstrip().rstrip(";")
            cur = self.conn.cursor()
            try:
                cur.execute(text)
                return [list(r) for r in cur.fetchall()] if cur.description else None
            finally:
                cur.close()
        cur = self.conn.cursor()
        try:
            cur.execute(sql)
            rows = None
            while True:
                if cur.description:
                    rows = [list(r) for r in cur.fetchall()]
                if self.dialect in ("sqlserver", "mysql"):
                    try:
                        more = cur.nextset()
                    except Exception:  # driver quirk: a failing nextset() means no more results
                        more = None
                    if not more:
                        break
                else:
                    break
            return rows
        finally:
            try:
                cur.close()
            except Exception:
                pass

    def close(self) -> None:
        try:
            if self.dialect == "oracle":
                self.conn.commit()
            self.conn.close()
        except Exception:
            pass


def _connect_admin(dialect: str) -> Any:
    c = CONNECTIONS[dialect]
    if dialect == "postgresql":
        import psycopg

        return psycopg.connect(
            host=c["host"], port=c["port"], user=c["user"], password=c["password"],
            dbname=c["dbname"], autocommit=True,
        )
    if dialect == "mysql":
        import pymysql

        return pymysql.connect(
            host=c["host"], port=c["port"], user=c["user"], password=c["password"],
            autocommit=True, client_flag=pymysql.constants.CLIENT.MULTI_STATEMENTS,
        )
    if dialect == "oracle":
        import oracledb

        return oracledb.connect(
            user=c["user"], password=c["password"], dsn=f"{c['host']}:{c['port']}/{c['service']}"
        )
    if dialect == "sqlserver":
        import pymssql

        conn = pymssql.connect(
            server=c["host"], port=str(c["port"]), user=c["user"], password=c["password"],
            autocommit=True, tds_version="7.4",
        )
        return conn
    raise ValueError(dialect)


def open_lesson_sessions(dialect: str, ns: str, fresh: bool = True) -> Callable[[str], Session]:
    """Create (when ``fresh``) the lesson's namespace and return a session factory for it."""
    c = CONNECTIONS[dialect]
    admin = _connect_admin(dialect)
    try:
        if fresh:
            if dialect == "postgresql":
                with admin.cursor() as cur:
                    cur.execute(f"DROP SCHEMA IF EXISTS {ns} CASCADE")
                    cur.execute(f"CREATE SCHEMA {ns}")
            elif dialect == "mysql":
                with admin.cursor() as cur:
                    cur.execute(f"DROP DATABASE IF EXISTS {ns}")
                    cur.execute(f"CREATE DATABASE {ns}")
            elif dialect == "sqlserver":
                cur = admin.cursor()
                cur.execute(
                    f"IF DB_ID('{ns}') IS NOT NULL BEGIN "
                    f"ALTER DATABASE [{ns}] SET SINGLE_USER WITH ROLLBACK IMMEDIATE; "
                    f"DROP DATABASE [{ns}]; END"
                )
                cur.execute(f"CREATE DATABASE [{ns}]")
                cur.close()
            elif dialect == "oracle":
                cur = admin.cursor()
                # kill leftover sessions of an interrupted run, then recreate the user
                cur.execute(
                    "SELECT sid, serial# FROM v$session WHERE username = :u", u=ns.upper()
                )
                for sid, serial in cur.fetchall():
                    try:
                        cur.execute(f"ALTER SYSTEM KILL SESSION '{sid},{serial}' IMMEDIATE")
                    except Exception:
                        pass
                try:
                    cur.execute(f"DROP USER {ns} CASCADE")
                except Exception as e:  # ORA-01918: user does not exist
                    if "ORA-01918" not in str(e):
                        raise
                cur.execute(f'CREATE USER {ns} IDENTIFIED BY "{LESSON_PASSWORD}" QUOTA UNLIMITED ON USERS')
                # DBA keeps the lessons simple (roles, grants, partitions, plans); the user
                # only exists for the lesson and is dropped on the next run.
                cur.execute(f"GRANT DBA TO {ns}")
                cur.close()
    finally:
        admin.close()

    def factory(_name: str) -> Session:
        if dialect == "postgresql":
            import psycopg

            conn = psycopg.connect(
                host=c["host"], port=c["port"], user=c["user"], password=c["password"],
                dbname=c["dbname"], autocommit=True,
                options=f"-c search_path={ns},public",
            )
        elif dialect == "mysql":
            import pymysql

            conn = pymysql.connect(
                host=c["host"], port=c["port"], user=c["user"], password=c["password"],
                database=ns, autocommit=True,
                client_flag=pymysql.constants.CLIENT.MULTI_STATEMENTS,
            )
        elif dialect == "sqlserver":
            import pymssql

            conn = pymssql.connect(
                server=c["host"], port=str(c["port"]), user=c["user"], password=c["password"],
                database=ns, autocommit=True, tds_version="7.4",
            )
        else:
            import oracledb

            conn = oracledb.connect(
                user=ns, password=LESSON_PASSWORD, dsn=f"{c['host']}:{c['port']}/{c['service']}"
            )
            # SQL*Plus-like: statements are not auto-committed; the script says COMMIT
            conn.autocommit = False
            cur = conn.cursor()
            cur.execute("ALTER SESSION SET NLS_DATE_FORMAT = 'YYYY-MM-DD'")
            cur.close()
        return Session(dialect, conn)

    return factory


# --------------------------------------------------------------------------------------
# Running a lesson
# --------------------------------------------------------------------------------------


class LessonError(AssertionError):
    """A statement failed (or an expected failure did not happen)."""


@dataclass
class LessonResult:
    dialect: str
    checks: dict[str, list[list[Any]]] = field(default_factory=dict)
    unordered: set[str] = field(default_factory=set)
    errors_seen: list[str] = field(default_factory=list)
    statements: int = 0


def seed_path(dialect: str) -> Path:
    return DATABASES_DIR / "sql" / "seed" / f"{dialect}.sql"


def lesson_dialects(lesson_dir: Path) -> list[str]:
    return [d for d in DIALECTS if (lesson_dir / f"{d}.sql").exists()]


def run_lesson(lesson_dir: Path, dialect: str, echo: Callable[[str], None] | None = None) -> LessonResult:
    """Run one lesson script on a fresh namespace and collect its checked results."""
    lesson_dir = lesson_dir.resolve()
    script = lesson_dir / f"{dialect}.sql"
    if not script.exists():
        raise FileNotFoundError(script)
    ns = namespace_for(lesson_dir)
    factory = open_lesson_sessions(dialect, ns)
    sessions: dict[str, Session] = {}
    result = LessonResult(dialect)

    def session(name: str) -> Session:
        if name not in sessions:
            sessions[name] = factory(name)
        return sessions[name]

    try:
        units: list[tuple[str, Statement]] = []
        if not (lesson_dir / "noseed").exists():
            units += [("seed", s) for s in split_script(dialect, seed_path(dialect).read_text())]
        units += [("lesson", s) for s in split_script(dialect, script.read_text())]
        for origin, st in units:
            where = f"{script.name if origin == 'lesson' else 'seed/' + seed_path(dialect).name}:{st.line}"
            try:
                rows = session(st.session).execute(st.sql)
            except Exception as e:  # noqa: BLE001 - every driver has its own error type
                if st.expect_error:
                    msg = str(e).strip().splitlines()[0][:160]
                    result.errors_seen.append(msg)
                    if echo:
                        echo(f"-- expected error at {where}: {msg}")
                    continue
                raise LessonError(f"{dialect} {where} failed: {e}\n{st.sql}") from e
            if st.expect_error:
                raise LessonError(f"{dialect} {where}: expected an error, the statement succeeded\n{st.sql}")
            result.statements += 1
            if st.show and echo:
                echo(format_check(f"{st.show} (shown, not checked)", normalize_rows(rows or [])))
            if st.check:
                norm = normalize_rows(rows or [])
                if st.check in result.checks:
                    raise LessonError(f"{dialect} {where}: check name {st.check!r} used twice")
                result.checks[st.check] = norm
                if st.unordered:
                    result.unordered.add(st.check)
                if echo:
                    echo(format_check(st.check, norm))
    finally:
        for s in sessions.values():
            s.close()
    return result


def format_check(name: str, rows: list[list[Any]]) -> str:
    """A small text table, the way the lesson prints its results."""
    lines = [f"-- {name} ({len(rows)} row{'s' if len(rows) != 1 else ''})"]
    if rows:
        cells = [["NULL" if v is None else str(v) for v in r] for r in rows]
        widths = [max(len(r[i]) for r in cells) for i in range(len(cells[0]))]
        for r in cells:
            lines.append("   " + " | ".join(v.ljust(w) for v, w in zip(r, widths)).rstrip())
    return "\n".join(lines)


# --------------------------------------------------------------------------------------
# expected.json
# --------------------------------------------------------------------------------------


def load_expected(lesson_dir: Path, dialect: str) -> dict[str, list[list[Any]]]:
    """``expected.json`` merged with ``expected.<dialect>.json`` (per-database differences)."""
    exp: dict[str, Any] = {}
    base = lesson_dir / "expected.json"
    if base.exists():
        exp.update(json.loads(base.read_text()))
    override = lesson_dir / f"expected.{dialect}.json"
    if override.exists():
        exp.update(json.loads(override.read_text()))
    return exp


def compare(lesson_dir: Path, result: LessonResult) -> list[str]:
    """Differences between a run and the expected results (empty list = match)."""
    expected = load_expected(lesson_dir, result.dialect)
    problems = []
    for name, rows in result.checks.items():
        if name not in expected:
            problems.append(f"{result.dialect}: check {name!r} has no expected result")
            continue
        want = expected[name]
        got = rows
        if name in result.unordered:
            key = lambda r: json.dumps(r, sort_keys=True)  # noqa: E731
            want, got = sorted(want, key=key), sorted(got, key=key)
        if want != got:
            problems.append(
                f"{result.dialect}: check {name!r} differs\n  expected {json.dumps(want)}\n  actual   {json.dumps(got)}"
            )
    for name in expected:
        if name not in result.checks:
            problems.append(f"{result.dialect}: expected check {name!r} was not produced")
    return problems


def record(lesson_dir: Path, result: LessonResult, override: bool) -> Path:
    """Write expected.json (or, with ``override``, only the checks that differ from it)."""
    if not override:
        path = lesson_dir / "expected.json"
        data = result.checks
    else:
        base = json.loads((lesson_dir / "expected.json").read_text())
        data = {k: v for k, v in result.checks.items() if base.get(k) != v}
        path = lesson_dir / f"expected.{result.dialect}.json"
        if not data:
            if path.exists():
                path.unlink()
            return path
    path.write_text(_dump_expected(data))
    return path


def _dump_expected(data: dict[str, Any]) -> str:
    """One row per line: readable diffs in review."""
    parts = []
    for k, rows in data.items():
        inner = ",\n".join("    " + json.dumps(r, ensure_ascii=False) for r in rows)
        parts.append(f"  {json.dumps(k)}: [\n{inner}\n  ]" if rows else f"  {json.dumps(k)}: []")
    return "{\n" + ",\n".join(parts) + "\n}\n"


# --------------------------------------------------------------------------------------
# main
# --------------------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    """Command line: ``run`` prints a lesson, ``check`` compares it, ``record`` writes expected.json."""
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("action", choices=["run", "check", "record", "split"])
    p.add_argument("lessons", nargs="+", help="lesson folders, e.g. sql/ranking")
    p.add_argument("--db", action="append", choices=DIALECTS, help="database(s); default: every script in the folder")
    p.add_argument("--override", action="store_true", help="record: write expected.<db>.json with only the differences")
    args = p.parse_args(argv)
    failed = 0
    for lesson in args.lessons:
        lesson_dir = Path(lesson)
        if not lesson_dir.is_absolute():
            lesson_dir = (Path.cwd() / lesson_dir) if (Path.cwd() / lesson_dir).exists() else DATABASES_DIR / lesson
        dbs = args.db or lesson_dialects(lesson_dir)
        for db in dbs:
            if args.action == "split":
                for st in split_script(db, (lesson_dir / f"{db}.sql").read_text()):
                    print(f"--- line {st.line} check={st.check} session={st.session} error={st.expect_error}\n{st.sql}")
                continue
            print(f"== {lesson_dir.relative_to(DATABASES_DIR)} on {db}")
            echo = print if args.action == "run" else None
            try:
                res = run_lesson(lesson_dir, db, echo)
            except LessonError as e:
                print(f"FAILED: {e}")
                failed += 1
                continue
            if args.action == "record":
                path = record(lesson_dir, res, args.override)
                print(f"wrote {path.relative_to(DATABASES_DIR)}")
            elif args.action == "check":
                problems = compare(lesson_dir, res)
                for prob in problems:
                    print(prob)
                failed += bool(problems)
                print("ok" if not problems else "MISMATCH", f"({res.statements} statements, {len(res.checks)} checks)")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
