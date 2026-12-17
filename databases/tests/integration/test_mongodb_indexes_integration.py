"""Integration tests for mongodb/indexes: plans change with indexes, constraints are enforced.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient
from pymongo.errors import DuplicateKeyError, OperationFailure

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "indexes" / "indexes.py")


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


def test_index_turns_collscan_into_ixscan(db):
    assert lesson.plan(db.orders, {"customer_id": 1}) == "COLLSCAN"
    db.orders.create_index("customer_id")
    assert lesson.plan(db.orders, {"customer_id": 1}).endswith("IXSCAN")


def test_esr_avoids_a_blocking_sort(db):
    db.orders.create_index(lesson.ESR_INDEX, name="esr")
    db.orders.create_index(lesson.ERS_INDEX, name="ers")
    assert "SORT" not in lesson.plan(db.orders, lesson.ESR_QUERY, sort=lesson.ESR_SORT, hint="esr")
    assert "SORT" in lesson.plan(db.orders, lesson.ESR_QUERY, sort=lesson.ESR_SORT, hint="ers")


def test_covered_query_skips_fetch(db):
    db.orders.create_index(lesson.ESR_INDEX, name="esr")
    stages = lesson.plan(db.orders, {"status": "pending"}, {"_id": 0, "status": 1, "order_date": 1}, hint="esr")
    assert stages == "PROJECTION_COVERED > IXSCAN"


def test_multikey_index(db):
    db.orders.create_index("items.product_id")
    scan = lesson.find_ixscan(db.orders.find({"items.product_id": 4}).explain())
    assert scan["isMultiKey"] is True


def test_text_search_ranks_name_matches_first(db):
    db.products.create_index(lesson.TEXT_INDEX, weights=lesson.TEXT_WEIGHTS)
    results = lesson.text_search(db, "desk")
    assert [name for name, _ in results[:2]] == ["Standing Desk", "Desk Lamp"]
    assert results[0][1] > results[2][1]
    with pytest.raises(OperationFailure):  # only one text index per collection
        db.products.create_index([("category", "text")])


def test_ttl_index_spec(db):
    db.sessions.create_index("last_seen", expireAfterSeconds=60)
    assert lesson.ttl_spec(db, "sessions", "last_seen_1") == {"key": {"last_seen": 1}, "expireAfterSeconds": 60}


def test_unique_and_partial(db):
    db.customers.insert_many([{"_id": 1}, {"_id": 2}])
    with pytest.raises(DuplicateKeyError):
        db.customers.create_index("card", unique=True)
    db.customers.create_index("card", unique=True, partialFilterExpression={"card": {"$exists": True}})
    db.customers.insert_one({"_id": 3, "card": "A"})
    with pytest.raises(DuplicateKeyError):
        db.customers.insert_one({"_id": 4, "card": "A"})


def test_hidden_index_is_ignored_then_back(db):
    db.orders.create_index("customer_id")
    lesson.set_hidden(db, "orders", "customer_id_1", True)
    assert lesson.plan(db.orders, {"customer_id": 1}) == "COLLSCAN"
    assert db.orders.index_information()["customer_id_1"]["hidden"] is True
    lesson.set_hidden(db, "orders", "customer_id_1", False)
    assert lesson.plan(db.orders, {"customer_id": 1}) == "FETCH > IXSCAN"
