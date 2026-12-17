"""Integration tests for mongodb/aggregation: results match the SQL seed's numbers.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "aggregation" / "aggregation.py")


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


def run(db, collection, pipeline):
    return list(db[collection].aggregate(pipeline))


def test_count_by_status(db):
    assert {r["_id"]: r["orders"] for r in run(db, "orders", lesson.count_by_status())} == {
        "cancelled": 2, "delivered": 17, "pending": 2, "shipped": 3,
    }


def test_customer_summary(db):
    rows = run(db, "orders", lesson.customer_summary())
    top = rows[0]
    assert (top["_id"], top["revenue"], top["avg_order"], top["order_ids"]) == (5, 1840, 920.0, [7, 16])
    assert sum(r["orders"] for r in rows) == 22  # 24 orders minus 2 cancelled


def test_revenue_by_category_adds_up(db):
    rows = run(db, "orders", lesson.revenue_by_category())
    total = sum(r["revenue"] for r in rows)
    assert total == sum(r["revenue"] for r in run(db, "orders", lesson.customer_summary()))


def test_lookups_and_anti_join(db):
    assert run(db, "customers", lesson.customers_without_orders()) == [{"name": "Juniper Health"}]
    rows = {r["name"]: r["delivered"] for r in run(db, "customers", lesson.customers_with_orders_in(2024))}
    assert rows["Acme Retail"] == 4 and rows["Juniper Health"] == 0


def test_facet_returns_one_document(db):
    rows = run(db, "orders", lesson.dashboard())
    assert len(rows) == 1 and set(rows[0]) == {"by_year", "by_status", "largest"}
    assert rows[0]["largest"] == [{"_id": 16, "total": 1200}]


def test_bucket_and_count(db):
    buckets = {r["_id"]: r["orders"] for r in run(db, "orders", lesson.order_size_buckets())}
    assert buckets == {0: 5, 100: 9, 250: 5, "500+": 3}
    assert run(db, "orders", lesson.count_big_orders(500)) == [{"big_orders": 3}]
    assert run(db, "orders", lesson.count_big_orders(10_000)) == []


def test_out_and_merge(db):
    run(db, "orders", lesson.to_customer_summary())
    assert db.customer_summary.count_documents({}) == 9
    run(db, "orders", lesson.merge_monthly_sales())
    run(db, "orders", lesson.merge_monthly_sales())
    assert db.monthly_sales.count_documents({}) == 15
    list(db.aggregate(lesson.merge_targets()))
    assert db.monthly_sales.find_one({"_id": "2024-12"})["target"] == 500
    assert db.monthly_sales.find_one({"_id": "2030-01"}) is None  # whenNotMatched: discard
