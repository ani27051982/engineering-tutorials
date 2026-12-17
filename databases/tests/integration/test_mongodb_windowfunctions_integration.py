"""Integration tests for mongodb/windowfunctions: ranks, running totals, windows, gap filling.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient
from pymongo.errors import OperationFailure

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "windowfunctions" / "windowfunctions.py")


@pytest.fixture
def db():
    require("mongodb")
    client = MongoClient(os.environ.get("MONGODB_URL", lesson.DEFAULT_URL))
    client.drop_database(lesson.DB_NAME)
    database = client[lesson.DB_NAME]
    lesson.seed(database)
    yield database
    client.drop_database(lesson.DB_NAME)
    client.close()


def test_rank_dense_rank_row_number(db):
    rows = list(db.orders.aggregate(lesson.rank_customers()))
    assert [r["rank"] for r in rows] == [1, 2, 3, 3, 3, 3, 3, 3, 9]
    assert [r["dense_rank"] for r in rows] == [1, 2, 3, 3, 3, 3, 3, 3, 4]
    assert [r["row_number"] for r in rows] == list(range(1, 10))
    assert [r["_id"] for r in rows] == [1, 2, 3, 5, 6, 7, 8, 9, 4]


def test_rank_with_two_sort_fields_is_rejected(db):
    with pytest.raises(OperationFailure):
        list(db.orders.aggregate([{"$setWindowFields": {"sortBy": {"total": -1, "_id": 1}, "output": {"r": {"$rank": {}}}}}]))


def test_running_total_ends_at_customer_total(db):
    rows = list(db.orders.aggregate(lesson.running_total([1])))
    assert [r["running"] for r in rows] == [170, 370, 535, 735, 935]


def test_range_window_sees_the_gap(db):
    rows = {r["day"]: r for r in db.daily_sales.aggregate(lesson.three_day_sums("North"))}
    assert rows[6]["last_3_rows"] == 135 + 110 + 150
    assert rows[6]["last_3_days"] == 150


def test_lag_lead(db):
    rows = list(db.daily_sales.aggregate(lesson.lag_lead_moving_avg("South")))
    assert rows[0]["prev"] is None and rows[-1]["next"] is None
    assert rows[1]["change"] == 5


def test_top_n_and_fill(db):
    top = {r["_id"]: r["top"] for r in db.orders.aggregate(lesson.top_orders_with_topn(2))}
    assert top[1] == [3, 17]
    filled = list(db.daily_sales.aggregate(lesson.fill_gaps("North")))
    assert len(filled) == 14 and [r["day"] for r in filled if r["filled"]] == [4, 5, 9]
