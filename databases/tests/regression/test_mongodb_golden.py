"""Regression tests for the MongoDB lessons: each demo prints exactly its golden output, and
named tests guard the mistakes that are easiest to reintroduce.

Author: Animesh Kumar Dubey

Rewrite the golden files with ``GOLDEN_UPDATE=1`` (``make golden``) after an intended change,
then review the diff: every line is something the lesson teaches.
"""

import os

import pytest
from pymongo import MongoClient

from conftest import DATABASES_DIR, assert_golden, capture, load_lesson, require

pytestmark = pytest.mark.regression

TOPICS = ["crud", "schemadesign", "indexes", "aggregation", "windowfunctions", "transactions", "changestreams"]
LESSONS = {t: load_lesson(DATABASES_DIR / "mongodb" / t / f"{t}.py") for t in TOPICS}


def fresh_db(topic: str, seed: bool = False):
    require("mongodb")
    lesson = LESSONS[topic]
    client = MongoClient(os.environ.get("MONGODB_URL", lesson.DEFAULT_URL))
    client.drop_database(lesson.DB_NAME)
    db = client[lesson.DB_NAME]
    if seed:
        lesson.seed(db)
    return db


@pytest.mark.parametrize("topic", TOPICS)
def test_demo_output_is_unchanged(topic):
    db = fresh_db(topic)
    try:
        assert_golden(f"mongodb-{topic}", capture(LESSONS[topic].demo, db))
    finally:
        db.client.drop_database(db.name)
        db.client.close()


@pytest.mark.parametrize("topic", TOPICS)
def test_demo_is_repeatable(topic):
    """Two runs on a fresh database print the same text: nothing random or time-based leaks out."""
    outputs = []
    for _ in range(2):
        db = fresh_db(topic)
        outputs.append(capture(LESSONS[topic].demo, db))
        db.client.drop_database(db.name)
        db.client.close()
    assert outputs[0] == outputs[1]


def test_elemmatch_is_not_replaced_by_two_dot_notation_conditions():
    lesson = LESSONS["crud"]
    db = fresh_db("crud", seed=True)
    assert lesson.find_ids(db.orders, lesson.q_line_exact(4, 2)) == [7]


def test_paging_sort_keeps_its_id_tie_breaker():
    lesson = LESSONS["crud"]
    db = fresh_db("crud", seed=True)
    db.products.update_many({}, {"$set": {"price": 1}})  # every price tied
    ids = [d["_id"] for page in (1, 2, 3, 4) for d in lesson.products_page(db, page, 3)]
    assert ids == list(range(1, 11))


def test_bucket_filter_keeps_the_size_cap():
    lesson = LESSONS["schemadesign"]
    db = fresh_db("schemadesign")
    lesson.load_buckets(db)
    assert max(b["count"] for b in db.sales_buckets.find()) == lesson.BUCKET_SIZE


def test_esr_index_does_not_need_a_blocking_sort():
    lesson = LESSONS["indexes"]
    db = fresh_db("indexes", seed=True)
    db.orders.create_index(lesson.ESR_INDEX, name="esr")
    assert "SORT" not in lesson.plan(db.orders, lesson.ESR_QUERY, sort=lesson.ESR_SORT, hint="esr")


def test_customer_summary_excludes_cancelled_orders():
    lesson = LESSONS["aggregation"]
    db = fresh_db("aggregation", seed=True)
    ids = [i for row in db.orders.aggregate(lesson.customer_summary()) for i in row["order_ids"]]
    assert 4 not in ids and 15 not in ids


def test_row_number_breaks_ties_by_id():
    lesson = LESSONS["windowfunctions"]
    db = fresh_db("windowfunctions", seed=True)
    tied = [r["_id"] for r in db.orders.aggregate(lesson.rank_customers()) if r["orders"] == 2]
    assert tied == sorted(tied)


def test_failed_transfer_leaves_no_ledger_entry():
    lesson = LESSONS["transactions"]
    db = fresh_db("transactions", seed=True)
    lesson.transfer(db.client, db, 3, 1, 1)
    assert db.ledger.count_documents({}) == 0


def test_resume_does_not_replay_the_consumed_event():
    lesson = LESSONS["changestreams"]
    db = fresh_db("changestreams")
    stream = lesson.watch(db.orders, lesson.operation_filter(["insert"]))
    db.orders.insert_many([{"_id": 1}, {"_id": 2}])
    token = lesson.read_events(stream, 1)[0]["_id"]
    stream.close()
    with lesson.watch(db.orders, resume_after=token) as resumed:
        assert lesson.read_events(resumed, 1)[0]["documentKey"]["_id"] == 2
