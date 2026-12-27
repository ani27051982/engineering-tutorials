# jsonb: operators, updates, SQL/JSON path and GIN indexes

Author: Animesh Kumar Dubey

PostgreSQL has two JSON types. `json` stores the text exactly as it arrived and re-parses
it on every access. `jsonb` parses once and stores a binary tree: duplicate keys are
removed (the last one wins), keys are sorted, whitespace is gone, and operators navigate
the tree directly. `jsonb` also has equality, containment and GIN index support, so it is
the type to use whenever you query a document rather than just store and return it. This
lesson gives every product in the shared seed a small specification document and works
through reading, filtering, expanding, building, updating and indexing it.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) plus a `product_specs` table it creates |
| Checked results | [`expected.json`](expected.json) |

## How it works

| Operator / function | Returns | Meaning |
|---|---|---|
| `doc -> 'key'`, `doc -> 0` | jsonb | member of an object, element of an array (0-based) |
| `doc ->> 'key'` | text | the same, as text (for output and comparisons) |
| `doc #> '{a,b}'`, `doc #>> '{a,b}'` | jsonb / text | follow a path given as a text array |
| `doc @> '{"k": ["v"]}'` | boolean | the document contains this fragment (nested, array members too) |
| `doc ? 'k'`, `?| array`, `?& array` | boolean | key (or top-level string element) exists; any of; all of |
| `jsonb_set(doc, path, value, create_if_missing)` | jsonb | replace or add the value at a path |
| `jsonb_insert(doc, path, value, after)` | jsonb | insert into an array before (or after) a position |
| `doc || doc`, `doc - 'k'` | jsonb | merge top-level keys (right wins), remove a key |
| `jsonb_path_query`, `jsonb_path_exists`, `@?`, `@@` | rows / boolean | SQL/JSON path language (SQL:2016) |

- Navigation never fails on a missing key: the result is `NULL`. That is convenient, but it
  also means a typo in a key name silently returns nothing.
- `->>` always returns text. Comparing it with a number compares strings (`'30' > '200'`),
  so cast first: `(spec ->> 'pages')::int`.
- `jsonb` values are immutable. `jsonb_set` builds a new document, and the `UPDATE` writes a
  new row version holding the whole document. Large documents that change often are better
  split into columns or a child table.
- `jsonb_set(..., create_if_missing => true)` creates only the last step of the path. If the
  parent object is missing, nothing happens and no error is raised.
- SQL/JSON path runs in lax mode by default (arrays are unwrapped, missing keys yield no
  match). `strict` mode raises an error on a structural mismatch, which helps validate data.

### Indexing

| Index | Serves | Size and speed |
|---|---|---|
| `USING gin (spec)` (operator class `jsonb_ops`, the default) | `@>`, `?`, `?|`, `?&`, `@?`, `@@` | one entry per key and per value: larger |
| `USING gin (spec jsonb_path_ops)` | `@>`, `@?`, `@@` only | one hash per path-to-value: smaller and faster for containment |
| `USING btree ((spec ->> 'brand'))` | `=`, ranges, `ORDER BY` on that one key | an ordinary expression index |

For `@?` and `@@` a GIN index finds only equality conditions (`$.battery_hours == 30`). A range
(`$.battery_hours >= 24`) has nothing to look up, and PostgreSQL reads the whole table; use a B-tree
expression index on that key instead.

The lesson shows the plans (`-- show:` lines, printed in run mode): a key-exists query falls
back to a sequential scan when only the `jsonb_path_ops` index exists, and uses the index once
the default one is created again. The tiny table would always be scanned, so the script sets
`enable_seqscan = off` to make the planner reveal which index could be used.

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Binary JSON type | `jsonb` | `JSON` | `JSON` (OSON format) | none: store in `NVARCHAR(MAX)` |
| Read a scalar | `doc ->> 'k'` | `doc ->> '$.k'` | `JSON_VALUE(doc, '$.k')` or `t.doc.k` | `JSON_VALUE(doc, '$.k')` |
| Containment | `doc @> '{"k": 1}'` | `JSON_CONTAINS(doc, '1', '$.k')` | `JSON_EXISTS(doc, '$?(@.k == 1)')` | `JSON_VALUE(...) = ...` |
| Update in place | `jsonb_set`, `jsonb_insert`, `||`, `-` | `JSON_SET`, `JSON_INSERT`, `JSON_REMOVE` | `JSON_TRANSFORM` | `JSON_MODIFY` |
| Path language | SQL/JSON path | MySQL path (`$.a[0]`) | SQL/JSON path | SQL/JSON path subset |
| Index whole document | GIN | multi-valued index (arrays only) | JSON search index | none |
| Index one key | expression index | functional index or generated column | function-based index | computed column + index |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/jsonb DB=postgresql
make check LESSON=postgresql/jsonb
```

## When to use it

- Attributes that differ per row (product specifications, settings, event payloads) where a
  column per attribute would be mostly NULL.
- Data received as JSON that you mostly store and return, but sometimes filter on.
- Keep relational columns for anything you join on, enforce constraints on, or update often.

## Common mistakes

- Using `json` instead of `jsonb`, then finding there is no equality operator and no GIN index.
- Comparing `->>` text with a number without a cast.
- Creating a `jsonb_path_ops` index and expecting it to speed up `?` (key exists).
- Indexing the whole document with GIN when every query is `spec ->> 'brand' = ...`: a B-tree
  expression index on that one key is smaller and faster.
- Expecting `jsonb_set` to create missing parent objects.
- Writing `spec -> 'warranty' -> 'years' = 3`: the left side is jsonb, so compare with
  `'3'::jsonb`, or use `->>` and cast.
