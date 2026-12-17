"""Integration: every SQL lesson runs from top to bottom on a real server.

Author: Animesh Kumar Dubey

Each case gives the lesson a fresh schema/database/user, loads the seed and runs the
script with that database's own statement rules. Failures show the file and line.
"""

import pytest

from conftest import sql_cases
from sqlrun import run_lesson

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("lesson, dialect", sql_cases())
def test_lesson_runs(lesson, dialect):
    result = run_lesson(lesson, dialect)
    assert result.statements > 0
