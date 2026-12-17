"""Window functions in MongoDB: $setWindowFields with ranks, running totals, LAG/LEAD, moving averages.

What this lesson teaches
    $setWindowFields (MongoDB 5.0+) is the aggregation stage behind SQL's OVER (...): it adds
    fields computed over a window of neighbouring documents without collapsing them the way
    $group does. The mapping is direct:

        SQL                                  MongoDB $setWindowFields
        PARTITION BY region                  partitionBy: "$region"
        ORDER BY sale_date                   sortBy: {sale_date: 1}
        ROWS BETWEEN 2 PRECEDING AND CURRENT window: {documents: [-2, 0]}
        RANGE BETWEEN INTERVAL '2' DAY ...   window: {range: [-2, 0], unit: "day"}
        RANK() / DENSE_RANK() / ROW_NUMBER() $rank / $denseRank / $documentNumber
        LAG(x) / LEAD(x)                     $shift: {output: "$x", by: -1 / 1}

    The data is the shop's orders and the two regions' daily sales from the SQL seed
    (North has no sales on 4, 5 and 9 January), so every result can be compared with the
    SQL lessons in ../../sql (ranking: ../../sql/ranking).

Gotchas worth remembering
    - $rank, $denseRank and $documentNumber accept exactly ONE sortBy field. For a
      ROW_NUMBER with a tie-breaker, sort by a single composite key (see row_number()).
    - documents windows count rows, range windows look at VALUES: with a missing day the
      "last 3 rows" and "last 3 days" differ. Range windows need a numeric or date sortBy.
    - Without a window, accumulators like $sum cover the whole partition (like OVER
      (PARTITION BY ...) without ORDER BY), not a running total.
    - Filtering on a window result is just a $match after the stage (SQL needs a CTE).

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/windowfunctions/windowfunctions.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timezone

from pymongo import MongoClient

DB_NAME = "t_mongodb_windowfunctions"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"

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

CUSTOMER_NAMES = {
    1: "Acme Retail", 2: "Bharat Traders", 3: "Cedar Books", 4: "Delta Foods", 5: "Evergreen Labs",
    6: "Fjord Design", 7: "Ganga Textiles", 8: "Harbor Tools", 9: "Indigo Cafe", 10: "Juniper Health",
}

# North skips 4, 5 and 9 January (gaps); South has every day. Same as the SQL seed.
NORTH = {1: 120, 2: 135, 3: 110, 6: 150, 7: 160, 8: 140, 10: 175, 11: 180, 12: 165, 13: 190, 14: 200}
SOUTH = {1: 90, 2: 95, 3: 100, 4: 80, 5: 85, 6: 110, 7: 105, 8: 120, 9: 115, 10: 125, 11: 130, 12: 120, 13: 135, 14: 140}


def day(iso: str) -> datetime:
    return datetime.strptime(iso, "%Y-%m-%d").replace(tzinfo=timezone.utc)


def seed(db) -> None:
    db.customers.insert_many([{"_id": i, "name": n} for i, n in CUSTOMER_NAMES.items()])
    db.orders.insert_many(
        [
            {
                "_id": oid,
                "customer_id": cid,
                "order_date": day(d),
                "status": s,
                "items": [{"product_id": p, "quantity": q, "unit_price": u} for p, q, u in items],
                "total": sum(q * u for _, q, u in items),
            }
            for oid, cid, d, s, items in ORDERS
        ]
    )
    db.daily_sales.insert_many(
        [{"region": r, "sale_date": day(f"2025-01-{d:02d}"), "amount": a} for r, days in (("North", NORTH), ("South", SOUTH)) for d, a in days.items()]
    )


# ---------------------------------------------------------------------------
# Pipelines
# ---------------------------------------------------------------------------

ORDERS_PER_CUSTOMER = [
    {"$match": {"status": {"$ne": "cancelled"}}},
    {"$group": {"_id": "$customer_id", "orders": {"$sum": 1}}},
]


def rank_customers() -> list[dict]:
    """RANK and DENSE_RANK over the order count. Ties (six customers with 2 orders) share a
    rank; $rank then skips numbers, $denseRank does not."""
    return [
        *ORDERS_PER_CUSTOMER,
        {"$setWindowFields": {"sortBy": {"orders": -1}, "output": {"rank": {"$rank": {}}, "dense_rank": {"$denseRank": {}}}}},
        *row_number(),
        {"$sort": {"row_number": 1}},
    ]


def row_number() -> list[dict]:
    """ROW_NUMBER() OVER (ORDER BY orders DESC, _id). $documentNumber takes one sortBy field,
    so build one composite key: documents compare field by field, and the negated _id makes
    a descending sort on it put the smaller _id first."""
    return [
        {"$set": {"_sort_key": {"orders": "$orders", "neg_id": {"$multiply": ["$_id", -1]}}}},
        {"$setWindowFields": {"sortBy": {"_sort_key": -1}, "output": {"row_number": {"$documentNumber": {}}}}},
        {"$unset": "_sort_key"},
    ]


def biggest_order_per_customer() -> list[dict]:
    """Top 1 per group: rank inside each partition, then a plain $match on the rank."""
    return [
        {"$match": {"status": {"$ne": "cancelled"}}},
        {"$setWindowFields": {"partitionBy": "$customer_id", "sortBy": {"total": -1}, "output": {"rank": {"$rank": {}}}}},
        {"$match": {"rank": 1}},
        {"$project": {"_id": 0, "customer_id": 1, "order_id": "$_id", "total": 1}},
        {"$sort": {"customer_id": 1, "order_id": 1}},
    ]


def top_orders_with_topn(n: int) -> list[dict]:
    """The same question with $topN in $group (5.2+): no window needed when only the top
    rows are wanted, and sortBy may have several fields here."""
    return [
        {"$match": {"status": {"$ne": "cancelled"}}},
        {"$group": {"_id": "$customer_id", "top": {"$topN": {"n": n, "sortBy": {"total": -1, "_id": 1}, "output": "$_id"}}}},
        {"$sort": {"_id": 1}},
    ]


def running_total(customer_ids: list[int]) -> list[dict]:
    """SUM(total) OVER (PARTITION BY customer_id ORDER BY order_date ROWS UNBOUNDED PRECEDING),
    plus the partition's grand total (no window: the whole partition) and a share of it."""
    return [
        {"$match": {"status": {"$ne": "cancelled"}, "customer_id": {"$in": customer_ids}}},
        {
            "$setWindowFields": {
                "partitionBy": "$customer_id",
                "sortBy": {"order_date": 1},
                "output": {
                    "running": {"$sum": "$total", "window": {"documents": ["unbounded", "current"]}},
                    "customer_total": {"$sum": "$total"},
                    "nth": {"$documentNumber": {}},
                },
            }
        },
        {"$set": {"pct_of_customer": {"$round": [{"$multiply": [{"$divide": ["$total", "$customer_total"]}, 100]}, 1]}}},
        {"$project": {"_id": 0, "customer_id": 1, "nth": 1, "order_id": "$_id", "total": 1, "running": 1, "pct_of_customer": 1}},
        {"$sort": {"customer_id": 1, "nth": 1}},
    ]


