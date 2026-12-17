"""Schema design in MongoDB: embed or reference, the classic patterns, size limits, validation.

What this lesson teaches
    MongoDB has no joins in the write path and no foreign keys, so the shape of a document
    is the main design decision. The rule of thumb: data that is read together is stored
    together. This file builds each relationship and pattern and shows its trade-off:

    - one-to-few   embed (a customer's two or three addresses)
    - one-to-many  reference the parent from the child (orders carry customer_id)
    - many-to-many arrays of ids on one side (products list supplier_ids), $lookup to join
    - subset       keep the newest few reviews inside the product, all of them in reviews
    - extended reference  copy the few customer fields an order needs (name, city)
    - bucket       group a time series into documents of at most N readings
    - computed     maintain totals when writing instead of summing on every read
    - the 16 MiB document limit, and $jsonSchema validation with the error it returns

Gotchas worth remembering
    - Unbounded arrays (every order inside the customer) grow towards the 16 MiB limit
      and make every update rewrite a bigger document. Embed only what is bounded.
    - Copied fields (extended reference, subset, computed) are now YOUR job to keep in
      sync: decide whether stale data is acceptable or update the copies in the same
      transaction.
    - Validation runs on inserts and updates only. Existing documents are not checked
      until they are next written (validationLevel "moderate" skips even that when the
      old document was already invalid).

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/schemadesign/schemadesign.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import os
import sys
from datetime import datetime, timedelta, timezone

import bson
from pymongo import MongoClient
from pymongo.errors import DocumentTooLarge, WriteError

DB_NAME = "t_mongodb_schemadesign"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"
MAX_BSON_SIZE = 16 * 1024 * 1024  # 16 MiB, reported by the hello command as maxBsonObjectSize
BUCKET_SIZE = 7  # readings per bucket document
SUBSET_SIZE = 3  # reviews kept inside the product


def day(iso: str) -> datetime:
    return datetime.strptime(iso, "%Y-%m-%d").replace(tzinfo=timezone.utc)


def fmt(value) -> str:
    return json.dumps(value, default=lambda v: v.strftime("%Y-%m-%d") if isinstance(v, datetime) else str(v))


# ---------------------------------------------------------------------------
# One-to-few: embed
# ---------------------------------------------------------------------------


def customer_with_addresses() -> dict:
    """A bounded list that is always shown with its parent: embed it."""
    return {
        "_id": 1,
        "name": "Acme Retail",
        "addresses": [
            {"kind": "billing", "city": "London", "country": "UK"},
            {"kind": "shipping", "city": "Croydon", "country": "UK"},
        ],
    }


# ---------------------------------------------------------------------------
# One-to-many: the child references the parent
# ---------------------------------------------------------------------------


def orders_for_customer(db, customer_id: int) -> list[int]:
    """Children point to the parent, so the parent never grows. Index customer_id for this."""
    return [o["_id"] for o in db.orders.find({"customer_id": customer_id}, {"_id": 1}).sort("_id", 1)]


def customer_with_orders_pipeline(customer_id: int) -> list[dict]:
    """Read-time join with $lookup (a LEFT OUTER JOIN): the cost is paid on every read."""
    return [
        {"$match": {"_id": customer_id}},
        {"$lookup": {"from": "orders", "localField": "_id", "foreignField": "customer_id", "as": "orders"}},
        {"$project": {"name": 1, "order_ids": "$orders._id"}},
    ]


# ---------------------------------------------------------------------------
# Many-to-many: an array of references
# ---------------------------------------------------------------------------


def products_with_suppliers() -> tuple[list[dict], list[dict]]:
    """Each product lists its suppliers' ids. Put the array on the side with fewer links per
    document and that is read more often; never on both sides unless you can keep them in sync."""
    suppliers = [{"_id": 1, "name": "Paper Co"}, {"_id": 2, "name": "Gadget Works"}, {"_id": 3, "name": "Home Makers"}]
    products = [
        {"_id": 1, "name": "SQL Pocket Guide", "supplier_ids": [1]},
        {"_id": 3, "name": "Mechanical Keyboard", "supplier_ids": [2]},
        {"_id": 7, "name": "Desk Lamp", "supplier_ids": [2, 3]},
        {"_id": 9, "name": "Monitor Arm", "supplier_ids": [2, 3]},
    ]
    return suppliers, products


def supplier_catalogue_pipeline() -> list[dict]:
    """$lookup with a scalar localField and an array foreignField matches any element."""
    return [
        {"$lookup": {"from": "products", "localField": "_id", "foreignField": "supplier_ids", "as": "products"}},
        {"$project": {"_id": 0, "name": 1, "products": {"$sortArray": {"input": "$products.name", "sortBy": 1}}}},
        {"$sort": {"name": 1}},
    ]


# ---------------------------------------------------------------------------
# Subset pattern
# ---------------------------------------------------------------------------


def subset_push(review: dict) -> dict:
    """Push the new review, keep the array sorted newest first and cut it to SUBSET_SIZE.
    $each is required to use $sort and $slice, even for a single element."""
    return {"$push": {"recent_reviews": {"$each": [review], "$sort": {"date": -1}, "$slice": SUBSET_SIZE}}, "$inc": {"review_count": 1}}


def add_review(db, product_id: int, review: dict) -> None:
    """Write the full review to its own collection and a copy into the product's subset."""
    db.reviews.insert_one({"product_id": product_id, **review})
    db.products.update_one({"_id": product_id}, subset_push(review))


