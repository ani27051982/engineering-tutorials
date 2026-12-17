"""Change streams (watch, filters, resume tokens, pre-images) and vector similarity in MongoDB.

What this lesson teaches
    Part 1, change streams. collection.watch() returns a cursor of change events (insert,
    update, replace, delete, ...) read from the replica set's oplog. It is how you push
    database changes to caches, search indexes or other services without polling.

    - a pipeline filter ($match on operationType or on fields) runs on the server
    - full_document="updateLookup" adds the current document to update events
    - full_document_before_change returns the pre-image (needs changeStreamPreAndPostImages)
    - every event carries a resume token (_id); resume_after continues after it, so a
      consumer that restarts misses nothing, as long as the oplog still holds the events
    - start_at_operation_time starts from a cluster time instead of a token
    - db.watch() and client.watch() follow a whole database or deployment

    The demo is deterministic: it opens the stream, makes known writes, then reads exactly
    N events with a time limit, printing only stable fields (no tokens or timestamps).

    Part 2, vector similarity. Small hand-made embeddings are stored on products and
    ranked by cosine similarity computed inside an aggregation pipeline ($zip, $reduce,
    $sqrt). The real $vectorSearch stage needs an Atlas cluster or the separate mongot
    search process, which this plain mongod does not have; README.md shows its syntax.

Gotchas worth remembering
    - Change streams need a replica set or sharded cluster (they read the oplog).
    - updateLookup returns the document as it is WHEN THE EVENT IS READ, which may already
      include later changes (or be null if it was deleted since). Pre- and post-images
      give the exact versions, at the cost of storing them.
    - A resume token is only useful while its event is still in the oplog window. If the
      consumer is down longer than that, it must resync from scratch.
    - Filters on fullDocument do not apply to delete events (there is no fullDocument).
    - A brute-force cosine scan reads every document: fine for thousands of vectors,
      not for millions. That is what a vector index (HNSW in $vectorSearch) is for.

Run it (from databases/, MongoDB running as a replica set, see docker-compose.yml)
    python mongodb/changestreams/changestreams.py

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import os
import sys
import time

from pymongo import MongoClient
from pymongo.errors import OperationFailure

DB_NAME = "t_mongodb_changestreams"
DEFAULT_URL = "mongodb://localhost:27017/?replicaSet=rs0&directConnection=true"
READ_TIMEOUT_SECONDS = 10


# ---------------------------------------------------------------------------
# Part 1: change streams
# ---------------------------------------------------------------------------


def operation_filter(operations: list[str]) -> list[dict]:
    """A server-side filter: only these operation types reach the client."""
    return [{"$match": {"operationType": {"$in": list(operations)}}}]


def big_order_filter(minimum: int) -> list[dict]:
    """Filter on the document itself: inserts and replaces carry fullDocument; for updates
    the changed values are in updateDescription.updatedFields."""
    return [
        {
            "$match": {
                "$or": [
                    {"fullDocument.total": {"$gte": minimum}},
                    {"updateDescription.updatedFields.total": {"$gte": minimum}},
                ]
            }
        }
    ]


def read_events(stream, n: int, timeout: float = READ_TIMEOUT_SECONDS) -> list[dict]:
    """Read exactly n events, or fail after timeout seconds. try_next() returns None when
    nothing arrived within the stream's max_await_time_ms, so the loop never blocks forever."""
    events = []
    deadline = time.monotonic() + timeout
    while len(events) < n:
        if time.monotonic() > deadline:
            raise TimeoutError(f"expected {n} change events, got {len(events)}")
        event = stream.try_next()
        if event is not None:
            events.append(event)
    return events


def describe(event: dict) -> str:
    """One line per event with only deterministic parts (no token, clusterTime, wallTime)."""
    parts = [event["operationType"], f"{event['ns']['coll']} _id={event['documentKey']['_id']}"]
    if "updateDescription" in event:
        desc = event["updateDescription"]
        parts.append(f"set={desc['updatedFields']}")
        if desc.get("removedFields"):
            parts.append(f"unset={desc['removedFields']}")
    if event.get("fullDocument") is not None or (event["operationType"] == "update" and "fullDocument" in event):
        # An updateLookup that finds nothing (the document was deleted before the event was
        # read) gives fullDocument: null, shown as full=None.
        parts.append(f"full={event['fullDocument']}")
    if event.get("fullDocumentBeforeChange") is not None:
        parts.append(f"before={event['fullDocumentBeforeChange']}")
    return " | ".join(parts)