def three_day_sums(region: str) -> list[dict]:
    """The same 3-wide window counted in rows and in days. North has no 4 and 5 January:
    on the 6th the documents window reaches back to the 2nd, the range window only to the 4th."""
    return [
        {"$match": {"region": region}},
        {
            "$setWindowFields": {
                "partitionBy": "$region",
                "sortBy": {"sale_date": 1},
                "output": {
                    "last_3_rows": {"$sum": "$amount", "window": {"documents": [-2, 0]}},
                    "last_3_days": {"$sum": "$amount", "window": {"range": [-2, 0], "unit": "day"}},
                },
            }
        },
        {"$project": {"_id": 0, "day": {"$dayOfMonth": "$sale_date"}, "amount": 1, "last_3_rows": 1, "last_3_days": 1}},
        {"$sort": {"day": 1}},
    ]


def lag_lead_moving_avg(region: str) -> list[dict]:
    """$shift is LAG (by: -1) and LEAD (by: 1); `default` replaces the missing neighbour
    (NULL in SQL). The moving average is $avg over a documents window, rounded afterwards
    because window outputs must be window operators."""
    return [
        {"$match": {"region": region}},
        {
            "$setWindowFields": {
                "partitionBy": "$region",
                "sortBy": {"sale_date": 1},
                "output": {
                    "prev": {"$shift": {"output": "$amount", "by": -1, "default": None}},
                    "next": {"$shift": {"output": "$amount", "by": 1, "default": None}},
                    "moving_avg_3": {"$avg": "$amount", "window": {"documents": [-2, 0]}},
                    "centered_avg_3": {"$avg": "$amount", "window": {"documents": [-1, 1]}},
                },
            }
        },
        {
            "$set": {
                "change": {"$cond": [{"$eq": ["$prev", None]}, None, {"$subtract": ["$amount", "$prev"]}]},
                "moving_avg_3": {"$round": ["$moving_avg_3", 2]},
                "centered_avg_3": {"$round": ["$centered_avg_3", 2]},
            }
        },
        {"$project": {"_id": 0, "day": {"$dayOfMonth": "$sale_date"}, "amount": 1, "prev": 1, "next": 1, "change": 1, "moving_avg_3": 1, "centered_avg_3": 1}},
        {"$sort": {"day": 1}},
    ]