# ---------------------------------------------------------------------------
# Extended reference
# ---------------------------------------------------------------------------


def order_with_customer_copy(order_id: int, customer: dict, items: list[dict]) -> dict:
    """Copy only the customer fields the order page shows. The reference (_id) stays so the
    full customer is still reachable."""
    return {
        "_id": order_id,
        "customer": {"_id": customer["_id"], "name": customer["name"], "city": customer["city"]},
        "items": items,
    }


def rename_customer(db, customer_id: int, new_name: str) -> int:
    """The price of the copy: every order that embeds the old name must be updated too."""
    db.customers.update_one({"_id": customer_id}, {"$set": {"name": new_name}})
    return db.orders_ext.update_many({"customer._id": customer_id}, {"$set": {"customer.name": new_name}}).modified_count


# ---------------------------------------------------------------------------
# Bucket pattern for a time series
# ---------------------------------------------------------------------------

DAILY_SALES = {
    "North": {1: 120, 2: 135, 3: 110, 6: 150, 7: 160, 8: 140, 10: 175, 11: 180, 12: 165, 13: 190, 14: 200},
    "South": {1: 90, 2: 95, 3: 100, 4: 80, 5: 85, 6: 110, 7: 105, 8: 120, 9: 115, 10: 125, 11: 130, 12: 120, 13: 135, 14: 140},
}


def bucket_update(region: str, when: datetime, amount: int) -> tuple[dict, dict]:
    """Filter and update for one reading. The filter matches the open bucket (fewer than
    BUCKET_SIZE readings); when every bucket is full, upsert starts a new one."""
    flt = {"region": region, "count": {"$lt": BUCKET_SIZE}}
    upd = {
        "$push": {"readings": {"date": when, "amount": amount}},
        "$inc": {"count": 1, "total": amount},
        "$min": {"first": when},
        "$max": {"last": when},
    }
    return flt, upd


def load_buckets(db) -> None:
    # Readings must arrive one at a time and in order for "the open bucket" to be well defined.
    for region in sorted(DAILY_SALES):
        for d, amount in sorted(DAILY_SALES[region].items()):
            flt, upd = bucket_update(region, day(f"2025-01-{d:02d}"), amount)
            db.sales_buckets.update_one(flt, upd, upsert=True)


def create_time_series(db) -> None:
    """MongoDB's native time series collection does the bucketing for you (5.0+)."""
    db.create_collection("sales_ts", timeseries={"timeField": "ts", "metaField": "region", "granularity": "hours"})
    db.sales_ts.insert_many(
        [{"ts": day(f"2025-01-{d:02d}"), "region": r, "amount": a} for r in sorted(DAILY_SALES) for d, a in sorted(DAILY_SALES[r].items())]
    )


# ---------------------------------------------------------------------------
# Computed pattern
# ---------------------------------------------------------------------------


def order_total(items: list[dict]) -> int:
    return sum(i["quantity"] * i["unit_price"] for i in items)


def place_order(db, order_id: int, customer_id: int, items: list[dict]) -> None:
    """Store the total on the order and keep running stats on the customer, so the
    "top customers" page reads one small document instead of summing every order.
    In production do both writes in one transaction (see ../transactions)."""
    total = order_total(items)
    db.orders.insert_one({"_id": order_id, "customer_id": customer_id, "items": items, "total": total})
    db.customers.update_one({"_id": customer_id}, {"$inc": {"stats.order_count": 1, "stats.total_spent": total}})