def watch(collection, pipeline=None, **kwargs):
    """Open a change stream. The server registers its start point when watch() returns, so
    writes made after this call are guaranteed to be seen."""
    return collection.watch(pipeline or [], max_await_time_ms=200, **kwargs)


def enable_pre_images(db, collection: str) -> None:
    """Store the pre-image of every change (6.0+), so events can carry the old document."""
    db.command("collMod", collection, changeStreamPreAndPostImages={"enabled": True})


# ---------------------------------------------------------------------------
# Part 2: vector similarity in a pipeline
# ---------------------------------------------------------------------------

# Hand-made 4-dimensional embeddings. Axes: [reading, computing, furniture, sound].
# Real embeddings come from a model and have hundreds of dimensions; the maths is the same.
EMBEDDED_PRODUCTS = [
    (1, "SQL Pocket Guide", "Books", [0.9, 0.4, 0.0, 0.0]),
    (2, "Designing Data Systems", "Books", [0.8, 0.6, 0.0, 0.0]),
    (3, "Mechanical Keyboard", "Electronics", [0.0, 0.9, 0.2, 0.3]),
    (4, "Noise Cancelling Headphones", "Electronics", [0.0, 0.5, 0.0, 0.9]),
    (5, "USB-C Hub", "Electronics", [0.0, 1.0, 0.1, 0.0]),
    (6, "Standing Desk", "Home", [0.0, 0.2, 1.0, 0.0]),
    (7, "Desk Lamp", "Home", [0.3, 0.0, 0.8, 0.0]),
    (8, "Office Chair", "Home", [0.0, 0.1, 1.0, 0.1]),
    (9, "Monitor Arm", "Home", [0.0, 0.5, 0.7, 0.0]),
    (10, "Webcam", "Electronics", [0.0, 0.8, 0.0, 0.4]),
]


def cosine(a: list[float], b: list[float]) -> float:
    """Reference implementation: dot(a, b) / (|a| * |b|)."""
    dot = sum(x * y for x, y in zip(a, b))
    return dot / (math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b)))


def cosine_expression(field: str, query: list[float]) -> dict:
    """An aggregation expression for cosine(document.field, query).
    $zip pairs the two arrays element by element; $reduce folds the pairs into a sum.
    The query's norm is a constant, so it is computed here, not per document."""
    pairs = {"$zip": {"inputs": [f"${field}", {"$literal": query}]}}
    dot = {
        "$reduce": {
            "input": pairs,
            "initialValue": 0,
            "in": {"$add": ["$$value", {"$multiply": [{"$arrayElemAt": ["$$this", 0]}, {"$arrayElemAt": ["$$this", 1]}]}]},
        }
    }
    doc_norm = {"$sqrt": {"$reduce": {"input": f"${field}", "initialValue": 0, "in": {"$add": ["$$value", {"$multiply": ["$$this", "$$this"]}]}}}}
    query_norm = math.sqrt(sum(x * x for x in query))
    return {"$divide": [dot, {"$multiply": [doc_norm, query_norm]}]}


def similar_products(query: list[float], k: int, category: str | None = None) -> list[dict]:
    """Top k products by cosine similarity, optionally pre-filtered (like $vectorSearch's
    filter): filter first so fewer vectors are scored."""
    stages = [{"$match": {"category": category}}] if category else []
    return [
        *stages,
        {"$set": {"score": cosine_expression("embedding", query)}},
        {"$sort": {"score": -1, "_id": 1}},
        {"$limit": k},
        {"$project": {"_id": 0, "name": 1, "score": {"$round": ["$score", 4]}}},
    ]


def vector_search_stage(query: list[float], k: int, category: str | None = None) -> dict:
    """What the same query looks like with Atlas Vector Search. NOT run here: a plain mongod
    has no mongot search process and rejects the stage."""
    stage = {
        "$vectorSearch": {
            "index": "product_embeddings",
            "path": "embedding",
            "queryVector": query,
            "numCandidates": k * 20,
            "limit": k,
        }
    }
    if category:
        stage["$vectorSearch"]["filter"] = {"category": category}
    return stage


# ---------------------------------------------------------------------------
# The walk-through
# ---------------------------------------------------------------------------


