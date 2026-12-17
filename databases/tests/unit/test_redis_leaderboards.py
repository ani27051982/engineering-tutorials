"""Unit tests for redis/leaderboards: the composite tie-break score, no server needed.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "leaderboards" / "leaderboards.py")


def test_more_points_always_wins_over_earlier_time():
    assert lesson.tie_break_score(101, 9_999_999_999) > lesson.tie_break_score(100, 0)


def test_equal_points_earlier_time_wins():
    assert lesson.tie_break_score(100, 1000) > lesson.tie_break_score(100, 2000)


def test_points_round_trip():
    for pts in (0, 1, 42, 900_000):
        assert lesson.points_from_score(float(lesson.tie_break_score(pts, 1_766_000_000))) == pts


def test_score_must_fit_in_a_double():
    with pytest.raises(ValueError, match="exactly"):
        lesson.tie_break_score(1_000_000, 0)


def test_time_outside_horizon_is_rejected():
    with pytest.raises(ValueError):
        lesson.tie_break_score(1, 10**10)
    with pytest.raises(ValueError):
        lesson.tie_break_score(1, -1)


def test_scores_below_2_pow_53_survive_a_float_round_trip():
    s = lesson.tie_break_score(900_718, 123)
    assert s < lesson.MAX_EXACT and int(float(s)) == s
