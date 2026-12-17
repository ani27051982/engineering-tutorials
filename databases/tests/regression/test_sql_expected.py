"""Regression: every checked query returns exactly the rows in the lesson's expected.json.

Author: Animesh Kumar Dubey

The four SQL databases share one expected.json per core lesson, so a dialect that drifts
(a different tie order, NULL handling, rounding) fails here. Legitimate differences live
in expected.<db>.json next to it, and the lesson README explains each one.
"""

import pytest

from conftest import sql_cases
from sqlrun import compare, run_lesson

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("lesson, dialect", sql_cases())
def test_lesson_matches_expected(lesson, dialect):
    problems = compare(lesson, run_lesson(lesson, dialect))
    assert not problems, "\n".join(problems)
