# Arrays: array columns, ANY/ALL, unnest, array_agg and GIN indexes

Author: Animesh Kumar Dubey

In PostgreSQL every type has an array type (`text[]`, `integer[]`, even `jsonb[]`), and an
array is a single value. It can be stored in a column, passed as one parameter, returned by
a query and compared as a whole. Arrays are handy for small ordered lists that belong to a
row, such as tags or a handful of scores, and for passing a list of ids from application
code (`WHERE id = ANY($1)`). This lesson adds a `product_tags` table with a `text[]` and an
`integer[]` column and covers reading, searching, expanding, aggregating, changing and
indexing arrays.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) plus a `product_tags` table it creates |
| Checked results | [`expected.json`](expected.json) |

## How it works

| Expression | Meaning |
|---|---|
| `'{a,b}'`, `ARRAY['a','b']` | array literal and constructor (an empty one needs a cast: `ARRAY[]::int[]`) |
| `a[1]`, `a[2:3]` | element (1-based) and slice; out of range gives `NULL` or `{}` |
| `cardinality(a)`, `array_length(a, 1)` | element count; `array_length` is `NULL` for an empty array |
| `x = ANY (a)`, `x op ALL (a)` | true if any element / every element satisfies the comparison |
| `unnest(a) WITH ORDINALITY` | one row per element, plus its position |
| `array_agg(x ORDER BY y)` | rows back into an array, in a stated order |
| `a @> b`, `a <@ b`, `a && b` | contains, is contained by, overlaps (order and duplicates ignored) |
| `array_append`, `array_remove`, `array_replace`, `||`, `array_position` | change and search |

- `ALL` over an empty array is true and `ANY` over an empty array is false, which is
  logically right but surprises people filtering on "all ratings at least 4".
- A `NULL` element turns `x <> ALL (a)` into `NULL`, the same trap as `NOT IN` with a `NULL`.
- `unnest` with several arguments zips arrays side by side and pads the shorter ones with
  `NULL`. Set-returning functions in `FROM` are implicitly `LATERAL`, so they can use
  columns of tables listed before them.
- Multidimensional arrays must be rectangular; `array_dims` shows their bounds.

### Indexing

A GIN index on an array column stores one entry per distinct element and serves `@>`, `<@`,
`&&` and `=`. It cannot serve `'x' = ANY (tags)`, because `ANY` is evaluated per row; rewrite
that as `tags @> ARRAY['x']`. The lesson prints both plans (`-- show:`).

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Array column type | `type[]` | none (use a JSON array) | `VARRAY` / nested table types, or a JSON array | none |
| Is one of | `x = ANY (arr)` | `x MEMBER OF (json_arr)` | `x MEMBER OF nested_table` | `x IN (SELECT value FROM OPENJSON(...))` |
| Expand to rows | `unnest` | `JSON_TABLE` | `TABLE(collection)` | `OPENJSON`, `STRING_SPLIT` |
| Rows to a list | `array_agg` | `JSON_ARRAYAGG` | `COLLECT`, `JSON_ARRAYAGG` | `STRING_AGG`, `FOR JSON` |
| Index the elements | GIN | multi-valued index | no direct equivalent (index a child table) | no direct equivalent |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/arrays DB=postgresql
make check LESSON=postgresql/arrays
```

## Trade-offs

- Use an array when the list is small, read and written with its row, and its elements need
  no constraints of their own.
- Use a child table when elements need foreign keys, uniqueness, their own attributes, or
  are added and removed one at a time by concurrent users: every array change rewrites the
  whole value and locks the whole row.
- Passing a list of ids as one array parameter (`= ANY($1)`) keeps one prepared statement
  instead of building `IN (...)` lists of different lengths.

## Common mistakes

- Assuming subscripts start at 0.
- Testing `array_length(a, 1) = 0` for "empty": it is `NULL`. Use `cardinality(a) = 0`.
- `array_agg` without `ORDER BY` and then relying on the element order.
- Creating a GIN index and querying with `= ANY`, which cannot use it.
- Forgetting that `ALL` is true on an empty array.
