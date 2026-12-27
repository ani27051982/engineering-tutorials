# Window functions: $setWindowFields

Author: Animesh Kumar Dubey

`$setWindowFields` (MongoDB 5.0+) is the aggregation stage behind SQL's `OVER (...)`. Like
a SQL window function it adds a value computed over neighbouring documents (a rank, a
running total, the previous row's value) to **every** document, instead of collapsing them
into one per group the way `$group` does. The same three ideas carry over from SQL:
**partition** the documents, **sort** each partition, and pick a **window** (a frame) of
documents around the current one. This lesson repeats the SQL window examples on the
shop's orders and the two regions' daily sales, so you can put the two side by side with
[`../../sql/ranking`](../../sql/ranking) and [`../../sql/windowpatterns`](../../sql/windowpatterns).

| File | [`windowfunctions.py`](windowfunctions.py) |
|---|---|
| Data | the 24 orders (with a stored `total`) and `daily_sales`: North (no sales on 4, 5, 9 January) and South, 1 to 14 January 2025 |
| Database | `t_mongodb_windowfunctions` |
| Tests | `tests/unit/test_mongodb_windowfunctions.py`, `tests/integration/test_mongodb_windowfunctions_integration.py`, golden `mongodb-windowfunctions.txt` |

## How it works

```python
{"$setWindowFields": {
    "partitionBy": "$region",                     # PARTITION BY region
    "sortBy": {"sale_date": 1},                   # ORDER BY sale_date
    "output": {
        "running": {"$sum": "$amount",
                    "window": {"documents": ["unbounded", "current"]}},   # ROWS UNBOUNDED PRECEDING
        "prev": {"$shift": {"output": "$amount", "by": -1, "default": None}},  # LAG(amount)
    }}}
```

### Ranking

Customers by number of (not cancelled) orders: Acme 5, Bharat 4, six customers with 2,
Delta 1.

| customer | orders | `$rank` | `$denseRank` | `$documentNumber` |
|---|---|---|---|---|
| 1 Acme Retail | 5 | 1 | 1 | 1 |
| 2 Bharat Traders | 4 | 2 | 2 | 2 |
| 3 Cedar Books | 2 | 3 | 3 | 3 |
| 5 ... 9 (five more) | 2 | 3 | 3 | 4 to 8 |
| 4 Delta Foods | 1 | **9** | **4** | 9 |

The rank operators accept **exactly one** `sortBy` field (a second one is an error). For a
deterministic `ROW_NUMBER() OVER (ORDER BY orders DESC, _id)`, `row_number()` sorts by one
composite field `{orders: ..., neg_id: -_id}`: embedded documents compare field by field,
so a descending sort on it orders by orders descending, then `_id` ascending.

"Biggest order per customer" ranks inside each customer (`partitionBy: "$customer_id"`)
and keeps `rank == 1` with an ordinary `$match` after the stage. Acme's three orders of 200
all get rank 1. For "top N per group" without ties, `$topN` inside `$group` (5.2+) is
shorter and does take several sort fields.

### Documents windows versus range windows

`{"documents": [-2, 0]}` is "this row and the two before it". `{"range": [-2, 0], "unit":
"day"}` is "rows whose date is within two days before this one". North has no sales on 4
and 5 January, so on the 6th:

| | rows in the window | sum |
|---|---|---|
| documents `[-2, 0]` | 2nd, 3rd, 6th | 395 |
| range `[-2, 0]` days | 6th only (4th and 5th do not exist) | 150 |

Window bounds: `"unbounded"`, `"current"`, or an integer offset; range windows need a
numeric or date `sortBy`, and `unit` for dates.

### LAG, LEAD and moving averages

`$shift` with `by: -1` is `LAG`, `by: 1` is `LEAD`; `default` is used past the edge of the
partition. A 3-row moving average is `$avg` with `{"documents": [-2, 0]}`, a centred one
`[-1, 1]`. Window outputs must be window operators, so rounding and the day-over-day change
happen in a `$set` after the stage. An accumulator **without** a window covers the whole
partition (`customer_total`), which is how `pct_of_customer` is computed.

### Filling gaps

`$densify` (5.1+) inserts documents for the missing days and `$fill` (5.3+) fills their
values (`locf`: last observation carried forward, or `linear`). In SQL this needs a
calendar table or `generate_series` and a `LAG ... IGNORE NULLS` style trick.

## Syntax side by side

| SQL | MongoDB |
|---|---|
| `ROW_NUMBER() OVER (ORDER BY x)` | `{"$documentNumber": {}}` with `sortBy: {x: 1}` |
| `RANK()` / `DENSE_RANK()` | `{"$rank": {}}` / `{"$denseRank": {}}` |
| `PARTITION BY a` | `partitionBy: "$a"` (any expression) |
| `ROWS BETWEEN 2 PRECEDING AND CURRENT ROW` | `window: {documents: [-2, 0]}` |
| `RANGE BETWEEN INTERVAL '2 days' PRECEDING AND CURRENT ROW` | `window: {range: [-2, 0], unit: "day"}` |
| `ROWS UNBOUNDED PRECEDING` | `window: {documents: ["unbounded", "current"]}` |
| `LAG(x, 1, d)` / `LEAD(x)` | `{"$shift": {"output": "$x", "by": -1, "default": d}}` / `by: 1` |
| `SUM(x) OVER (PARTITION BY a)` | `{"$sum": "$x"}` with no window |
| `FIRST_VALUE` / `LAST_VALUE` | `$first` / `$last` with a window |
| `COUNT(*) OVER (...)` | `{"$count": {}}` |
| `NTILE`, `PERCENT_RANK`, `CUME_DIST` | no operator: compute from `$documentNumber` or `$rank` and `$count` |
| filter on a window value (CTE + `WHERE`) | `$match` after `$setWindowFields` |
| `ORDER BY a, b` in a ranking function | one composite sort field |

## Run it

```bash
python mongodb/windowfunctions/windowfunctions.py
DBS=mongodb python -m pytest -q tests -k mongodb_windowfunctions
```

## When to use it

- Running totals, moving averages, period-over-period change, ranks within groups.
- Instead of a self-`$lookup` to "the previous order": `$shift` reads the neighbour in
  the same pass.
- With time series, together with `$densify` and `$fill` for missing points.

## Common mistakes

- Two fields in `sortBy` with `$rank` / `$denseRank` / `$documentNumber` (rejected).
- Expecting a documents window to mean "last 3 days" when days can be missing.
- `$sum` without a window when a running total was meant (you get the partition total).
- Relying on a `$sort` before the stage to order ties: `$setWindowFields` sorts by
  `sortBy` only.
- Forgetting `partitionBy`, so the window runs across regions or customers.
