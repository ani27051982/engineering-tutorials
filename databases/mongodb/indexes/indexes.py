"""Indexes in MongoDB: single field, compound (ESR), multikey, text, TTL, unique, partial, hidden.

What this lesson teaches
    An index is a sorted B-tree of field values pointing at documents. Without one, every
    query is a COLLSCAN (read every document). This file creates each kind of index on a
    small shop and uses explain() to show the plan change from COLLSCAN to IXSCAN. Only the
    stage names are printed (FETCH > IXSCAN), because timings and key counts are noise.

    - single field and the default _id index
    - compound indexes and the ESR rule: Equality fields first, then the Sort field, then
      Range fields, so the index both filters and delivers the order (no blocking SORT)
    - covered queries (PROJECTION_COVERED: answered from the index alone, no FETCH)
    - multikey indexes on arrays, and the "parallel arrays" limit of compound multikey
    - text indexes with $text, weights and textScore
    - TTL indexes (expireAfterSeconds) and how often they actually delete
    - unique indexes (also case-insensitive with a collation) and partial indexes
    - hidden indexes: switch an index off for the planner without dropping it

Gotchas worth remembering
    - Every index slows down writes and uses RAM. Index the queries you run, not the fields.
    - A sort that cannot use an index is done in memory and fails past 100 MB unless
      allowDiskUse is on (it is on by default for find and aggregate since 6.0).
    - A partial index is used only when the query's filter implies the partial filter.
    - A unique index treats a missing field as null: two documents without the field
      collide. Use a partial index (or sparse) to make "unique if present".
    - The TTL monitor runs every 60 seconds, so expired documents can live up to a minute
      longer (more under load). Never rely on TTL for exact timing.

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/indexes/indexes.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timezone

from pymongo import ASCENDING, DESCENDING, TEXT, MongoClient
from pymongo.errors import DuplicateKeyError, WriteError

DB_NAME = "t_mongodb_indexes"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"

PRODUCTS = [
    (1, "SQL Pocket Guide", "Books", 25, ["paperback", "bestseller"], "A pocket reference for SQL queries and joins"),
    (2, "Designing Data Systems", "Books", 45, ["hardcover", "bestseller"], "Replication, partitioning and transactions explained"),
    (3, "Mechanical Keyboard", "Electronics", 120, ["wired", "rgb"], "Tactile keys for long coding sessions at your desk"),
    (4, "Noise Cancelling Headphones", "Electronics", 200, ["wireless", "bestseller"], "Quiet focus for open offices"),
    (5, "USB-C Hub", "Electronics", 40, ["usb-c"], "Seven ports for a laptop desk setup"),
    (6, "Standing Desk", "Home", 350, ["adjustable", "ergonomic"], "Electric standing desk with memory presets"),
    (7, "Desk Lamp", "Home", 35, ["led"], "Warm LED desk lamp with a dimmer"),
    (8, "Office Chair", "Home", 250, ["ergonomic", "bestseller"], "Ergonomic chair with lumbar support"),
    (9, "Monitor Arm", "Home", 80, ["ergonomic", "adjustable"], "Clamp arm that frees desk space"),
    (10, "Webcam", "Electronics", 70, ["usb-c", "hd"], "HD camera for video calls"),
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
    db.products.insert_many(
        [{"_id": i, "name": n, "category": c, "price": p, "tags": t, "description": d} for i, n, c, p, t, d in PRODUCTS]
    )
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


# ---------------------------------------------------------------------------
# Reading explain()
# ---------------------------------------------------------------------------


def plan_stages(explain: dict) -> str:
    """The winning plan as "OUTER > ... > INNER" stage names. Handles the classic plan shape and
    the slot-based engine's, where the tree sits under winningPlan.queryPlan."""
    node = explain["queryPlanner"]["winningPlan"]
    node = node.get("queryPlan", node)
    names = []
    while node:
        names.append(node["stage"])
        if "inputStage" in node:
            node = node["inputStage"]
        elif node.get("inputStages"):
            node = node["inputStages"][0]
        else:
            node = None
    return " > ".join(names)


