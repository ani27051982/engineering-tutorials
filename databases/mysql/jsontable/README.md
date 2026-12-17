# JSON_TABLE and multi-valued indexes

Author: Animesh Kumar Dubey

MySQL's `JSON` type stores documents in a binary format and has a rich set of functions, but a
report needs rows and columns. `JSON_TABLE` (MySQL 8.0.4+, from the SQL:2016 standard) turns a
JSON document into a derived table with typed columns, one row per matching path, so JSON can be
joined, filtered, grouped and aggregated like any table. The other half of working with JSON at
scale is indexing arrays: a **multi-valued index** (8.0.17+) stores one index entry per array
element, so "orders tagged office" or "orders that used coupon VIP" no longer scan every
document. The lesson stores web orders as JSON documents and joins them to the seed's products.

| Script | [`mysql.sql`](mysql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (products) plus a `web_orders` table it creates |
| Checked results | [`expected.json`](expected.json); plans are printed with `-- show:` |

## How it works

```sql
SELECT w.web_order_id, j.*
FROM web_orders w,
     JSON_TABLE(w.doc, '$' COLUMNS (
         customer_id INT PATH '$.customer.id',
         channel     VARCHAR(10) PATH '$.channel' DEFAULT '"unknown"' ON EMPTY,
         has_email   INT EXISTS PATH '$.customer.email',
         NESTED PATH '$.items[*]' COLUMNS (
             line_no    FOR ORDINALITY,
             product_id INT PATH '$.product_id',
             qty        INT PATH '$.qty' DEFAULT '1' ON ERROR
         )
     )) AS j;
```

| Part | Meaning |
|---|---|
| row path (`'$'`, `'$.items[*]'`) | one output row per match; `[*]` gives one row per array element |
| `name type PATH '...'` | a scalar value converted to an SQL type |
| `FOR ORDINALITY` | 1, 2, 3 ... within the current array: the original position |
| `EXISTS PATH '...'` | 1 if the path finds something, else 0 |
| `NESTED PATH '...' COLUMNS (...)` | descend into an array; parent columns repeat on every child row |
| `... ON EMPTY` | what to return when the path finds nothing: `NULL` (default), `DEFAULT '<json>'`, `ERROR` |
| `... ON ERROR` | what to return when the value cannot be converted (`"two"` as `INT`): `NULL` (default), `DEFAULT`, `ERROR` |

- `JSON_TABLE` may refer to columns of tables listed before it, so it behaves like a lateral join.
- `NESTED PATH` is an outer join: a document whose array is empty still produces one row with
  `NULL`s. Two sibling `NESTED PATH`s do not multiply: each fills its own rows while the other's
  columns are `NULL` (order 3 with 3 items and 2 coupons gives 5 rows, not 6).
- `DEFAULT` values are written as JSON text: `DEFAULT '"unknown"' ON EMPTY` for a string,
  `DEFAULT '0' ON ERROR` for a number.

### Multi-valued indexes

```sql
CREATE INDEX idx_tags ON web_orders ((CAST(doc -> '$.tags' AS CHAR(20) ARRAY)));
SELECT ... WHERE 'office' MEMBER OF (doc -> '$.tags');                 -- ref on idx_tags
SELECT ... WHERE JSON_CONTAINS(doc -> '$.tags', '["office"]');
SELECT ... WHERE JSON_OVERLAPS(doc -> '$.tags', '["office", "books"]');
```

- The index is a functional index over `CAST(... AS type ARRAY)`; supported types include
  `CHAR(n)`, `BINARY(n)`, `SIGNED`/`UNSIGNED` integers, `DECIMAL`, `DATE`, `TIME`, `DATETIME`.
- Only `MEMBER OF`, `JSON_CONTAINS` and `JSON_OVERLAPS` in `WHERE` can use it, and the expression
  in the query must match the indexed one (`doc -> '$.tags'`).
- The cast is enforced: an element longer than `CHAR(20)` makes the `INSERT` fail.
- One multi-valued key part per index; it can be combined with ordinary columns in a composite index.

## Comparison with the other databases

| | MySQL 8.4 | PostgreSQL | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| JSON to rows | `JSON_TABLE` | `JSON_TABLE` (17+), `jsonb_to_recordset`, `jsonb_array_elements` | `JSON_TABLE` | `OPENJSON(...) WITH (...)` |
| Nested arrays | `NESTED PATH` | `NESTED PATH` | `NESTED PATH` | `CROSS APPLY OPENJSON(...)` again |
| Row numbers | `FOR ORDINALITY` | `FOR ORDINALITY` | `FOR ORDINALITY` | `[key]` column of `OPENJSON` |
| Index array elements | multi-valued index | GIN on `jsonb` | JSON search index, multivalue index (21c+) | none (child table) |
| Element test | `x MEMBER OF (arr)` | `doc @> '{"tags": ["x"]}'` | `JSON_EXISTS(doc, '$.tags?(@ == "x")')` | `EXISTS (SELECT 1 FROM OPENJSON(...))` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=mysql/jsontable DB=mysql
make check LESSON=mysql/jsontable
```

## When to use it

- Reporting on JSON that arrives from APIs or event streams without first copying it into tables.
- Passing a list of values from the application as one JSON parameter and joining it.
- Tags, categories, coupons and other small arrays searched by membership: a multi-valued index.
- If the same fields are queried all the time, extract them into real columns (or generated
  columns with ordinary indexes) instead.

## Common mistakes

- Expecting two sibling `NESTED PATH`s to produce every combination.
- Writing `DEFAULT 'unknown' ON EMPTY`: the default must be valid JSON text, `'"unknown"'`.
- Forgetting that a conversion failure gives `NULL` silently unless `ERROR ON ERROR` is specified.
- Indexing `doc -> '$.tags'` and querying `JSON_EXTRACT(doc, '$.tags[0]') = 'x'`: only the three
  array operators can use a multi-valued index.
- Choosing a `CHAR(n)` that is too short for the real data: inserts start failing.
