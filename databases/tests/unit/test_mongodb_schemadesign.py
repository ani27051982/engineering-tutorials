"""Unit tests for mongodb/schemadesign: update documents, pattern helpers, validation errors.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "schemadesign" / "schemadesign.py")

# The errInfo MongoDB 8.0 returned for an invalid insert into customers_v.
ERR_INFO = {
    "failingDocumentId": 2,
    "details": {
        "operatorName": "$jsonSchema",
        "schemaRulesNotSatisfied": [
            {
                "operatorName": "properties",
                "propertiesNotSatisfied": [
                    {"propertyName": "name", "details": [{"operatorName": "minLength", "reason": "specified string length was not satisfied"}]},
                    {"propertyName": "address", "details": [{"operatorName": "required", "missingProperties": ["country"]}]},
                ],
            },
            {"operatorName": "required", "missingProperties": ["email"]},
        ],
    },
}


def test_validation_problems_flattens_err_info():
    assert lesson.validation_problems(ERR_INFO) == [
        "name: minLength (specified string length was not satisfied)",
        "address.country: required",
        "email: required",
    ]


def test_subset_push_keeps_newest_and_counts():
    update = lesson.subset_push({"date": 1})
    push = update["$push"]["recent_reviews"]
    assert push["$each"] == [{"date": 1}]
    assert push["$sort"] == {"date": -1}
    assert push["$slice"] == lesson.SUBSET_SIZE
    assert update["$inc"] == {"review_count": 1}


def test_bucket_update_targets_the_open_bucket():
    flt, upd = lesson.bucket_update("North", lesson.day("2025-01-01"), 120)
    assert flt == {"region": "North", "count": {"$lt": lesson.BUCKET_SIZE}}
    assert upd["$inc"] == {"count": 1, "total": 120}
    assert set(upd) == {"$push", "$inc", "$min", "$max"}


def test_order_total_and_extended_reference():
    items = [{"quantity": 5, "unit_price": 25}, {"quantity": 2, "unit_price": 40}]
    assert lesson.order_total(items) == 205
    order = lesson.order_with_customer_copy(4, {"_id": 3, "name": "Cedar Books", "city": "Manchester", "phone": "x"}, [])
    assert order["customer"] == {"_id": 3, "name": "Cedar Books", "city": "Manchester"}


def test_bson_size_counts_encoded_bytes():
    assert lesson.bson_size({}) == 5  # int32 length + terminating zero
    assert lesson.bson_size({"a": 1}) == 12
    assert lesson.MAX_BSON_SIZE == 16 * 1024 * 1024


def test_schema_requires_the_core_fields():
    schema = lesson.CUSTOMER_SCHEMA["$jsonSchema"]
    assert schema["required"] == ["name", "email", "address"]
    assert schema["properties"]["tier"]["enum"] == ["bronze", "silver", "gold"]
