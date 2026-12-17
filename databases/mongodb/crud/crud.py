"""CRUD in MongoDB with pymongo: insert, find, update, delete, bulk writes and write concern.

What this lesson teaches
    The four basic operations on documents, with the query and update operators you use
    every day: filters and projections, comparison and logical operators, queries into
    arrays and embedded documents (dot notation, $elemMatch), sort/skip/limit paging,
    update operators ($set, $inc, $push, $addToSet, $pull), upserts, replace, delete,
    find_one_and_update for atomic "read the new value" counters, bulk_write (ordered and
    unordered) and what a write concern changes about the reply you get back.

The data
    A small shop built in this file, the same shop as the SQL seed in ../../sql/seed:
    customers (with an embedded address), products (with a tags array) and orders whose
    line items are EMBEDDED in the order instead of living in an order_items table.
    The integer ``_id`` values are the SQL primary keys, so results can be compared.

Gotchas worth remembering
    - A filter on an array field matches if ANY element matches. Two conditions on
      ``items.x`` and ``items.y`` may be satisfied by two DIFFERENT line items; use
      $elemMatch when both must hold for the same element.
    - ``modified_count`` is 0 when $set writes the value the field already has.
    - A projection is either inclusion or exclusion (``_id`` is the only exception).
    - An upsert's new document is built from the equality parts of the filter plus the
      update, so put the natural key in the filter, not in $set.
    - With w=0 the server sends no reply: counts are unknown and pymongo refuses to
      give them to you.

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/crud/crud.py
    MONGODB_URL=mongodb://host:27017/?replicaSet=rs0 python mongodb/crud/crud.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timezone

from pymongo import DeleteOne, InsertOne, MongoClient, ReplaceOne, ReturnDocument, UpdateOne
from pymongo.errors import BulkWriteError, DuplicateKeyError, InvalidOperation, OperationFailure
from pymongo.write_concern import WriteConcern

DB_NAME = "t_mongodb_crud"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"

# ---------------------------------------------------------------------------
# The shop (same rows as databases/tools/make_seed.py)
# ---------------------------------------------------------------------------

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
# Only some customers gave a phone number: a field that is simply absent, not NULL.
PHONES = {1: "+44 20 7946 0000", 2: "+91 22 5550 1234", 5: "+49 30 5550 9876"}

PRODUCTS = [
    (1, "SQL Pocket Guide", "Books", 25, ["paperback", "bestseller"]),
    (2, "Designing Data Systems", "Books", 45, ["hardcover", "bestseller"]),
    (3, "Mechanical Keyboard", "Electronics", 120, ["wired", "rgb"]),
    (4, "Noise Cancelling Headphones", "Electronics", 200, ["wireless", "bestseller"]),
    (5, "USB-C Hub", "Electronics", 40, ["usb-c"]),
    (6, "Standing Desk", "Home", 350, ["adjustable", "ergonomic"]),
    (7, "Desk Lamp", "Home", 35, ["led"]),
    (8, "Office Chair", "Home", 250, ["ergonomic", "bestseller"]),
    (9, "Monitor Arm", "Home", 80, ["ergonomic", "adjustable"]),
    (10, "Webcam", "Electronics", 70, ["usb-c", "hd"]),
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
    """A calendar date as a UTC datetime: BSON has no date-only type."""
    return datetime.strptime(iso, "%Y-%m-%d").replace(tzinfo=timezone.utc)


def customer_docs() -> list[dict]:
    """Customers with the address embedded (one-to-one data belongs in the document)."""
    docs = []
    for cid, name, city, country, signup in CUSTOMERS:
        doc = {"_id": cid, "name": name, "address": {"city": city, "country": country}, "signup_date": day(signup)}
        if cid in PHONES:
            doc["phone"] = PHONES[cid]
        docs.append(doc)
    return docs


def product_docs() -> list[dict]:
    return [{"_id": pid, "name": n, "category": c, "price": p, "tags": list(t)} for pid, n, c, p, t in PRODUCTS]


def order_docs() -> list[dict]:
    """Orders with their line items embedded: one read returns the whole order."""
    return [
        {
            "_id": oid,
            "customer_id": cid,
            "order_date": day(d),
            "status": s,
            "items": [{"product_id": p, "quantity": q, "unit_price": u} for p, q, u in items],
        }
        for oid, cid, d, s, items in ORDERS
    ]


def seed(db) -> dict:
    """Insert the shop with insert_many; returns how many documents went into each collection."""
    counts = {}
    for name, docs in (("customers", customer_docs()), ("products", product_docs()), ("orders", order_docs())):
        result = db[name].insert_many(docs)
        counts[name] = len(result.inserted_ids)
    return counts


# ---------------------------------------------------------------------------
# Filters: plain dicts, so they can be built and tested without a server
# ---------------------------------------------------------------------------


def q_country(country: str) -> dict:
    """$eq on a field of an embedded document, reached with dot notation (quotes required)."""
    return {"address.country": {"$eq": country}}


def q_price_above(price: int) -> dict:
    return {"price": {"$gt": price}}


def q_status_in(statuses: list[str]) -> dict:
    """$in is the IN (...) of SQL; $nin is NOT IN, and it also matches a missing field."""
    return {"status": {"$in": list(statuses)}}


def q_cheap_or_bestseller_electronics(max_price: int) -> dict:
    """$and of a plain condition and an $or. Top-level keys are already ANDed; an explicit
    $and is needed only to repeat a key or to combine two $or lists."""
    return {"$and": [{"category": "Electronics"}, {"$or": [{"price": {"$lt": max_price}}, {"tags": "bestseller"}]}]}


def q_has(field: str, present: bool = True) -> dict:
    """$exists tests whether the key is in the document at all (a null value still exists)."""
    return {field: {"$exists": present}}


def q_name_matches(pattern: str, ignore_case: bool = False) -> dict:
    """$regex. Only a case-sensitive pattern anchored with ^ can use an index efficiently."""
    query = {"$regex": pattern}
    if ignore_case:
        query["$options"] = "i"
    return {"name": query}


def q_contains_product(product_id: int) -> dict:
    """Dot notation through an array of documents: any line item with that product."""
    return {"items.product_id": product_id}


def q_line_loose(product_id: int, min_quantity: int) -> dict:
    """The trap: each condition may be met by a DIFFERENT line item of the same order."""
    return {"items.product_id": product_id, "items.quantity": {"$gte": min_quantity}}


def q_line_exact(product_id: int, min_quantity: int) -> dict:
    """$elemMatch: one and the same line item must satisfy every condition."""
    return {"items": {"$elemMatch": {"product_id": product_id, "quantity": {"$gte": min_quantity}}}}


def q_tags_all(tags: list[str]) -> dict:
    """$all: the array holds every listed value, in any order."""
    return {"tags": {"$all": list(tags)}}


def q_tags_size(n: int) -> dict:
    return {"tags": {"$size": n}}


# ---------------------------------------------------------------------------
# Reads
# ---------------------------------------------------------------------------


def find_ids(collection, query: dict) -> list:
    """The _id of every match, sorted (a find without sort has no guaranteed order)."""
    return [d["_id"] for d in collection.find(query, {"_id": 1}).sort("_id", 1)]


def customer_cards(db, country: str) -> list[dict]:
    """A projection: only name and city, without _id (the one field you may exclude in an
    inclusion projection)."""
    return list(db.customers.find(q_country(country), {"_id": 0, "name": 1, "address.city": 1}).sort("name", 1))


def products_page(db, page: int, size: int) -> list[dict]:
    """Paging with sort/skip/limit. The sort needs a unique tie-breaker (_id) or rows can repeat
    or vanish between pages; for deep pages prefer a range query on the last seen key."""
    cursor = db.products.find({}, {"name": 1, "price": 1}).sort([("price", -1), ("_id", 1)])
    return list(cursor.skip((page - 1) * size).limit(size))


# ---------------------------------------------------------------------------
# Writes
# ---------------------------------------------------------------------------


def set_phone(db, customer_id: int, phone: str):
    return db.customers.update_one({"_id": customer_id}, {"$set": {"phone": phone}})


def raise_category_price(db, category: str, amount: int):
    """$inc is atomic on the server: no read-modify-write race between clients."""
    return db.products.update_many({"category": category}, {"$inc": {"price": amount}})


def add_tag(db, product_id: int, tag: str, unique: bool = True):
    """$addToSet adds only if absent; $push always appends (duplicates allowed)."""
    op = "$addToSet" if unique else "$push"
    return db.products.update_one({"_id": product_id}, {op: {"tags": tag}})


def remove_tag(db, product_id: int, tag: str):
    """$pull removes every element equal to the value (or matching a condition)."""
    return db.products.update_one({"_id": product_id}, {"$pull": {"tags": tag}})


def add_order_line(db, order_id: int, product_id: int, quantity: int, unit_price: int):
    """$push a whole sub-document into the embedded items array."""
    line = {"product_id": product_id, "quantity": quantity, "unit_price": unit_price}
    return db.orders.update_one({"_id": order_id}, {"$push": {"items": line}})


def upsert_customer(db, customer_id: int, name: str, city: str, country: str):
    """Insert if missing, update if present. $setOnInsert fields are written only on insert."""
    return db.customers.update_one(
        {"_id": customer_id},
        {"$set": {"name": name, "address": {"city": city, "country": country}}, "$setOnInsert": {"signup_date": day("2025-01-01")}},
        upsert=True,
    )


def next_sequence(db, name: str, before: bool = False) -> int:
    """An atomic counter: find_one_and_update increments and returns the document in one step,
    so two clients never get the same number. ReturnDocument.AFTER gives the new value."""
    doc = db.counters.find_one_and_update(
        {"_id": name},
        {"$inc": {"value": 1}},
        upsert=True,
        return_document=ReturnDocument.BEFORE if before else ReturnDocument.AFTER,
    )
    return None if doc is None else doc["value"]


def bulk_requests() -> list:
    """A mixed batch: one round trip for many writes."""
    return [
        InsertOne({"_id": 101, "name": "Gift Card", "category": "Gifts", "price": 50, "tags": []}),
        UpdateOne({"_id": 5}, {"$set": {"price": 38}}),
        ReplaceOne({"_id": 7}, {"name": "Desk Lamp", "category": "Home", "price": 30, "tags": ["led", "dimmable"]}),
        DeleteOne({"_id": 101}),
    ]


def bulk_counts(result) -> dict:
    return {
        "inserted": result.inserted_count,
        "matched": result.matched_count,
        "modified": result.modified_count,
        "deleted": result.deleted_count,
        "upserted": result.upserted_count,
    }


def bulk_with_duplicate(db, ordered: bool) -> dict:
    """Insert 201, 201 again (duplicate key), then 202. Ordered stops at the first error;
    unordered carries on and reports every error at the end."""
    requests = [InsertOne({"_id": 201}), InsertOne({"_id": 201}), InsertOne({"_id": 202})]
    try:
        db.bulk_demo.bulk_write(requests, ordered=ordered)
    except BulkWriteError as err:
        details = err.details
        return {
            "nInserted": details["nInserted"],
            "errors": [(e["index"], e["code"]) for e in details["writeErrors"]],
        }
    return {"nInserted": len(requests), "errors": []}


def unacknowledged_update(db) -> str:
    """w=0: fire and forget. The result says acknowledged=False and has no counts."""
    audit = db.get_collection("audit", write_concern=WriteConcern(w=0))
    result = audit.update_one({"_id": "x"}, {"$set": {"seen": True}}, upsert=True)
    try:
        result.matched_count
    except InvalidOperation:
        return f"acknowledged={result.acknowledged}, counts unavailable"
    return f"acknowledged={result.acknowledged}"


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def fmt(value) -> str:
    """Compact JSON with dates as YYYY-MM-DD, for stable printed output."""
    return json.dumps(value, default=lambda v: v.strftime("%Y-%m-%d") if isinstance(v, datetime) else str(v))


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== insert ==")
    p("insert_many counts:", fmt(seed(db)))
    one = db.customers.insert_one({"_id": 11, "name": "Kite Studio", "address": {"city": "Dublin", "country": "Ireland"}})
    p("insert_one acknowledged:", one.acknowledged, "inserted_id:", one.inserted_id)
    try:
        db.customers.insert_one({"_id": 11, "name": "Duplicate"})
    except DuplicateKeyError as err:
        p("insert same _id again -> DuplicateKeyError code", err.code)
    db.customers.delete_one({"_id": 11})

    p("\n== find with filters ==")
    p("UK customers (projection, sorted):", fmt(customer_cards(db, "UK")))
    p("products price > 100:", find_ids(db.products, q_price_above(100)))
    p("orders shipped or pending:", find_ids(db.orders, q_status_in(["shipped", "pending"])))
    p("electronics under 50 or bestseller:", find_ids(db.products, q_cheap_or_bestseller_electronics(50)))
    p("customers with a phone:", find_ids(db.customers, q_has("phone")))
    p("customers without a phone:", find_ids(db.customers, q_has("phone", False)))
    p("names starting A-D:", find_ids(db.customers, q_name_matches("^[A-D]")))
    p("names containing 'de' (case-insensitive):", find_ids(db.products, q_name_matches("de", ignore_case=True)))
    try:
        db.customers.find_one({}, {"name": 1, "signup_date": 0})
    except OperationFailure as err:
        p("mixing inclusion and exclusion in a projection -> OperationFailure code", err.code)

    p("\n== arrays and embedded documents ==")
    p("orders containing product 4 (dot notation):", find_ids(db.orders, q_contains_product(4)))
    p("product 4 AND quantity >= 2, no $elemMatch:", find_ids(db.orders, q_line_loose(4, 2)))
    p("product 4 AND quantity >= 2, $elemMatch:   ", find_ids(db.orders, q_line_exact(4, 2)))
    p("tag 'ergonomic' (any element):", find_ids(db.products, {"tags": "ergonomic"}))
    p("tags $all [adjustable, ergonomic]:", find_ids(db.products, q_tags_all(["adjustable", "ergonomic"])))
    p("exact array [ergonomic, adjustable] (order matters):", find_ids(db.products, {"tags": ["ergonomic", "adjustable"]}))
    p("tags $size 1:", find_ids(db.products, q_tags_size(1)))
    p("first line item is product 1 (positional index):", find_ids(db.orders, {"items.0.product_id": 1}))

    p("\n== sort, skip, limit, count, distinct ==")
    for page in (1, 2):
        p(f"page {page} by price desc:", fmt(products_page(db, page, 3)))
    p("count_documents delivered:", db.orders.count_documents({"status": "delivered"}))
    p("distinct countries:", sorted(db.customers.distinct("address.country")))

    p("\n== update ==")
    r = set_phone(db, 10, "+44 113 496 0000")
    p("$set phone:", r.matched_count, "matched", r.modified_count, "modified")
    r = set_phone(db, 10, "+44 113 496 0000")
    p("$set same value again:", r.matched_count, "matched", r.modified_count, "modified")
    r = raise_category_price(db, "Books", 5)
    p("$inc Books price by 5:", r.modified_count, "modified ->", [d["price"] for d in db.products.find({"category": "Books"}).sort("_id", 1)])
    p("$addToSet bestseller (new):", add_tag(db, 3, "bestseller").modified_count, "modified")
    p("$addToSet bestseller (again):", add_tag(db, 3, "bestseller").modified_count, "modified")
    p("$push bestseller (again):", add_tag(db, 3, "bestseller", unique=False).modified_count, "modified")
    p("tags now:", db.products.find_one({"_id": 3})["tags"])
    p("$pull bestseller removes every copy:", remove_tag(db, 3, "bestseller").modified_count, "modified ->", db.products.find_one({"_id": 3})["tags"])
    add_order_line(db, 23, 7, 1, 35)
    p("$push a line item into order 23:", fmt(db.orders.find_one({"_id": 23})["items"]))
    r = db.orders.update_many({"status": "shipped"}, {"$set": {"status": "delivered"}})
    p("update_many shipped -> delivered:", r.matched_count, "matched", r.modified_count, "modified")

    p("\n== upsert and replace ==")
    r = upsert_customer(db, 12, "Lotus Spa", "Chennai", "India")
    p("upsert new: matched", r.matched_count, "upserted_id", r.upserted_id)
    r = upsert_customer(db, 12, "Lotus Spa & Wellness", "Chennai", "India")
    p("upsert existing: matched", r.matched_count, "modified", r.modified_count, "upserted_id", r.upserted_id)
    p("document:", fmt(db.customers.find_one({"_id": 12})))
    db.products.replace_one({"_id": 10}, {"name": "Webcam HD", "price": 75})
    p("replace_one keeps only the new fields (and _id):", fmt(db.products.find_one({"_id": 10})))

    p("\n== delete ==")
    p("delete_one order 24:", db.orders.delete_one({"_id": 24}).deleted_count)
    p("delete_many cancelled:", db.orders.delete_many({"status": "cancelled"}).deleted_count)
    p("delete_one missing order:", db.orders.delete_one({"_id": 999}).deleted_count)
    p("orders left:", db.orders.count_documents({}))

    p("\n== find_one_and_update: an atomic counter ==")
    p("next order number:", next_sequence(db, "order"), next_sequence(db, "order"), next_sequence(db, "order"))
    p("with ReturnDocument.BEFORE you get the old value:", next_sequence(db, "order", before=True))
    p("BEFORE on a missing counter returns None (it is upserted):", next_sequence(db, "invoice", before=True))

    p("\n== bulk_write ==")
    p("mixed batch:", fmt(bulk_counts(db.products.bulk_write(bulk_requests()))))
    p("product 7 after ReplaceOne:", fmt(db.products.find_one({"_id": 7})))
    p("ordered with a duplicate:  ", fmt(bulk_with_duplicate(db, ordered=True)))
    db.bulk_demo.drop()
    p("unordered with a duplicate:", fmt(bulk_with_duplicate(db, ordered=False)))

    p("\n== write concern ==")
    majority = db.get_collection("orders", write_concern=WriteConcern(w="majority", j=True, wtimeout=5000))
    r = majority.update_one({"_id": 1}, {"$set": {"note": "gift wrap"}})
    p("w=majority, j=true:", "acknowledged", r.acknowledged, "modified", r.modified_count)
    p("w=0:", unacknowledged_update(db))


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
