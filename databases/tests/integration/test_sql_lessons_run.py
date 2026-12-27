"""Integration: every SQL lesson runs from top to bottom on a real server.

Author: Animesh Kumar Dubey

Each case gives the lesson a fresh schema/database/user, loads the seed and runs the
script with that database's own statement rules. Failures show the file and line.
"""

import re

import pytest

from conftest import DATABASES_DIR, sql_cases
from sqlrun import run_lesson, split_script

pytestmark = pytest.mark.integration

# SQL Server errors that end only their own statement; the rest of the GO batch still runs.
STATEMENT_ONLY = {229, 230, 515, 544, 547, 1222, 2601, 2627, 33504}


@pytest.mark.parametrize("lesson, dialect", sql_cases())
def test_lesson_runs(lesson, dialect):
    result = run_lesson(lesson, dialect)
    assert result.statements > 0


@pytest.mark.parametrize("lesson, dialect", [
    case for case in sql_cases()
    if case.values[1] == "sqlserver" and case.values[0].parent == DATABASES_DIR / "sql"
])
def test_expected_errors_leave_the_rest_of_the_batch_running(lesson, dialect):
    """The runner sends one statement at a time, but sqlcmd sends a whole GO batch. An error
    that ends the batch (syntax, name or type errors) must therefore be alone in it."""
    alone = []
    for batch in re.split(r"(?im)^GO[ \t]*$", (lesson / "sqlserver.sql").read_text()):
        statements = split_script(dialect, batch)
        alone += [len(statements) == 1 for s in statements if s.expect_error]
    errors = run_lesson(lesson, dialect).errors_seen
    assert len(errors) == len(alone)
    shared = [e for e, single in zip(errors, alone) if not single and int(re.match(r"\((\d+)", e).group(1)) not in STATEMENT_ONLY]
    assert not shared, f"put GO lines around the statements with these errors: {shared}"
