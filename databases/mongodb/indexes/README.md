# Indexes: single field, compound (ESR), multikey, text, TTL, unique, partial, hidden

Author: Animesh Kumar Dubey

A MongoDB index is a B-tree of a field's values (or several fields' values) pointing at
documents, just like a relational index. Without a usable index, a query reads every
document in the collection: a **COLLSCAN**. With one, it walks only the matching range of
keys: an **IXSCAN**, usually followed by a **FETCH** of the documents. This lesson creates
every common kind of index on the shop and uses `explain()` to show the plan change. Only
the stage names are printed (`FETCH > IXSCAN`), because timings and counts change from run
to run while the plan shape is what you learn from.

| File | [`indexes.py`](indexes.py) |
|---|---|
| Data | the shop's 10 products (with tags and a description) and 24 orders (with a stored `total`) |
| Database | `t_mongodb_indexes` |
| Tests | `tests/unit/test_mongodb_indexes.py`, `tests/integration/test_mongodb_indexes_integration.py`, golden `mongodb-indexes.txt` |

## How it works

### Reading a plan

`cursor.explain()` returns `queryPlanner.winningPlan`, a tree of stages. `plan_stages()`
walks it from the outside in. (When the slot-based engine runs a query, the same tree sits
under `winningPlan.queryPlan`; the helper handles both shapes.) The stages you will meet:

| Stage | Meaning |
|---|---|
| `COLLSCAN` | read every document |
| `IXSCAN` | walk a range of index keys |
| `FETCH` | load the documents the index pointed to |
| `SORT` | an in-memory (blocking) sort: the index could not deliver the order |
| `PROJECTION_COVERED` | the answer came from the index alone (a covered query, no FETCH) |
| `EXPRESS_IXSCAN` | MongoDB 8.0's express path for simple `_id` equality lookups |
| `TEXT_MATCH` | a `$text` query using the text index |

`explain("executionStats")` adds `totalKeysExamined` and `totalDocsExamined`. A good
index makes both close to `nReturned`.

### Kinds of index in the lesson

| Index | Created with | Shows |
|---|---|---|
| single field | `create_index("customer_id")` | COLLSCAN becomes FETCH > IXSCAN |
| compound, ESR | `[("status", 1), ("order_date", -1), ("total", 1)]` | no SORT stage |
| compound, wrong order | `[("status", 1), ("total", 1), ("order_date", -1)]` | FETCH > SORT > IXSCAN |
| covered | the ESR index, projecting only indexed fields | PROJECTION_COVERED > IXSCAN |
| multikey | `create_index("items.product_id")` | `isMultiKey: true`; one key per array element |
| text | `[("name", "text"), ("description", "text")]`, weights 10 and 1 | `$text` search with `textScore` |
| TTL | `create_index("last_seen", expireAfterSeconds=3600)` | the index spec; changed with `collMod` |
| unique | `unique=True`, with a case-insensitive collation | `DuplicateKeyError` 11000 |
| partial | `partialFilterExpression={...}` | used only when the query implies the filter |
| hidden | `collMod` with `{"name": ..., "hidden": True}` | the planner ignores it; unhiding is instant |

### The ESR rule

For a query with equality conditions, a sort and range conditions, order the compound
index keys **Equality, Sort, Range**. The query here is "delivered orders of 200 or more,
newest first":

- `{status, order_date, total}`: inside `status = "delivered"` the keys are already in
  `order_date` order, so the index returns documents in the right order and checks
  `total` on the keys. Plan: `FETCH > IXSCAN`.
- `{status, total, order_date}`: the range on `total` comes first, so the matching keys
  are ordered by total, not by date. MongoDB must collect them and sort in memory.
  Plan: `FETCH > SORT > IXSCAN`.

A compound index also serves queries on any **prefix** of its keys (`status` alone uses the
ESR index), but not on a suffix (`order_date` alone cannot).

### Multikey and parallel arrays

Indexing an array field creates one key per element, so `{"items.product_id": 4}` uses the
index. A compound index may include several fields of the **same** array, but no document
may have arrays in two different indexed fields: inserting one fails with code 171
("cannot index parallel arrays").

### Text indexes

One text index per collection, over one or several string fields. Words are stemmed
(`chairs` finds "Chair") and stop words dropped; there is no partial-word matching
(`board` does not find "Keyboard"). `"standing desk"` in quotes is a phrase, `-lamp`
excludes a word. Sort by `{"$meta": "textScore"}` to rank. For real search features
(fuzzy matching, autocomplete, facets) MongoDB offers Atlas Search instead.

### TTL indexes

A TTL index on a date field deletes a document `expireAfterSeconds` after that date
(`expireAfterSeconds=0` with an `expire_at` field means "delete at this exact time"). A
background **TTL monitor runs every 60 seconds**, so documents usually outlive their expiry
by up to a minute, longer on a busy server. That is why this lesson shows the index
specification instead of waiting for a deletion. TTL indexes must be single-field.

### Unique and partial indexes

A unique index treats a missing field as `null`, so two documents without `loyalty_card`
collide; the index build itself fails if they already exist. A **partial** unique index
(`partialFilterExpression={"loyalty_card": {"$exists": True}}`) enforces uniqueness only
where the field exists. Any partial index is considered only when the query's filter
implies the partial filter (`category: "Electronics"` in the query for an index built
with `{"category": "Electronics"}`).

### Hidden indexes

`collMod` with `hidden: True` makes the planner ignore an index while it is still
maintained (and still enforces uniqueness). It is the safe way to test "can we drop this
index?": unhide it instantly if queries get slower. The `_id` index cannot be hidden.

## Syntax side by side

| | MongoDB | PostgreSQL ([`../../sql/indexes`](../../sql/indexes)) |
|---|---|---|
| create | `create_index([("a", 1), ("b", -1)])` | `CREATE INDEX ON t (a, b DESC)` |
| unique | `unique=True` | `CREATE UNIQUE INDEX` |
| partial | `partialFilterExpression={...}` | `CREATE INDEX ... WHERE ...` |
| array elements | automatic (multikey) | GIN index on an array or `jsonb` |
| full text | `text` index, `$text` | `tsvector` + GIN, `@@` |
| expiry | TTL index | no built-in; a scheduled `DELETE` or partition drop |
| ignore an index | hidden index | no built-in (MySQL 8 has invisible indexes) |
| plan | `explain()` | `EXPLAIN` / `EXPLAIN ANALYZE` |

## Run it

```bash
python mongodb/indexes/indexes.py
DBS=mongodb python -m pytest -q tests -k mongodb_indexes
```

## When to use which

- Index the fields your frequent queries filter and sort on, in ESR order.
- Prefer one compound index that serves several queries through its prefixes over many
  single-field indexes.
- Use partial indexes when queries always target a subset (pending orders, active users):
  smaller and cheaper to maintain.
- Every index costs write time and RAM; check `$indexStats` for indexes nobody uses, hide
  them, then drop them.

## Common mistakes

- Range field before the sort field in a compound index (a blocking SORT on every query).
- Expecting a partial index to serve a query that does not repeat the partial condition.
- A plain unique index on an optional field (all documents without it collide as `null`).
- Waiting for a TTL deletion in a test: it can take over a minute.
- Reading `executionTimeMillis` on a tiny collection as proof: compare plan stages and keys
  examined instead.
- Forgetting that `$regex` uses an index efficiently only for a case-sensitive prefix
  (`^abc`).
