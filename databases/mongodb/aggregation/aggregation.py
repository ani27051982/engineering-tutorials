"""The aggregation pipeline: $match, $group, $project, $unwind, $lookup, $facet, $bucket, $merge.

What this lesson teaches
    An aggregation is a list of stages; each stage takes the documents the previous one
    produced and passes new documents on, like Unix pipes. The same shop as the SQL seed
    is queried stage by stage, and README.md gives the SQL each stage corresponds to:

    $match (WHERE)            $group (GROUP BY with $sum, $avg, $push, $addToSet)
    $project/$addFields/$set (SELECT expressions)   $unwind (flatten an array: join rows)
    $lookup (LEFT JOIN, also with a sub-pipeline)   $sort/$limit (ORDER BY ... LIMIT)
    $facet (several aggregations in one pass)        $bucket (CASE ranges + GROUP BY)
    $count (COUNT(*))   $out / $merge (CREATE TABLE AS / MERGE INTO a summary)

Gotchas worth remembering
    - Put $match (and $sort+$limit) as early as possible: only the first stages can use
      indexes, and every later stage handles fewer documents.
    - $group output order is not defined. Always $sort after it.
    - $unwind drops documents whose array is empty or missing unless
      preserveNullAndEmptyArrays is true (the difference between an inner and outer join).
    - $avg of integers returns a double. Round with $round for stable output.
    - $out replaces the target collection entirely; $merge upserts into it, so it can refresh
      only the months that changed. Each of them must be recomputed complete: "replace"
      overwrites the stored month with what this run saw.
    - A pipeline stage's result document must stay under 16 MiB ($push into one big array
      can hit that); the whole pipeline may use more than 100 MB of RAM per stage only
      with allowDiskUse (default true since 6.0).

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/aggregation/aggregation.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timezone

from pymongo import MongoClient

DB_NAME = "t_mongodb_aggregation"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"

CUSTOMERS = [
    (1, "Acme Retail", "London", "UK", "2023-01-10"),
    (2, "Bharat Traders", "Mumbai", "India", "2023-02-14"),
    (3, "Cedar Books", "Manchester", "UK", "2023-03-03"),
    (4, "Delta Foods", "Pune", "India", "2023-05-21"),
    (5, "Evergreen Labs", "Berlin", "Germany", "2023-07-30"),
    (6, "Fjord Design", "Oslo", "Norway", "2023-09-12"),
    (7, "Ganga Textiles", "Kolkata", "India", "2024-01-08"),
    (8, "Harbor Tools", "Hamburg", "Germany", "2024-03-19"),
    (9, "Indigo Cafe", "Bengaluru", "India", "2024-06-01"),
    (10, "Juniper Health", "Leeds", "UK", "2024-11-25"),
]

PRODUCTS = [
    (1, "SQL Pocket Guide", "Books", 25),
    (2, "Designing Data Systems", "Books", 45),
    (3, "Mechanical Keyboard", "Electronics", 120),
    (4, "Noise Cancelling Headphones", "Electronics", 200),
    (5, "USB-C Hub", "Electronics", 40),
    (6, "Standing Desk", "Home", 350),
    (7, "Desk Lamp", "Home", 35),
    (8, "Office Chair", "Home", 250),
    (9, "Monitor Arm", "Home", 80),
    (10, "Webcam", "Electronics", 70),
]

ORDERS = [
    (1, 1, "2024-01-15", "delivered", [(1, 2, 25), (3, 1, 120)]),
    (2, 2, "2024-01-20", "delivered", [(2, 3, 45), (7, 2, 35)]),
    (3, 1, "2024-02-02", "delivered", [(4, 1, 200)]),
    (4, 3, "2024-02-11", "cancelled", [(6, 1, 350)]),
    (5, 4, "2024-03-05", "delivered", [(1, 5, 25), (5, 2, 40)]),
    (6, 2, "2024-03-18", "delivered", [(8, 2, 250), (9, 2, 80)]),
    (7, 5, "2024-04-09", "delivered", [(3, 2, 120), (4, 2, 200)]),
    (8, 6, "2024-04-22", "delivered", [(6, 1, 350), (7, 1, 35)]),
    (9, 1, "2024-05-14", "delivered", [(2, 1, 45), (5, 3, 40)]),
    (10, 7, "2024-06-03", "delivered", [(8, 1, 250)]),
    (11, 3, "2024-06-27", "delivered", [(1, 1, 25), (2, 1, 45)]),
    (12, 8, "2024-07-08", "delivered", [(9, 4, 80), (3, 1, 120)]),
    (13, 2, "2024-08-19", "delivered", [(4, 1, 180)]),
    (14, 9, "2024-09-02", "delivered", [(7, 6, 35)]),
    (15, 4, "2024-09-30", "cancelled", [(5, 1, 40)]),
    (16, 5, "2024-10-14", "delivered", [(6, 2, 350), (8, 2, 250)]),
    (17, 1, "2024-11-05", "delivered", [(3, 1, 120), (9, 1, 80)]),
    (18, 6, "2024-11-29", "delivered", [(2, 2, 45)]),
    (19, 2, "2024-12-12", "delivered", [(1, 4, 25), (4, 1, 200)]),
    (20, 7, "2025-01-06", "shipped", [(5, 2, 40)]),
    (21, 8, "2025-01-21", "shipped", [(6, 1, 330)]),
    (22, 9, "2025-02-03", "shipped", [(7, 2, 35), (1, 1, 25)]),
    (23, 1, "2025-02-17", "pending", [(4, 1, 200)]),
    (24, 3, "2025-03-01", "pending", [(2, 1, 45)]),
]


def day(iso: str) -> datetime:
    return datetime.strptime(iso, "%Y-%m-%d").replace(tzinfo=timezone.utc)


def seed(db) -> None:
    db.customers.insert_many(
        [{"_id": i, "name": n, "address": {"city": c, "country": k}, "signup_date": day(s)} for i, n, c, k, s in CUSTOMERS]
    )
    db.products.insert_many([{"_id": i, "name": n, "category": c, "price": p} for i, n, c, p in PRODUCTS])
    db.orders.insert_many(
        [
            {
                "_id": oid,
                "customer_id": cid,
                "order_date": day(d),
                "status": s,
                "items": [{"product_id": p, "quantity": q, "unit_price": u} for p, q, u in items],
            }
            for oid, cid, d, s, items in ORDERS
        ]
    )


# ---------------------------------------------------------------------------
# Reusable stages
# ---------------------------------------------------------------------------

NOT_CANCELLED = {"$match": {"status": {"$ne": "cancelled"}}}

# The order total, computed from the embedded line items: SUM(quantity * unit_price).
ORDER_TOTAL = {"$sum": {"$map": {"input": "$items", "as": "i", "in": {"$multiply": ["$$i.quantity", "$$i.unit_price"]}}}}


def with_total() -> dict:
    """$set (an alias of $addFields) keeps every field and adds total."""
    return {"$set": {"total": ORDER_TOTAL}}


# ---------------------------------------------------------------------------
# Pipelines (plain lists: build and unit test them without a server)
# ---------------------------------------------------------------------------


def count_by_status() -> list[dict]:
    """$group on a field = GROUP BY status; $sum: 1 = COUNT(*)."""
    return [{"$group": {"_id": "$status", "orders": {"$sum": 1}}}, {"$sort": {"_id": 1}}]


def order_totals(limit: int) -> list[dict]:
    """$project shapes the output: include, exclude, rename and compute fields."""
    return [
        with_total(),
        {"$project": {"_id": 0, "order_id": "$_id", "status": 1, "lines": {"$size": "$items"}, "total": 1}},
        {"$sort": {"order_id": 1}},
        {"$limit": limit},
    ]


def customer_summary() -> list[dict]:
    """Per customer: COUNT, SUM, AVG, and the arrays SQL would need STRING_AGG / ARRAY_AGG for."""
    return [
        NOT_CANCELLED,
        with_total(),
        {"$sort": {"_id": 1}},  # so $push collects order ids in order
        {
            "$group": {
                "_id": "$customer_id",
                "orders": {"$sum": 1},
                "revenue": {"$sum": "$total"},
                "avg_order": {"$avg": "$total"},
                "order_ids": {"$push": "$_id"},
                "statuses": {"$addToSet": "$status"},
            }
        },
        # $addToSet has no defined order: sort the array for stable output.
        {"$set": {"avg_order": {"$round": ["$avg_order", 2]}, "statuses": {"$sortArray": {"input": "$statuses", "sortBy": 1}}}},
        {"$sort": {"revenue": -1, "_id": 1}},
    ]


def units_per_product() -> list[dict]:
    """$unwind turns one order with 2 lines into 2 documents: the shape of order_items."""
    return [
        NOT_CANCELLED,
        {"$unwind": "$items"},
        {"$group": {"_id": "$items.product_id", "units": {"$sum": "$items.quantity"}}},
        {"$sort": {"units": -1, "_id": 1}},
    ]


def revenue_by_category() -> list[dict]:
    """$lookup joins each line to its product (foreignField is indexed: _id)."""
    return [
        NOT_CANCELLED,
        {"$unwind": "$items"},
        {"$lookup": {"from": "products", "localField": "items.product_id", "foreignField": "_id", "as": "product"}},
        {"$unwind": "$product"},  # exactly one product per line, so this just un-arrays it
        {
            "$group": {
                "_id": "$product.category",
                "revenue": {"$sum": {"$multiply": ["$items.quantity", "$items.unit_price"]}},
                "products": {"$addToSet": "$product.name"},
            }
        },
        {"$set": {"products": {"$size": "$products"}}},
        {"$sort": {"revenue": -1}},
    ]


def top_products(n: int) -> list[dict]:
    """$sort followed by $limit: the server keeps only the top n in memory (a top-k sort)."""
    return [
        NOT_CANCELLED,
        {"$unwind": "$items"},
        {"$group": {"_id": "$items.product_id", "revenue": {"$sum": {"$multiply": ["$items.quantity", "$items.unit_price"]}}}},
        {"$sort": {"revenue": -1, "_id": 1}},
        {"$limit": n},
        {"$lookup": {"from": "products", "localField": "_id", "foreignField": "_id", "as": "p"}},
        {"$project": {"_id": 0, "product": {"$first": "$p.name"}, "revenue": 1}},
    ]


def customers_with_orders_in(year: int) -> list[dict]:
    """Pipeline $lookup: a correlated sub-query. `let` exposes outer fields as $$vars and
    $expr compares them; plain match conditions after it may use indexes."""
    return [
        {"$sort": {"_id": 1}},
        {
            "$lookup": {
                "from": "orders",
                "let": {"cid": "$_id"},
                "pipeline": [
                    {"$match": {"$expr": {"$eq": ["$customer_id", "$$cid"]}}},
                    {"$match": {"order_date": {"$gte": day(f"{year}-01-01"), "$lt": day(f"{year + 1}-01-01")}, "status": "delivered"}},
                    {"$project": {"_id": 1}},
                ],
                "as": "orders",
            }
        },
        {"$project": {"_id": 0, "name": 1, "delivered": {"$size": "$orders"}}},
    ]


def customers_without_orders() -> list[dict]:
    """The anti-join: LEFT JOIN ... WHERE o.id IS NULL becomes "the joined array is empty"."""
    return [
        {"$lookup": {"from": "orders", "localField": "_id", "foreignField": "customer_id", "as": "orders"}},
        {"$match": {"orders": {"$size": 0}}},
        {"$project": {"_id": 0, "name": 1}},
    ]


def dashboard() -> list[dict]:
    """$facet runs several sub-pipelines over the same input and returns ONE document."""
    return [
        with_total(),
        {
            "$facet": {
                "by_year": [
                    {"$group": {"_id": {"$year": "$order_date"}, "orders": {"$sum": 1}}},
                    {"$sort": {"_id": 1}},
                ],
                "by_status": [{"$sortByCount": "$status"}, {"$sort": {"count": -1, "_id": 1}}],
                "largest": [{"$sort": {"total": -1, "_id": 1}}, {"$limit": 1}, {"$project": {"total": 1}}],
            }
        },
    ]


def order_size_buckets() -> list[dict]:
    """$bucket: boundaries are [lower, upper) and every value must fall in one, unless
    `default` names a catch-all bucket."""
    return [
        NOT_CANCELLED,
        with_total(),
        {"$sort": {"_id": 1}},  # so each bucket's $push lists ids in order
        {
            "$bucket": {
                "groupBy": "$total",
                "boundaries": [0, 100, 250, 500],
                "default": "500+",
                "output": {"orders": {"$sum": 1}, "ids": {"$push": "$_id"}},
            }
        },
    ]


def count_big_orders(minimum: int) -> list[dict]:
    """$count names the output field; returns NO document at all when nothing matched."""
    return [with_total(), {"$match": {"total": {"$gte": minimum}}}, {"$count": "big_orders"}]


def to_customer_summary() -> list[dict]:
    """$out writes the result to a collection, replacing it atomically."""
    return [*customer_summary(), {"$out": "customer_summary"}]


def merge_monthly_sales() -> list[dict]:
    """$merge upserts by _id (the month). Running it again gives the same totals, but "replace"
    drops fields that something else added to the month; whenMatched "merge" keeps them."""
    return [
        NOT_CANCELLED,
        with_total(),
        {"$group": {"_id": {"$dateToString": {"format": "%Y-%m", "date": "$order_date"}}, "revenue": {"$sum": "$total"}, "orders": {"$sum": 1}}},
        {"$merge": {"into": "monthly_sales", "on": "_id", "whenMatched": "replace", "whenNotMatched": "insert"}},
    ]


def merge_targets() -> list[dict]:
    """A second $merge into the same collection, adding a field only where a month exists."""
    return [
        {"$documents": [{"_id": "2024-12", "target": 500}, {"_id": "2025-01", "target": 450}, {"_id": "2030-01", "target": 1}]},
        {"$merge": {"into": "monthly_sales", "whenMatched": "merge", "whenNotMatched": "discard"}},
    ]


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def fmt(value) -> str:
    return json.dumps(value, default=lambda v: v.strftime("%Y-%m-%d") if isinstance(v, datetime) else str(v))


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    seed(db)

    def show(title, rows):
        p(f"\n== {title} ==")
        for row in rows:
            p(" ", fmt(row))

    show("$group: orders per status", db.orders.aggregate(count_by_status()))
    show("$set + $project: first 4 orders with a computed total", db.orders.aggregate(order_totals(4)))
    show("$group with $sum/$avg/$push/$addToSet: per customer (not cancelled)", db.orders.aggregate(customer_summary()))
    show("$unwind: units sold per product", db.orders.aggregate(units_per_product()))
    show("$lookup: revenue per category", db.orders.aggregate(revenue_by_category()))
    show("$sort + $limit: top 3 products by revenue", db.orders.aggregate(top_products(3)))
    show("pipeline $lookup: delivered orders in 2024 per customer", db.customers.aggregate(customers_with_orders_in(2024)))
    show("anti-join: customers with no orders", db.customers.aggregate(customers_without_orders()))
    show("$facet: three summaries in one pass", db.orders.aggregate(dashboard()))
    show("$bucket: orders by total", db.orders.aggregate(order_size_buckets()))
    show("$count: orders of 500 or more", db.orders.aggregate(count_big_orders(500)))
    show("$count when nothing matches (no document at all)", db.orders.aggregate(count_big_orders(10_000)))

    p("\n== $out and $merge ==")
    list(db.orders.aggregate(to_customer_summary()))
    p("$out customer_summary documents:", db.customer_summary.count_documents({}))
    list(db.orders.aggregate(merge_monthly_sales()))
    first = db.monthly_sales.count_documents({})
    list(db.orders.aggregate(merge_monthly_sales()))
    p("$merge monthly_sales documents:", first, "| after running it again:", db.monthly_sales.count_documents({}))
    db.aggregate(merge_targets())
    for row in db.monthly_sales.find({"_id": {"$gte": "2024-11"}}).sort("_id", 1):
        p(" ", fmt(row))


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
