"""Integration tests for mongodb/changestreams: events, filters, resuming, pre-images, similarity.

Author: Animesh Kumar Dubey
"""

import os

import pytest
from pymongo import MongoClient
from pymongo.errors import OperationFailure

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "mongodb" / "changestreams" / "changestreams.py")


@pytest.fixture
def db():
    require("mongodb")
    client = MongoClient(os.environ.get("MONGODB_URL", lesson.DEFAULT_URL))
    client.drop_database(lesson.DB_NAME)
    database = client[lesson.DB_NAME]
    database.create_collection("orders")
    yield database
    client.drop_database(lesson.DB_NAME)
    client.close()


def test_filter_drops_unwanted_operations(db):
    with lesson.watch(db.orders, lesson.operation_filter(["delete"])) as stream:
        db.orders.insert_one({"_id": 1})
        db.orders.update_one({"_id": 1}, {"$set": {"a": 1}})
        db.orders.delete_one({"_id": 1})
        events = lesson.read_events(stream, 1)
    assert events[0]["operationType"] == "delete"


def test_update_lookup_returns_current_document(db):
    with lesson.watch(db.orders, lesson.operation_filter(["update"]), full_document="updateLookup") as stream:
        db.orders.insert_one({"_id": 1, "n": 0})
        db.orders.update_one({"_id": 1}, {"$inc": {"n": 1}})
        db.orders.update_one({"_id": 1}, {"$inc": {"n": 1}})
        first, second = lesson.read_events(stream, 2)
    # both lookups ran after both updates, so both see n == 2: the lookup is "now", not "then"
    assert first["fullDocument"]["n"] == 2 and second["fullDocument"]["n"] == 2
    assert first["updateDescription"]["updatedFields"] == {"n": 1}


def test_resume_after_continues_with_the_next_event(db):
    stream = lesson.watch(db.orders, lesson.operation_filter(["insert"]))
    db.orders.insert_many([{"_id": 1}, {"_id": 2}])
    token = lesson.read_events(stream, 1)[0]["_id"]
    stream.close()
    db.orders.insert_one({"_id": 3})
    with lesson.watch(db.orders, resume_after=token) as resumed:
        assert [e["documentKey"]["_id"] for e in lesson.read_events(resumed, 2)] == [2, 3]


def test_pre_images(db):
    lesson.enable_pre_images(db, "orders")
    db.orders.insert_one({"_id": 1, "v": "old"})
    with lesson.watch(db.orders, full_document_before_change="required") as stream:
        db.orders.update_one({"_id": 1}, {"$set": {"v": "new"}})
        event = lesson.read_events(stream, 1)[0]
    assert event["fullDocumentBeforeChange"] == {"_id": 1, "v": "old"}


def test_read_events_times_out_when_nothing_happens(db):
    with lesson.watch(db.orders) as stream:
        with pytest.raises(TimeoutError):
            lesson.read_events(stream, 1, timeout=0.5)


def test_pipeline_cosine_matches_python(db):
    db.products.insert_many([{"_id": i, "name": n, "category": c, "embedding": e} for i, n, c, e in lesson.EMBEDDED_PRODUCTS])
    query = [0.0, 0.3, 0.9, 0.2]
    rows = list(db.products.aggregate(lesson.similar_products(query, 10)))
    expected = sorted(((round(lesson.cosine(e, query), 4), n) for _, n, _, e in lesson.EMBEDDED_PRODUCTS), key=lambda t: -t[0])
    assert [(r["score"], r["name"]) for r in rows][:3] == expected[:3]
    assert rows[0]["name"] == "Standing Desk"


def test_vector_search_stage_needs_a_search_server(db):
    # A plain mongod has no mongot: the stage is rejected. On Atlas it would run.
    with pytest.raises(OperationFailure) as err:
        list(db.products.aggregate([lesson.vector_search_stage([0.1, 0.2, 0.3, 0.4], 3)]))
    assert err.value.details.get("codeName") == "SearchNotEnabled"
