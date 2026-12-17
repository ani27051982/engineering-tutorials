"""Unit tests for mongodb/aggregation: the pipelines are well-formed lists of stages.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "aggregation" / "aggregation.py")


def stage_names(pipeline):
    return [next(iter(stage)) for stage in pipeline]


def test_every_stage_has_one_operator():
    for builder in (lesson.count_by_status, lesson.customer_summary, lesson.units_per_product, lesson.revenue_by_category,
                    lesson.dashboard, lesson.order_size_buckets, lesson.customers_without_orders, lesson.merge_monthly_sales):
        for stage in builder():
            assert len(stage) == 1 and next(iter(stage)).startswith("$"), stage


def test_match_comes_first_so_indexes_can_be_used():
    for builder in (lesson.customer_summary, lesson.units_per_product, lesson.revenue_by_category, lesson.order_size_buckets):
        assert stage_names(builder())[0] == "$match"


def test_group_is_always_followed_by_a_sort_eventually():
    names = stage_names(lesson.customer_summary())
    assert "$sort" in names[names.index("$group") + 1 :]


def test_output_stages_are_last():
    assert stage_names(lesson.to_customer_summary())[-1] == "$out"
    assert stage_names(lesson.merge_monthly_sales())[-1] == "$merge"
    merge = lesson.merge_monthly_sales()[-1]["$merge"]
    assert merge["whenMatched"] == "replace" and merge["on"] == "_id"


def test_pipeline_lookup_uses_let_and_expr():
    lookup = lesson.customers_with_orders_in(2024)[1]["$lookup"]
    assert lookup["let"] == {"cid": "$_id"}
    assert lookup["pipeline"][0] == {"$match": {"$expr": {"$eq": ["$customer_id", "$$cid"]}}}


def test_bucket_has_a_default_for_large_values():
    bucket = lesson.order_size_buckets()[-1]["$bucket"]
    assert bucket["boundaries"] == sorted(bucket["boundaries"])
    assert bucket["default"] == "500+"


def test_count_and_limit():
    assert lesson.count_big_orders(500)[-1] == {"$count": "big_orders"}
    assert lesson.top_products(3)[4] == {"$limit": 3}