# ---------------------------------------------------------------------------
# Document size
# ---------------------------------------------------------------------------


def bson_size(doc: dict) -> int:
    """The size the server counts against the 16 MiB limit."""
    return len(bson.encode(doc))


def try_insert_too_large(db, extra_bytes: int) -> str:
    """Try to insert a string of 16 MiB + extra_bytes."""
    doc = {"_id": "big", "blob": "x" * (MAX_BSON_SIZE + extra_bytes)}
    try:
        db.big.insert_one(doc)
    except DocumentTooLarge:
        # pymongo allows 16 KiB of command overhead on top of maxBsonObjectSize; past that it
        # refuses without a round trip.
        return "rejected by pymongo: DocumentTooLarge"
    except WriteError as err:
        # Just over the limit, the server rejects it: code 10334 (BSONObjectTooLarge).
        return f"rejected by the server: WriteError code {err.code}"
    return "inserted"


# ---------------------------------------------------------------------------
# $jsonSchema validation
# ---------------------------------------------------------------------------

CUSTOMER_SCHEMA = {
    "$jsonSchema": {
        "bsonType": "object",
        "required": ["name", "email", "address"],
        "properties": {
            "name": {"bsonType": "string", "minLength": 1},
            "email": {"bsonType": "string", "pattern": "^[^@]+@[^@]+$"},
            "tier": {"enum": ["bronze", "silver", "gold"]},
            "credit_limit": {"bsonType": ["int", "long", "double", "decimal"], "minimum": 0},
            "address": {
                "bsonType": "object",
                "required": ["country"],
                "properties": {"country": {"bsonType": "string"}},
            },
        },
    }
}


def create_validated_customers(db) -> None:
    db.create_collection("customers_v", validator=CUSTOMER_SCHEMA, validationLevel="strict", validationAction="error")


def validation_problems(err_info: dict) -> list[str]:
    """Flatten the errInfo of a failed validation (code 121) into "field: rule" lines."""
    problems: list[str] = []

    def walk(node, path):
        if isinstance(node, list):
            for item in node:
                walk(item, path)
            return
        if not isinstance(node, dict):
            return
        where = node.get("propertyName")
        here = f"{path}.{where}" if path and where else (where or path)
        if "missingProperties" in node:
            for missing in node["missingProperties"]:
                problems.append(f"{here + '.' if here else ''}{missing}: required")
        elif "reason" in node:
            problems.append(f"{here or '(document)'}: {node['operatorName']} ({node['reason']})")
        for key in ("details", "schemaRulesNotSatisfied", "propertiesNotSatisfied"):
            if key in node:
                walk(node[key], here)

    walk(err_info.get("details", {}), "")
    return problems