def demo(db, out) -> None:
    p = lambda *a: print(*a, file=out)  # noqa: E731
    db.create_collection("orders")
    db.create_collection("audit")

    p("== watch() with a pipeline filter and updateLookup ==")
    with watch(db.orders, operation_filter(["insert", "update", "delete"]), full_document="updateLookup") as stream:
        db.orders.insert_one({"_id": 100, "customer_id": 1, "status": "pending", "total": 200})
        db.orders.update_one({"_id": 100}, {"$set": {"status": "shipped"}, "$unset": {"total": ""}})
        db.orders.replace_one({"_id": 100}, {"customer_id": 1, "status": "delivered"})  # filtered out
        db.audit.insert_one({"_id": 1, "note": "another collection"})  # not watched
        db.orders.delete_one({"_id": 100})
        for event in read_events(stream, 3):
            p(" ", describe(event))

    p("\n== filter on the document ==")
    with watch(db.orders, big_order_filter(500)) as stream:
        db.orders.insert_many([{"_id": 110, "total": 120}, {"_id": 111, "total": 900}])
        db.orders.update_one({"_id": 110}, {"$set": {"total": 650}})
        for event in read_events(stream, 2):
            p(" ", describe(event))

    p("\n== resume after a token ==")
    stream = watch(db.orders, operation_filter(["insert"]))
    db.orders.insert_many([{"_id": 121}, {"_id": 122}, {"_id": 123}])
    first = read_events(stream, 1)[0]
    token = stream.resume_token  # the same as first["_id"] here
    stream.close()
    p("consumed", first["documentKey"]["_id"], "then stopped; token saved:", token == first["_id"])
    db.orders.insert_one({"_id": 124})  # written while nobody is watching
    with watch(db.orders, operation_filter(["insert"]), resume_after=token) as resumed:
        p("resumed, got:", [e["documentKey"]["_id"] for e in read_events(resumed, 3)])

    p("\n== start at an operation time ==")
    with db.client.start_session() as session:
        db.orders.insert_one({"_id": 130}, session=session)
        start = session.operation_time  # the cluster time of that write
    db.orders.insert_one({"_id": 131})
    with watch(db.orders, operation_filter(["insert"]), start_at_operation_time=start) as stream:
        p("events from that time on (inclusive):", [e["documentKey"]["_id"] for e in read_events(stream, 2)])

    p("\n== pre-images: the document before the change ==")
    enable_pre_images(db, "orders")
    db.orders.insert_one({"_id": 140, "status": "pending"})
    with watch(db.orders, operation_filter(["update", "delete"]), full_document_before_change="required") as stream:
        db.orders.update_one({"_id": 140}, {"$set": {"status": "shipped"}})
        db.orders.delete_one({"_id": 140})
        for event in read_events(stream, 2):
            p(" ", describe(event))

    p("\n== db.watch(): every collection in the database ==")
    with watch(db, operation_filter(["insert"])) as stream:
        db.audit.insert_one({"_id": 2})
        db.orders.insert_one({"_id": 150})
        p("namespaces:", sorted(f"{e['ns']['coll']}:{e['documentKey']['_id']}" for e in read_events(stream, 2)))

    p("\n== vector similarity with $reduce/$zip ==")
    db.products.insert_many([{"_id": i, "name": n, "category": c, "embedding": e} for i, n, c, e in EMBEDDED_PRODUCTS])
    reading = [1.0, 0.5, 0.0, 0.0]
    desk_work = [0.0, 0.3, 0.9, 0.2]
    p("query 'learn databases':")
    for row in db.products.aggregate(similar_products(reading, 3)):
        p("  ", row)
    p("query 'desk setup', top 3:")
    for row in db.products.aggregate(similar_products(desk_work, 3)):
        p("  ", row)
    p("query 'desk setup', Electronics only (pre-filter):")
    for row in db.products.aggregate(similar_products(desk_work, 2, "Electronics")):
        p("  ", row)
    check = round(cosine(EMBEDDED_PRODUCTS[5][3], desk_work), 4)
    p("Python cosine for Standing Desk agrees:", check)
    try:
        list(db.products.aggregate([vector_search_stage(desk_work, 3)]))
    except OperationFailure as err:
        p("$vectorSearch on this mongod ->", err.details.get("codeName"), "(needs Atlas or a mongot search process)")


def main() -> None:
    client = MongoClient(os.environ.get("MONGODB_URL", DEFAULT_URL))
    client.drop_database(DB_NAME)
    demo(client[DB_NAME], sys.stdout)


if __name__ == "__main__":
    main()