def find_ixscan(explain: dict) -> dict | None:
    """The first IXSCAN node of the winning plan (to read isMultiKey, indexName...)."""
    node = explain["queryPlanner"]["winningPlan"]
    node = node.get("queryPlan", node)
    stack = [node]
    while stack:
        n = stack.pop()
        if n.get("stage") == "IXSCAN":
            return n
        stack.extend(n.get("inputStages", []))
        if "inputStage" in n:
            stack.append(n["inputStage"])
    return None


def plan(collection, query: dict, projection=None, sort=None, hint=None) -> str:
    cursor = collection.find(query, projection)
    if sort:
        cursor = cursor.sort(sort)
    if hint:
        cursor = cursor.hint(hint)
    return plan_stages(cursor.explain())


# ---------------------------------------------------------------------------
# Index definitions (plain data, so they can be unit tested)
# ---------------------------------------------------------------------------

# Query: delivered orders over 200, newest first.
ESR_QUERY = {"status": "delivered", "total": {"$gte": 200}}
ESR_SORT = [("order_date", DESCENDING)]
ESR_INDEX = [("status", ASCENDING), ("order_date", DESCENDING), ("total", ASCENDING)]  # Equality, Sort, Range
ERS_INDEX = [("status", ASCENDING), ("total", ASCENDING), ("order_date", DESCENDING)]  # Range before Sort: needs a SORT

TEXT_INDEX = [("name", TEXT), ("description", TEXT)]
TEXT_WEIGHTS = {"name": 10, "description": 1}


def esr_order(equality: list[str], sort: list[str], range_: list[str]) -> list[str]:
    """The ESR rule as a function: the key order for a compound index."""
    seen, keys = set(), []
    for field in [*equality, *sort, *range_]:
        if field not in seen:
            seen.add(field)
            keys.append(field)
    return keys


def text_search(db, words: str, limit: int = 5) -> list[tuple]:
    """$text with the relevance score. The score depends on the weights and how often the
    words occur; sort by it, with _id as a tie-breaker."""
    cursor = (
        db.products.find({"$text": {"$search": words}}, {"name": 1, "score": {"$meta": "textScore"}})
        .sort([("score", {"$meta": "textScore"}), ("_id", 1)])
        .limit(limit)
    )
    return [(d["name"], round(d["score"], 2)) for d in cursor]


def ttl_spec(db, collection: str, name: str) -> dict:
    info = db[collection].index_information()[name]
    return {"key": dict(info["key"]), "expireAfterSeconds": info["expireAfterSeconds"]}


