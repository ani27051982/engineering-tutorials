"""Integration tests for mongodb/schemadesign: patterns, the size limit and $jsonSchema validation.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient
from pymongo.errors import WriteError

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "schemadesign" / "schemadesign.py")


@pytest.fixture
def db():
    require("mongodb")
    client = MongoClient(os.environ.get("MONGODB_URL", lesson.DEFAULT_URL))
    client.drop_database(lesson.DB_NAME)
    yield client[lesson.DB_NAME]
    client.drop_database(lesson.DB_NAME)
    client.close()


def test_many_to_many_lookup_matches_array_elements(db):
    suppliers, products = lesson.products_with_suppliers()
    db.suppliers.insert_many(suppliers)
    db.products.insert_many(products)
    rows = {r["name"]: r["products"] for r in db.suppliers.aggregate(lesson.supplier_catalogue_pipeline())}
    assert rows["Home Makers"] == ["Desk Lamp", "Monitor Arm"]


def test_subset_keeps_only_the_newest(db):
    db.products.insert_one({"_id": 1})
    for month in range(1, 6):
        lesson.add_review(db, 1, {"date": lesson.day(f"2025-0{month}-01"), "stars": 5})
    doc = db.products.find_one({"_id": 1})
    assert doc["review_count"] == 5 and db.reviews.count_documents({}) == 5
    assert [r["date"].month for r in doc["recent_reviews"]] == [5, 4, 3]


def test_buckets_hold_at_most_bucket_size(db):
    lesson.load_buckets(db)
    counts = [b["count"] for b in db.sales_buckets.find().sort([("region", 1), ("first", 1)])]
    assert counts == [7, 4, 7, 7]
    assert sum(b["total"] for b in db.sales_buckets.find()) == 1725 + 1550


def test_computed_pattern(db):
    db.customers.insert_one({"_id": 4})
    lesson.place_order(db, 1, 4, [{"quantity": 2, "unit_price": 10}])
    lesson.place_order(db, 2, 4, [{"quantity": 1, "unit_price": 5}])
    assert db.customers.find_one({"_id": 4})["stats"] == {"order_count": 2, "total_spent": 25}


def test_extended_reference_rename_updates_copies(db):
    db.customers.insert_one({"_id": 3, "name": "Old", "city": "X"})
    db.orders_ext.insert_many([lesson.order_with_customer_copy(n, {"_id": 3, "name": "Old", "city": "X"}, []) for n in (1, 2)])
    assert lesson.rename_customer(db, 3, "New") == 2
    assert db.orders_ext.count_documents({"customer.name": "New"}) == 2


def test_documents_over_16_mib_are_rejected(db):
    assert lesson.try_insert_too_large(db, 1).startswith("rejected by the server")
    assert lesson.try_insert_too_large(db, 100_000).startswith("rejected by pymongo")
    assert db.big.count_documents({}) == 0


def test_validator_rejects_a_bad_document_with_details(db):
    lesson.create_validated_customers(db)
    assert lesson.insert_customer_v(db, {"_id": 1, "name": "A", "email": "a@b", "address": {"country": "UK"}}) == []
    problems = lesson.insert_customer_v(db, {"_id": 2, "name": "B", "email": "bad", "address": {}})
    assert problems == ["email: pattern (regular expression did not match)", "address.country: required"]
    with pytest.raises(WriteError) as err:
        db.customers_v.insert_one({"_id": 3})
    assert err.value.code == 121
    assert db.customers_v.count_documents({}) == 1


def test_time_series_collection(db):
    lesson.create_time_series(db)
    info = next(c for c in db.list_collections() if c["name"] == "sales_ts")
    assert info["type"] == "timeseries"
    assert db.sales_ts.count_documents({"region": "North"}) == 11
