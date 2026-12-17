"""Unit tests for mongodb/windowfunctions: window specifications in the pipelines.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "windowfunctions" / "windowfunctions.py")


def window_stages(pipeline):
    return [s["$setWindowFields"] for s in pipeline if "$setWindowFields" in s]


def test_rank_functions_have_exactly_one_sort_field():
    # MongoDB rejects $rank/$denseRank/$documentNumber with more than one sortBy field.
    for pipeline in (lesson.rank_customers(), lesson.row_number(), lesson.biggest_order_per_customer()):
        for stage in window_stages(pipeline):
            assert len(stage["sortBy"]) == 1


def test_row_number_sorts_by_a_composite_key():
    first = lesson.row_number()[0]["$set"]["_sort_key"]
    assert first == {"orders": "$orders", "neg_id": {"$multiply": ["$_id", -1]}}
    assert lesson.row_number()[-1] == {"$unset": "_sort_key"}


def test_documents_and_range_windows():
    out = window_stages(lesson.three_day_sums("North"))[0]["output"]
    assert out["last_3_rows"]["window"] == {"documents": [-2, 0]}
    assert out["last_3_days"]["window"] == {"range": [-2, 0], "unit": "day"}


def test_running_total_is_unbounded_preceding():
    out = window_stages(lesson.running_total([1]))[0]["output"]
    assert out["running"]["window"] == {"documents": ["unbounded", "current"]}
    assert "window" not in out["customer_total"]  # whole partition


def test_shift_is_lag_and_lead():
    out = window_stages(lesson.lag_lead_moving_avg("North"))[0]["output"]
    assert out["prev"]["$shift"]["by"] == -1
    assert out["next"]["$shift"]["by"] == 1


def test_sample_data_matches_the_sql_seed():
    assert len(lesson.NORTH) == 11 and len(lesson.SOUTH) == 14
    assert {4, 5, 9}.isdisjoint(lesson.NORTH)
