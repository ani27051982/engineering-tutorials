"""Unit tests for mongodb/crud: the sample data and the filter builders, no server needed.

Author: Animesh Kumar Dubey
"""

from datetime import datetime, timezone

import pytest
from pymongo import DeleteOne, InsertOne, ReplaceOne, UpdateOne

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "crud" / "crud.py")


def test_sample_data_mirrors_the_sql_seed():
    assert len(lesson.customer_docs()) == 10
    assert len(lesson.product_docs()) == 10
    orders = lesson.order_docs()
    assert len(orders) == 24
    # 37 rows in the SQL order_items table become 37 embedded line items
    assert sum(len(o["items"]) for o in orders) == 37


def test_customer_address_is_embedded_and_phone_is_absent_not_null():
    docs = {d["_id"]: d for d in lesson.customer_docs()}
    assert docs[1]["address"] == {"city": "London", "country": "UK"}
    assert "phone" in docs[1]
    assert "phone" not in docs[3]


def test_dates_are_utc_datetimes():
    assert lesson.day("2024-01-15") == datetime(2024, 1, 15, tzinfo=timezone.utc)


def test_filters_use_the_documented_operators():
    assert lesson.q_country("UK") == {"address.country": {"$eq": "UK"}}
    assert lesson.q_price_above(100) == {"price": {"$gt": 100}}
    assert lesson.q_status_in(("a", "b")) == {"status": {"$in": ["a", "b"]}}
    assert lesson.q_has("phone", False) == {"phone": {"$exists": False}}
    assert lesson.q_name_matches("^A") == {"name": {"$regex": "^A"}}
    assert lesson.q_name_matches("a", ignore_case=True) == {"name": {"$regex": "a", "$options": "i"}}
    combined = lesson.q_cheap_or_bestseller_electronics(50)
    assert combined["$and"][0] == {"category": "Electronics"}
    assert "$or" in combined["$and"][1]


def test_elemmatch_wraps_both_conditions_in_one_element():
    exact = lesson.q_line_exact(4, 2)
    assert exact == {"items": {"$elemMatch": {"product_id": 4, "quantity": {"$gte": 2}}}}
    loose = lesson.q_line_loose(4, 2)
    assert set(loose) == {"items.product_id", "items.quantity"}


def test_bulk_requests_mix_every_kind_of_write():
    kinds = [type(r) for r in lesson.bulk_requests()]
    assert kinds == [InsertOne, UpdateOne, ReplaceOne, DeleteOne]


def test_fmt_prints_dates_without_time():
    assert lesson.fmt({"d": lesson.day("2025-03-01")}) == '{"d": "2025-03-01"}'
