# CRUD: insert, find, update, delete, bulk writes and write concern

Author: Animesh Kumar Dubey

MongoDB stores **documents** (BSON, a binary JSON with dates, integers and decimals) in
**collections**. There is no schema to declare first: `insert_one` creates the database
and the collection on first use. Reads are filters written as documents
(`{"price": {"$gt": 100}}`), and updates are documents of **update operators** (`$set`,
`$inc`, `$push` ...) that the server applies atomically to one document at a time. This
lesson walks through every everyday operation on the same shop as the SQL seed, with the
line items of each order embedded in the order instead of a separate `order_items` table.

| File | [`crud.py`](crud.py) (`demo()` prints the walk-through, `main()` runs it) |
|---|---|
| Data | built in the file: 10 customers, 10 products, 24 orders with 37 embedded line items, the same rows as [`../../sql/seed`](../../sql/seed) |
| Database | `t_mongodb_crud` (dropped and rebuilt on every run) |
| Tests | `tests/unit/test_mongodb_crud.py`, `tests/integration/test_mongodb_crud_integration.py`, golden output `tests/regression/golden/mongodb-crud.txt` |

## How it works

**Insert.** `insert_many` sends a batch in one round trip and returns the `_id`s. If you
do not give an `_id`, pymongo generates an ObjectId before sending. The lesson uses the
SQL primary keys as `_id`, so a second insert of `_id: 11` fails with `DuplicateKeyError`
(code 11000): `_id` always has a unique index.

**Find.** A filter is a document. Top-level fields are ANDed. Operators start with `$`:

| Want | Filter |
|---|---|
| equality | `{"address.country": "UK"}` (dot notation into an embedded document) |
| comparison | `{"price": {"$gt": 100}}`, also `$gte`, `$lt`, `$lte`, `$ne` |
| IN list | `{"status": {"$in": ["shipped", "pending"]}}` |
| OR | `{"$or": [{...}, {...}]}`, inside `$and` when combined with another `$or` |
| field present | `{"phone": {"$exists": True}}` (absent is not the same as `null`) |
| pattern | `{"name": {"$regex": "^[A-D]"}}`; `"$options": "i"` for case-insensitive |
| array has a value | `{"tags": "ergonomic"}` (matches any element) |
| array has all values | `{"tags": {"$all": ["adjustable", "ergonomic"]}}` |
| array length | `{"tags": {"$size": 1}}` |
| one element meets several conditions | `{"items": {"$elemMatch": {"product_id": 4, "quantity": {"$gte": 2}}}}` |

The `$elemMatch` row is the most important one. Order 19 has product 4 (quantity 1) and
product 1 (quantity 4). `{"items.product_id": 4, "items.quantity": {"$gte": 2}}` matches it,
because each condition is met by **some** line item. `$elemMatch` requires the **same** line
item to meet both, and only order 7 qualifies.

A **projection** (`{"_id": 0, "name": 1, "address.city": 1}`) picks the returned fields. It
is either inclusion or exclusion; mixing them fails (code 31254), except for `_id`.

**Sort, skip, limit.** `find().sort([("price", -1), ("_id", 1)]).skip(3).limit(3)` is page 2.
Without the `_id` tie-breaker, documents with equal prices may swap between pages. `skip`
still reads and discards the skipped documents, so deep pages get slower: ask for the documents
after the last one seen instead, `{"$or": [{"price": {"$lt": 80}}, {"price": 80, "_id": {"$gt": 9}}]}`.
The second half matters: "price below 80" alone skips the other documents that cost 80.

**Update.** `update_one` changes the first match, `update_many` every match. The result
has `matched_count` and `modified_count`; writing a value that is already there matches
but does not modify. `$inc` adds atomically (no read-modify-write race), `$push` appends,
`$addToSet` appends only if absent, `$pull` removes every equal element, `$unset` removes
a field.

**Upsert and replace.** `update_one(filter, update, upsert=True)` inserts when nothing
matches, building the new document from the filter's equality fields plus the update.
`$setOnInsert` fields are written only on that insert. `replace_one` swaps the whole
document (keeping `_id`): fields you do not repeat are gone.

