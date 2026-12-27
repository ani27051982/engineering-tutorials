"""Unit tests for the shape of the tutorials: every lesson is complete and documented.

Author: Animesh Kumar Dubey
"""

import json
import re
import subprocess
import sys

import pytest

from conftest import DATABASES_DIR, sql_lessons
from sqlrun import DIALECTS, split_script

pytestmark = pytest.mark.unit

CORE = DATABASES_DIR / "sql"


def test_seed_files_are_up_to_date():
    done = subprocess.run([sys.executable, str(DATABASES_DIR / "tools" / "make_seed.py"), "--check"], capture_output=True, text=True)
    assert done.returncode == 0, done.stdout


@pytest.mark.parametrize("lesson", [p for p in sql_lessons()], ids=lambda p: p.relative_to(DATABASES_DIR).as_posix())
def test_every_sql_lesson_is_complete(lesson):
    assert (lesson / "README.md").exists(), "lesson README.md missing"
    assert "Author: Animesh Kumar Dubey" in (lesson / "README.md").read_text()
    if lesson.parent == CORE:
        missing = [d for d in DIALECTS if not (lesson / f"{d}.sql").exists()]
        assert not missing, f"core lessons are taught on all four databases; missing {missing}"
    expected = json.loads((lesson / "expected.json").read_text()) if (lesson / "expected.json").exists() else {}
    for dialect in DIALECTS:
        script = lesson / f"{dialect}.sql"
        if not script.exists():
            continue
        text = script.read_text()
        assert "Author: Animesh Kumar Dubey" in text
        checks = [s.check for s in split_script(dialect, text) if s.check]
        assert len(checks) == len(set(checks)), f"{script.name}: a check name is used twice"
        overrides = lesson / f"expected.{dialect}.json"
        known = set(expected) | (set(json.loads(overrides.read_text())) if overrides.exists() else set())
        assert set(checks) <= known, f"{script.name}: checks without expected results {set(checks) - known}"


def test_readme_lists_every_lesson():
    readme = (DATABASES_DIR / "README.md").read_text()
    for lesson in sql_lessons():
        rel = lesson.relative_to(DATABASES_DIR).as_posix()
        assert re.search(rf"\]\({re.escape(rel)}/?\)", readme), f"databases/README.md does not link {rel}"


@pytest.mark.parametrize("lesson", sorted(CORE.glob("*/sqlserver.sql")), ids=lambda p: p.parent.name)
def test_showplan_is_alone_in_its_batch(lesson):
    """sqlcmd sends everything between two GO lines at once, and SQL Server refuses such a
    batch (Msg 1067) when SET SHOWPLAN_TEXT shares it with other statements."""
    for batch in re.split(r"(?im)^GO[ \t]*$", lesson.read_text()):
        statements = [s.sql for s in split_script("sqlserver", batch)]
        if any(re.search(r"(?im)^SET SHOWPLAN", sql) for sql in statements):
            assert len(statements) == 1, f"put GO before and after SET SHOWPLAN: {statements}"


@pytest.mark.parametrize("script", sorted(DATABASES_DIR.glob("*/*/oracle.sql")), ids=lambda p: p.parent.relative_to(DATABASES_DIR).as_posix())
def test_no_comment_after_a_semicolon_in_oracle_sql(script):
    """SQL*Plus ends a SQL statement only at a ; that closes the line. With a comment behind it
    the ; is sent as part of the statement, which fails (ORA-03405, before 23ai ORA-00911)
    together with the lines after it. Inside a PL/SQL block such comments are fine."""
    text = script.read_text()
    text = re.sub(r"(?ims)^(?:DECLARE|BEGIN|CREATE (?:OR REPLACE )?(?:PROCEDURE|FUNCTION|TRIGGER|PACKAGE|TYPE))\b.*?^/[ \t]*$", "", text)
    broken = [line for line in text.splitlines() if re.search(r";[ \t]*--", line) and not line.lstrip().startswith("--")]
    assert not broken, f"put the comment on its own line above: {broken}"
