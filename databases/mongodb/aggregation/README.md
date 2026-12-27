# The aggregation pipeline

Author: Animesh Kumar Dubey

`find()` filters and shapes documents; everything else (grouping, joining, reshaping,
bucketing, writing a summary) is an **aggregation pipeline**: a list of stages where each
stage receives the documents produced by the previous one. It reads like a SQL query
written in execution order (`FROM ... WHERE ... GROUP BY ... ORDER BY ... LIMIT`) instead of
`SELECT` first. This lesson answers the questions the SQL aggregate and join lessons answer,
on the same shop data, one stage at a time, and lists the SQL each stage corresponds to.

| File | [`aggregation.py`](aggregation.py) (every pipeline is a function returning a list) |
|---|---|
| Data | the shop as in [`../crud`](../crud): customers, products, orders with embedded items |
| Database | `t_mongodb_aggregation` (also writes `customer_summary` and `monthly_sales`) |
| Tests | `tests/unit/test_mongodb_aggregation.py`, `tests/integration/test_mongodb_aggregation_integration.py`, golden `mongodb-aggregation.txt` |

## How it works

An order total is not stored, so most pipelines start by computing it from the line items:

```python
{"$set": {"total": {"$sum": {"$map": {"input": "$items", "as": "i",
         "in": {"$multiply": ["$$i.quantity", "$$i.unit_price"]}}}}}}
```

`$map` turns each line into `quantity * unit_price`; `$sum` of an array adds it up. `$x`
refers to a field, `$$x` to a variable (`$$i` here, `$$ROOT` for the whole document).

The pipelines in the file, in order:

| Function | Stages | Question |
|---|---|---|
| `count_by_status` | `$group`, `$sort` | orders per status |
| `order_totals` | `$set`, `$project`, `$sort`, `$limit` | each order's line count and total |
| `customer_summary` | `$match`, `$group` with `$sum` `$avg` `$push` `$addToSet` | per customer: orders, revenue, average, ids, statuses |
| `units_per_product` | `$unwind`, `$group` | units sold per product |
| `revenue_by_category` | `$unwind`, `$lookup`, `$group` | revenue per category |
| `top_products` | `$group`, `$sort`, `$limit`, `$lookup` | top 3 products by revenue |
| `customers_with_orders_in` | pipeline `$lookup` with `let` and `$expr` | delivered 2024 orders per customer, zero included |
| `customers_without_orders` | `$lookup`, `$match` on an empty array | the anti-join |
| `dashboard` | `$facet` (with `$sortByCount`) | three summaries in one pass |
| `order_size_buckets` | `$bucket` | orders by total range |
| `count_big_orders` | `$match`, `$count` | how many orders are 500 or more |
| `to_customer_summary` | ... `$out` | write the summary to a collection |
| `merge_monthly_sales` | ... `$merge` | upsert monthly revenue into a collection |

## Syntax side by side

| Stage | SQL equivalent | Notes |
|---|---|---|
| `$match` | `WHERE` (or `HAVING` after a `$group`) | first in the pipeline it can use an index |
| `$group: {_id: "$customer_id", n: {$sum: 1}}` | `GROUP BY customer_id`, `COUNT(*)` | `_id: null` groups everything into one document |
| `$sum` / `$avg` / `$min` / `$max` | `SUM` / `AVG` / `MIN` / `MAX` | `$avg` of integers is a double |
| `$push` / `$addToSet` | `ARRAY_AGG(x)` / `ARRAY_AGG(DISTINCT x)` | `$addToSet` has no defined order |
| `$project` | the `SELECT` list | include `1`, exclude `0`, or compute |
| `$addFields` / `$set` | `SELECT *, expr AS name` | keeps every other field |
| `$unwind: "$items"` | joining `orders` to `order_items` | one output document per array element |
| `$lookup` (localField / foreignField) | `LEFT OUTER JOIN ... ON` | result is an array, empty when nothing matched |
| `$lookup` with `let` + `pipeline` | `LEFT JOIN LATERAL (...)` / correlated subquery | `$expr` compares with the outer `$$vars` |
| `$sort` + `$limit` | `ORDER BY ... LIMIT` | together they become a top-k sort |
| `$facet` | several queries, or `GROUPING SETS` | output is ONE document with an array per facet |
| `$bucket` | `CASE WHEN total < 100 THEN ...` + `GROUP BY` | boundaries are `[lower, upper)` |
| `$sortByCount: "$status"` | `GROUP BY status ORDER BY COUNT(*) DESC` | |
| `$count: "n"` | `SELECT COUNT(*) AS n` | returns no document when nothing matched (SQL returns 0) |
| `$out` | `CREATE TABLE ... AS SELECT` (replacing it) | replaces the target collection |
| `$merge` | `MERGE INTO` / `INSERT ... ON CONFLICT DO UPDATE` | `whenMatched`: replace, merge, keepExisting, fail, or a pipeline |

The SQL versions are in [`../../sql/aggregates`](../../sql/aggregates) and
[`../../sql/joins`](../../sql/joins).

## Run it

```bash
python mongodb/aggregation/aggregation.py
DBS=mongodb python -m pytest -q tests -k mongodb_aggregation
```

## When to use it

- Reports and dashboards over the operational data, where SQL would use `GROUP BY`.
- Reshaping documents for an API without a second round trip.
- Keeping summary collections fresh with `$merge`: run it on a schedule over the months that
  changed, each month complete, and it upserts them. `whenMatched: "replace"` overwrites a
  month with what this run saw, so a run over the new orders only would leave their total as
  the month's total. It also drops fields another job added, such as the `target` of
  `merge_targets`; `whenMatched: "merge"` keeps them. To add increments instead, give
  `whenMatched` a pipeline that adds `$$new` to the stored value, and then never count an order
  twice.
- If the same `$lookup` runs on every page view, reconsider the schema
  ([`../schemadesign`](../schemadesign)): embedding or an extended reference may remove it.

## Common mistakes

- `$match` after `$unwind` or `$group` when it could go first: no index, more work.
- Trusting the order of `$group` output or of `$addToSet` arrays. Sort them.
- `$unwind` on an empty or missing array silently drops the document; use
  `{"path": "$items", "preserveNullAndEmptyArrays": True}` for an outer join.
- Expecting `$count` to return 0.
- `$push` of a whole document per group: the group's result is one document and must stay
  under 16 MiB.
- Expecting `$merge` to remove anything: when every order of a month is cancelled later, the
  month is not in the result any more and its old document stays.
- Using `$out` for an incremental summary: it replaces the whole collection. Use `$merge`.
