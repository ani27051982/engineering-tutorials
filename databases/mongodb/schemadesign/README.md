# Schema design: embedding, referencing, patterns, size limit and validation

Author: Animesh Kumar Dubey

In a relational database you normalise first and let joins put rows back together. In
MongoDB the main design question is the opposite: **what does the application read
together?** Data read together is stored together (embedded), because a single document is
read and written atomically in one operation. Data that grows without bound, is shared by
many parents, or is read on its own is referenced instead. On top of that choice there is a
small catalogue of named patterns (subset, extended reference, bucket, computed) that trade
some duplication for faster reads. This lesson builds each one, then shows the 16 MiB
document limit and `$jsonSchema` validation rejecting a bad document.

| File | [`schemadesign.py`](schemadesign.py) |
|---|---|
| Data | small pieces of the shop (customers, orders, products, suppliers, reviews, the two regions' daily sales) |
| Database | `t_mongodb_schemadesign` |
| Tests | `tests/unit/test_mongodb_schemadesign.py`, `tests/integration/test_mongodb_schemadesign_integration.py`, golden `mongodb-schemadesign.txt` |

## How it works

### Relationships

| Relationship | Example | Shape | Why |
|---|---|---|---|
| one-to-few | a customer's billing and shipping address | embed an array in the customer | bounded, always shown with the customer |
| one-to-many | a customer's orders | each order holds `customer_id` | unbounded; the customer document never grows |
| many-to-many | products and suppliers | `supplier_ids: [2, 3]` in each product | few suppliers per product; `$lookup` with an array `foreignField` joins it |

Reading the "many" side back is a `$lookup` (a left outer join), which costs work on every
read, so index the referencing field (`orders.customer_id`).

### Patterns

| Pattern | In this lesson | Gain | Cost |
|---|---|---|---|
| **Subset** | the newest 3 reviews inside the product, every review in `reviews` | the product page is one read | two writes per review |
| **Extended reference** | the order copies the customer's `_id`, `name`, `city` | the order page needs no join | renaming the customer updates every order (`rename_customer`) |
| **Bucket** | daily sales grouped into documents of at most 7 readings | 4 documents instead of 25, smaller indexes, pre-summed totals | writes must find the open bucket |
| **Computed** | `total` stored on the order, `stats.order_count` and `stats.total_spent` on the customer | "top customers" reads one field | every write path must keep it right |

The subset uses `$push` with `$each`, `$sort` and `$slice` so the array stays sorted and
capped in one atomic update. The bucket update filters on `{"region": r, "count": {"$lt": 7}}`
with `upsert=True`: when every bucket is full, nothing matches and a new bucket is created.
`$min`/`$max` keep the first and last dates.

For time series, MongoDB 5.0+ has **time series collections**
(`create_collection(..., timeseries={"timeField": ..., "metaField": ...})`) that bucket
internally while you insert one document per measurement. The lesson creates one and
aggregates it.

### The 16 MiB limit

A BSON document may be at most 16 MiB (`maxBsonObjectSize` in `hello`). Just over the
limit, the server rejects the insert (code 10334). Further over, pymongo refuses before
sending (`DocumentTooLarge`). Unbounded arrays are the usual way to hit it. For large files
use GridFS, which splits a file into 255 KB chunk documents.

### Validation with `$jsonSchema`

A collection can have a validator, checked on every insert and update:

```python
db.create_collection("customers_v", validator={"$jsonSchema": {
    "bsonType": "object",
    "required": ["name", "email", "address"],
    "properties": {
        "email": {"bsonType": "string", "pattern": "^[^@]+@[^@]+$"},
        "tier": {"enum": ["bronze", "silver", "gold"]},
        ...}}})
```

A failing write raises `WriteError` with code **121** (`DocumentValidationFailure`), and
`errInfo.details` says exactly which rule failed for which field. The lesson flattens it:

```
name: minLength (specified string length was not satisfied)
email: pattern (regular expression did not match)
tier: enum (value was not found in enum)
credit_limit: minimum (comparison failed)
address.country: required
```

Two settings control strictness: `validationLevel` (`strict`: every write; `moderate`: skip
updates to documents that were already invalid) and `validationAction` (`error`: reject;
`warn`: accept and log). Clients with the right privilege can skip it with
`bypass_document_validation=True`.

## Syntax side by side

| Relational ([`../../sql/schemadesign`](../../sql/schemadesign)) | MongoDB |
|---|---|
| `addresses` table with `customer_id` FK | embedded `addresses` array |
| `orders.customer_id REFERENCES customers` | `orders.customer_id` (no enforcement) + index |
| junction table `product_suppliers` | `supplier_ids` array, `$lookup` to resolve |
| materialised view / summary table | computed fields kept up to date on write |
| `CHECK`, `NOT NULL`, column types | `$jsonSchema` validator |
| `ALTER TABLE ADD COLUMN` | nothing: new documents just have the field |

MongoDB has no foreign keys: nothing stops an order pointing at a deleted customer. That
check moves into the application (or a transaction that touches both).

## Run it

```bash
python mongodb/schemadesign/schemadesign.py
DBS=mongodb python -m pytest -q tests -k mongodb_schemadesign
```

## When to embed and when to reference

- Embed when the child is bounded, owned by one parent and read with it.
- Reference when the child is unbounded, shared, updated on its own or read alone.
- Duplicate (extended reference, subset, computed) only fields that change rarely, and
  decide up front how stale a copy may be.
- Validate the fields everything depends on; a validator is cheap insurance against a
  buggy client.

## Common mistakes

- Embedding an ever-growing array (all orders inside the customer): documents approach
  16 MiB and every update rewrites a large document.
- Copying a field without a plan to update the copies.
- Designing tables first and translating them one-to-one into collections: you get
  `$lookup` everywhere and none of the benefits.
- Assuming a validator checks the documents already in the collection: it checks writes.
- Using `$push` without `$slice` for a "latest N" list.
