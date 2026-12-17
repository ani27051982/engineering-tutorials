"""Integration tests for mongodb/crud against the real server: queries, updates, bulk writes.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient
from pymongo.errors import DuplicateKeyError, OperationFailure

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "crud" / "crud.py")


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


def test_seed_counts(db):
    assert db.orders.count_documents({}) == 24
    assert db.customers.count_documents({}) == 10


def test_query_operators(db):
    assert lesson.find_ids(db.products, lesson.q_price_above(100)) == [3, 4, 6, 8]
    assert lesson.find_ids(db.customers, lesson.q_country("India")) == [2, 4, 7, 9]
    assert lesson.find_ids(db.customers, lesson.q_has("phone")) == [1, 2, 5]
    assert lesson.find_ids(db.products, lesson.q_tags_all(["ergonomic", "adjustable"])) == [6, 9]


def test_elemmatch_differs_from_dot_notation(db):
    assert lesson.find_ids(db.orders, lesson.q_line_loose(4, 2)) == [7, 19]
    assert lesson.find_ids(db.orders, lesson.q_line_exact(4, 2)) == [7]


def test_projection_cannot_mix_inclusion_and_exclusion(db):
    with pytest.raises(OperationFailure):
        db.customers.find_one({}, {"name": 1, "signup_date": 0})


def test_paging_does_not_repeat_rows(db):
    pages = [d["_id"] for page in (1, 2, 3, 4) for d in lesson.products_page(db, page, 3)]
    assert len(pages) == len(set(pages)) == 10


def test_modified_count_is_zero_for_the_same_value(db):
    assert lesson.set_phone(db, 3, "1").modified_count == 1
    assert lesson.set_phone(db, 3, "1").modified_count == 0


def test_add_to_set_versus_push(db):
    assert lesson.add_tag(db, 7, "led").modified_count == 0  # already there
    lesson.add_tag(db, 7, "led", unique=False)
    assert db.products.find_one({"_id": 7})["tags"] == ["led", "led"]
    lesson.remove_tag(db, 7, "led")
    assert db.products.find_one({"_id": 7})["tags"] == []


def test_upsert_inserts_then_updates(db):
    first = lesson.upsert_customer(db, 50, "New", "Delhi", "India")
    assert first.upserted_id == 50
    second = lesson.upsert_customer(db, 50, "Renamed", "Delhi", "India")
    assert second.upserted_id is None and second.matched_count == 1
    doc = db.customers.find_one({"_id": 50})
    # pymongo returns naive datetimes (in UTC) unless the client is created with tz_aware=True
    assert doc["name"] == "Renamed" and doc["signup_date"] == lesson.day("2025-01-01").replace(tzinfo=None)


def test_counter_is_atomic_and_sequential(db):
    assert [lesson.next_sequence(db, "x") for _ in range(3)] == [1, 2, 3]
    assert lesson.next_sequence(db, "x", before=True) == 3
    assert db.counters.find_one({"_id": "x"})["value"] == 4


def test_bulk_write_ordered_and_unordered(db):
    assert lesson.bulk_counts(db.products.bulk_write(lesson.bulk_requests())) == {
        "inserted": 1, "matched": 2, "modified": 2, "deleted": 1, "upserted": 0,
    }
    assert lesson.bulk_with_duplicate(db, ordered=True) == {"nInserted": 1, "errors": [(1, 11000)]}
    db.bulk_demo.drop()
    assert lesson.bulk_with_duplicate(db, ordered=False) == {"nInserted": 2, "errors": [(1, 11000)]}


def test_duplicate_id_is_rejected(db):
    with pytest.raises(DuplicateKeyError):
        db.customers.insert_one({"_id": 1})


def test_unacknowledged_write_has_no_counts(db):
    assert lesson.unacknowledged_update(db) == "acknowledged=False, counts unavailable"