def set_hidden(db, collection: str, index_name: str, hidden: bool) -> None:
    """collMod hides or unhides an index. A hidden index is still maintained on every write
    (and still enforces unique), so unhiding is instant: no rebuild."""
    db.command("collMod", collection, index={"name": index_name, "hidden": hidden})


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    seed(db)

    p("== single field ==")
    p("customer_id, no index:      ", plan(db.orders, {"customer_id": 2}))
    db.orders.create_index("customer_id")
    p("customer_id, with index:    ", plan(db.orders, {"customer_id": 2}))
    p("_id is always indexed:      ", plan(db.orders, {"_id": 7}))
    p("a range also uses the index:", plan(db.orders, {"customer_id": {"$in": [1, 2]}}))

    p("\n== compound index and the ESR rule ==")
    p("key order for equality status, sort order_date, range total:", esr_order(["status"], ["order_date"], ["total"]))
    db.orders.create_index(ESR_INDEX, name="esr")
    db.orders.create_index(ERS_INDEX, name="ers")
    p("ESR index {status, order_date, total}:", plan(db.orders, ESR_QUERY, sort=ESR_SORT, hint="esr"))
    p("ERS index {status, total, order_date}:", plan(db.orders, ESR_QUERY, sort=ESR_SORT, hint="ers"))
    ids = [d["_id"] for d in db.orders.find(ESR_QUERY, {"_id": 1}).sort(ESR_SORT).hint("esr")]
    p("same rows either way, newest first:", ids)
    p("prefix rule: status alone can use esr: ", plan(db.orders, {"status": "pending"}, hint="esr"))
    p("covered query (index has every field): ", plan(db.orders, {"status": "pending"}, {"_id": 0, "status": 1, "order_date": 1}, hint="esr"))
    db.orders.drop_index("ers")

    p("\n== multikey index on an array ==")
    db.orders.create_index("items.product_id")
    explain = db.orders.find({"items.product_id": 4}).explain()
    scan = find_ixscan(explain)
    p("items.product_id = 4:", plan_stages(explain), "| isMultiKey:", scan["isMultiKey"])
    db.orders.create_index([("items.product_id", 1), ("items.quantity", 1)])
    p("compound on two fields of the SAME array: allowed")
    db.orders.create_index([("customer_id", 1), ("coupons", 1)], name="customer_coupons")
    try:
        db.orders.insert_one({"_id": 99, "customer_id": [1, 2], "coupons": ["A", "B"]})
    except WriteError as err:
        p("a document with two indexed arrays (parallel arrays) -> WriteError code", err.code)
    db.orders.drop_index("customer_coupons")

    p("\n== text index ==")
    db.products.create_index(TEXT_INDEX, weights=TEXT_WEIGHTS, name="product_text")
    p("'desk':", text_search(db, "desk"))
    p("'desk -lamp' (exclude a word):", text_search(db, "desk -lamp"))
    p('\'"standing desk"\' (a phrase):', text_search(db, '"standing desk"'))
    p("'chairs' (stemmed to chair):", text_search(db, "chairs"))
    p("'board' (no partial words, so not Keyboard):", text_search(db, "board"))
    p("plan:", plan(db.products, {"$text": {"$search": "desk"}}))

    p("\n== TTL index ==")
    db.sessions.create_index("last_seen", expireAfterSeconds=3600)
    p("spec:", json.dumps(ttl_spec(db, "sessions", "last_seen_1")))
    db.sessions.create_index("expire_at", expireAfterSeconds=0)
    p("expire at an exact time per document:", json.dumps(ttl_spec(db, "sessions", "expire_at_1")))
    db.command("collMod", "sessions", index={"keyPattern": {"last_seen": 1}, "expireAfterSeconds": 7200})
    p("changed in place with collMod:", json.dumps(ttl_spec(db, "sessions", "last_seen_1")))

    p("\n== unique and partial indexes ==")
    db.customers.insert_many([{"_id": 1, "email": "buyer@acme.example"}, {"_id": 2, "email": "ops@bharat.example"}])
    db.customers.create_index("email", unique=True, collation={"locale": "en", "strength": 2}, name="email_ci")
    try:
        db.customers.insert_one({"_id": 3, "email": "BUYER@acme.example"})
    except DuplicateKeyError as err:
        p("case-insensitive unique email -> DuplicateKeyError code", err.code)
    try:
        db.customers.create_index("loyalty_card", unique=True, name="card_plain")
    except DuplicateKeyError as err:
        # Both customers lack the field, so both index as null and the build itself fails.
        p("plain unique on loyalty_card fails to build, duplicate key:", err.details["keyValue"])
    db.customers.create_index(
        "loyalty_card", unique=True, name="card_partial", partialFilterExpression={"loyalty_card": {"$exists": True}}
    )
    db.customers.insert_one({"_id": 3, "email": "x@cedar.example"})
    p("partial unique: customers without a card allowed:", db.customers.count_documents({"loyalty_card": {"$exists": False}}))
    db.products.create_index("price", name="electronics_by_price", partialFilterExpression={"category": "Electronics"})
    used = db.products.find({"category": "Electronics", "price": {"$lt": 100}}).explain()
    p("partial index used when the filter implies it:", plan_stages(used), find_ixscan(used)["indexName"])
    p("not used when it does not:                   ", plan(db.products, {"price": {"$lt": 100}}))

    p("\n== hidden index ==")
    set_hidden(db, "orders", "customer_id_1", True)
    p("customer_id index hidden:  ", plan(db.orders, {"customer_id": 2}))
    set_hidden(db, "orders", "customer_id_1", False)
    p("customer_id index unhidden:", plan(db.orders, {"customer_id": 2}))

    p("\n== every index on orders ==")
    for name, info in sorted(db.orders.index_information().items()):
        extras = {k: v for k, v in info.items() if k in ("unique", "partialFilterExpression", "hidden")}
        p(f"  {name}: {dict(info['key'])}" + (f" {json.dumps(extras)}" if extras else ""))


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