**find_one_and_update** does the update and returns the document in one atomic step:
`ReturnDocument.AFTER` gives the new version (the classic sequence counter),
`ReturnDocument.BEFORE` the old one (`None` if the upsert just created it).

**bulk_write** sends `InsertOne`, `UpdateOne`, `ReplaceOne`, `DeleteOne` ... as one batch.
Ordered (the default) stops at the first error; unordered runs everything and reports all
errors at the end in `BulkWriteError.details["writeErrors"]`.

**Write concern** says when the server acknowledges a write:

| Write concern | Acknowledged after | Use |
|---|---|---|
| `w=0` | never (no reply at all) | metrics you can afford to lose; pymongo refuses to give counts |
| `w=1` | the primary applied it | fast, but a failover can roll it back |
| `w="majority"` | a majority of voting members have it | the default since MongoDB 5.0; survives failover |
| `j=True` | ... and it is in the on-disk journal | with `w="majority"` the journal is implied by `writeConcernMajorityJournalDefault` |
| `wtimeout=5000` | give up waiting after 5 s | the write is **not** undone, only the wait |

## Syntax side by side

| SQL (PostgreSQL) | MongoDB (pymongo) |
|---|---|
| `INSERT INTO customers VALUES (...)` | `db.customers.insert_one({...})` |
| `SELECT name FROM customers WHERE country = 'UK' ORDER BY name` | `db.customers.find({"address.country": "UK"}, {"name": 1}).sort("name", 1)` |
| `WHERE price > 100 AND (a OR b)` | `{"price": {"$gt": 100}, "$or": [a, b]}` |
| `WHERE phone IS NOT NULL` | `{"phone": {"$ne": None}}` (also excludes documents without the field) |
| `LIMIT 3 OFFSET 3` | `.skip(3).limit(3)` |
| `SELECT COUNT(*) ... WHERE` | `count_documents({...})` |
| `SELECT DISTINCT country` | `distinct("address.country")` |
| `UPDATE products SET price = price + 5 WHERE category = 'Books'` | `update_many({"category": "Books"}, {"$inc": {"price": 5}})` |
| `INSERT ... ON CONFLICT (id) DO UPDATE` | `update_one({"_id": id}, {"$set": ...}, upsert=True)` |
| `UPDATE ... RETURNING *` | `find_one_and_update(..., return_document=ReturnDocument.AFTER)` |
| `DELETE FROM orders WHERE status = 'cancelled'` | `delete_many({"status": "cancelled"})` |
| a join to `order_items` | not needed: the items are inside the order |

## Run it

From `databases/` with MongoDB running (`make up`):

```bash
python mongodb/crud/crud.py                       # MONGODB_URL overrides the default URL
DBS=mongodb python -m pytest -q tests -k mongodb_crud
```

## Trade-offs

- Embedding the line items makes "show an order" one read and one atomic write, at the
  cost of analytics across orders needing `$unwind` (see [`../aggregation`](../aggregation)).
- `update_many` is atomic per document, not across documents. Use a transaction
  ([`../transactions`](../transactions)) when several documents must change together.
- Retryable writes (on by default in pymongo) retry a failed write once after a network
  error or failover. They make single writes safe to retry; `w=0` writes are never retried.

## Common mistakes

- Two dot-notation conditions on the same array where `$elemMatch` was meant.
- Expecting `find()` without `sort()` to return documents in insertion order.
- `update_one({"_id": 1}, {"price": 30})`: an update document without operators is a
  replacement, and pymongo rejects it in `update_one` (use `replace_one` if you mean it).
- Putting the natural key in `$set` instead of the filter of an upsert: every run inserts
  a new document.
- Comparing datetimes after a round trip: pymongo returns naive UTC datetimes unless the
  client is created with `tz_aware=True`.
- Reading `matched_count` after a `w=0` write (`InvalidOperation`: the server never said).