def region_ranks_per_day() -> list[dict]:
    """partitionBy a computed key: rank the two regions inside each day."""
    return [
        {"$setWindowFields": {"partitionBy": "$sale_date", "sortBy": {"amount": -1}, "output": {"rank": {"$rank": {}}}}},
        {"$match": {"rank": 1}},
        {"$group": {"_id": "$region", "days_won": {"$sum": 1}}},
        {"$sort": {"_id": 1}},
    ]


def fill_gaps(region: str) -> list[dict]:
    """$densify (5.1+) inserts the missing days; $fill (5.3+) carries the last value forward
    (locf). SQL needs a calendar table and a LAG ... IGNORE NULLS trick for this."""
    return [
        {"$match": {"region": region}},
        {"$densify": {"field": "sale_date", "partitionByFields": ["region"], "range": {"step": 1, "unit": "day", "bounds": "partition"}}},
        {"$fill": {"partitionByFields": ["region"], "sortBy": {"sale_date": 1}, "output": {"amount": {"method": "locf"}}}},
        {"$set": {"filled": {"$not": [{"$ifNull": ["$_id", False]}]}}},
        {"$project": {"_id": 0, "day": {"$dayOfMonth": "$sale_date"}, "amount": 1, "filled": 1}},
        {"$sort": {"day": 1}},
    ]


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    seed(db)

    def show(title, rows):
        p(f"\n== {title} ==")
        for row in rows:
            p(" ", json.dumps(row))

    show("$rank / $denseRank / $documentNumber: customers by orders", db.orders.aggregate(rank_customers()))
    show("partitionBy + $match rank 1: biggest order per customer", db.orders.aggregate(biggest_order_per_customer()))
    show("$topN in $group: two biggest orders per customer", db.orders.aggregate(top_orders_with_topn(2)))
    show("running total per customer (customers 1 and 2)", db.orders.aggregate(running_total([1, 2])))
    show("documents vs range window: 3-row and 3-day sums, North", db.daily_sales.aggregate(three_day_sums("North")))
    show("$shift (LAG/LEAD) and moving averages, North", db.daily_sales.aggregate(lag_lead_moving_avg("North")))
    show("rank regions within each day: days each region sold most", db.daily_sales.aggregate(region_ranks_per_day()))
    show("$densify + $fill: North with the missing days carried forward", db.daily_sales.aggregate(fill_gaps("North")))


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