def insert_customer_v(db, doc: dict) -> list[str]:
    """Insert into the validated collection; [] on success, the problems otherwise."""
    try:
        db.customers_v.insert_one(doc)
    except WriteError as err:
        assert err.code == 121, err  # DocumentValidationFailure
        return validation_problems(err.details["errInfo"])
    return []


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731

    p("== one-to-few: embed ==")
    db.customers.insert_one(customer_with_addresses())
    p("shipping city via $elemMatch projection:", fmt(db.customers.find_one({"_id": 1}, {"_id": 0, "addresses": {"$elemMatch": {"kind": "shipping"}}})))

    p("\n== one-to-many: reference the parent ==")
    db.customers.insert_one({"_id": 2, "name": "Bharat Traders"})
    db.orders.insert_many([{"_id": 2, "customer_id": 2}, {"_id": 6, "customer_id": 2}, {"_id": 13, "customer_id": 2}, {"_id": 1, "customer_id": 1}])
    db.orders.create_index("customer_id")
    p("orders of customer 2:", orders_for_customer(db, 2))
    p("$lookup join:", fmt(list(db.customers.aggregate(customer_with_orders_pipeline(2)))))
    db.orders.delete_many({})

    p("\n== many-to-many: array of references ==")
    suppliers, products = products_with_suppliers()
    db.suppliers.insert_many(suppliers)
    db.products.insert_many(products)
    p("products from supplier 3:", [d["name"] for d in db.products.find({"supplier_ids": 3}).sort("_id", 1)])
    for row in db.suppliers.aggregate(supplier_catalogue_pipeline()):
        p(" ", fmt(row))

    p("\n== subset pattern: newest reviews inside the product ==")
    for i, (stars, text) in enumerate([(5, "great"), (4, "good"), (3, "fine"), (5, "love it"), (2, "too short")], start=1):
        add_review(db, 7, {"date": day(f"2025-0{i}-01"), "stars": stars, "text": text})
    lamp = db.products.find_one({"_id": 7})
    p("review_count:", lamp["review_count"], "| all reviews:", db.reviews.count_documents({"product_id": 7}))
    p("recent_reviews:", fmt([(r["date"], r["text"]) for r in lamp["recent_reviews"]]))

    p("\n== extended reference: copy the fields the order page needs ==")
    db.customers.insert_one({"_id": 3, "name": "Cedar Books", "city": "Manchester", "phone": "+44 161 000 0000"})
    customer = db.customers.find_one({"_id": 3})
    db.orders_ext.insert_many([order_with_customer_copy(n, customer, [{"product_id": 2, "quantity": 1}]) for n in (4, 11, 24)])
    p("order 11:", fmt(db.orders_ext.find_one({"_id": 11})))
    p("rename the customer, orders updated:", rename_customer(db, 3, "Cedar Books Ltd"))
    p("order 11 customer now:", fmt(db.orders_ext.find_one({"_id": 11})["customer"]))

    p("\n== bucket pattern: at most", BUCKET_SIZE, "readings per document ==")
    load_buckets(db)
    for b in db.sales_buckets.find({}, {"_id": 0, "readings": 0}).sort([("region", 1), ("first", 1)]):
        p(" ", fmt(b))
    p("documents:", db.sales_buckets.count_documents({}), "instead of", sum(len(v) for v in DAILY_SALES.values()))
    create_time_series(db)
    info = next(c for c in db.list_collections() if c["name"] == "sales_ts")
    p("native time series collection type:", info["type"], "| options:", fmt(info["options"]["timeseries"]))
    totals = db.sales_ts.aggregate([{"$group": {"_id": "$region", "total": {"$sum": "$amount"}}}, {"$sort": {"_id": 1}}])
    p("totals from the time series:", fmt(list(totals)))

    p("\n== computed pattern: maintain totals on write ==")
    db.customers.insert_one({"_id": 4, "name": "Delta Foods"})
    place_order(db, 5, 4, [{"product_id": 1, "quantity": 5, "unit_price": 25}, {"product_id": 5, "quantity": 2, "unit_price": 40}])
    place_order(db, 15, 4, [{"product_id": 5, "quantity": 1, "unit_price": 40}])
    p("customer 4 stats:", fmt(db.customers.find_one({"_id": 4})["stats"]))

    p("\n== the 16 MiB document limit ==")
    p("server maxBsonObjectSize:", db.client.admin.command("hello")["maxBsonObjectSize"])
    p("BSON size of the customer with addresses:", bson_size(customer_with_addresses()), "bytes")
    p("insert a 16 MiB + 1 byte string:", try_insert_too_large(db, 1))
    p("insert a 16 MiB + 100 KB string:", try_insert_too_large(db, 100_000))

    p("\n== $jsonSchema validation ==")
    create_validated_customers(db)
    good = {"_id": 1, "name": "Acme Retail", "email": "buyer@acme.example", "tier": "gold", "credit_limit": 5000, "address": {"country": "UK"}}
    p("valid document problems:", insert_customer_v(db, good))
    bad = {"_id": 2, "name": "", "email": "nope", "tier": "platinum", "credit_limit": -5, "address": {"city": "Leeds"}}
    p("invalid document -> WriteError 121 (DocumentValidationFailure):")
    for line in insert_customer_v(db, bad):
        p("  ", line)
    p("missing required fields:", insert_customer_v(db, {"_id": 3, "name": "Cedar Books"}))
    db.customers_v.insert_one(bad, bypass_document_validation=True)
    p("bypass_document_validation=True inserted it anyway:", db.customers_v.count_documents({"_id": 2}))
    db.command("collMod", "customers_v", validationAction="warn")
    p("validationAction=warn accepts and only logs:", insert_customer_v(db, {"_id": 4, "name": "x"}))
    rules = next(c for c in db.list_collections() if c["name"] == "customers_v")["options"]
    p("collection options now:", rules["validationLevel"], rules["validationAction"])


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
