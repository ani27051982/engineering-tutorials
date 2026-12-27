# JSON in SQL databases

Author: Animesh Kumar Dubey

All four databases can store JSON documents next to ordinary columns and query inside them,
which is useful for data whose shape varies (product specs, event payloads, settings) or that
arrives as JSON from an API. This lesson stores four product documents, extracts scalar values
(also from nested objects), turns arrays into rows, flattens documents with `JSON_TABLE`, builds
JSON from relational rows and reads it back, changes part of a document, and indexes JSON. The
standard SQL/JSON functions (`JSON_VALUE`, `JSON_QUERY`, `JSON_EXISTS`, `JSON_TABLE`,
`JSON_OBJECT`, `JSON_ARRAYAGG`) are now in all four databases to different degrees, next to each
one's older native operators.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | its own table `product_docs`, plus the shared [`../seed`](../seed) (departments, employees) for building JSON |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

| Step | Checks |
|---|---|
| store four documents; an invalid one is rejected | `-- expect-error` |
| extract name, price, a nested key, a boolean; a missing key is NULL | `extract_scalars`, `json_value_standard` |
| filter on a nested value and on a number inside the document | `nested_filter`, `numeric_filter`, `containment_query` |
| arrays: one row per element with its position, counts, "contains", length | `tags_unnested`, `tag_counts`, `contains_usb`, `array_lengths` |
| `JSON_TABLE` / `OPENJSON WITH`: documents to columns, `NESTED PATH` for arrays | `json_table_rows`, `json_table_nested` |
| build a department document with an array of employees, then read it back into rows | `built_json`, `built_json_roundtrip` |
| change one value, add a key, remove a key | `after_update` |
| index one extracted value and array elements; plans are shown | `-- show:` plans |

**Deterministic checks.** PostgreSQL `jsonb` and MySQL print a document with its keys reordered
(shortest key first) and `"salary": 150000.00`; Oracle prints `150000`; SQL Server keeps the text
and the key order you wrote. Comparing whole documents across databases (or across versions) is
fragile, so every check extracts scalars, and the built documents are shown but not compared.
MySQL's `JSON_ARRAYAGG` has no `ORDER BY`, so even the element order is not defined there.

## Syntax side by side

| | PostgreSQL 17 | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Type | `jsonb` (binary) or `json` (text) | `JSON` (binary) | `JSON` (binary OSON, 21c+); before: `CLOB ... CHECK (doc IS JSON)` | none: `NVARCHAR(MAX)` + `CHECK (ISJSON(doc) = 1)` (native `json` in 2025) |
| Scalar as text | `doc ->> 'name'`, `doc #>> '{stock,qty}'` | `doc ->> '$.name'` | `JSON_VALUE(doc, '$.name')`, `t.doc.name.string()` | `JSON_VALUE(doc, '$.name')` |
| Typed scalar | `(doc->>'price')::numeric`, `JSON_VALUE(... RETURNING int)` (17) | `JSON_VALUE(... RETURNING SIGNED)`, `CAST(... AS DECIMAL)` | `JSON_VALUE(... RETURNING NUMBER)`, `.number()` | `CAST(JSON_VALUE(...) AS DECIMAL(10,2))` |
| Object / array | `doc -> 'stock'` | `doc -> '$.stock'`, `JSON_EXTRACT` | `JSON_QUERY` | `JSON_QUERY` |
| Array to rows | `jsonb_array_elements[_text]` `WITH ORDINALITY` | `JSON_TABLE(doc, '$.tags[*]' ...)` | `JSON_TABLE(doc, '$.tags[*]' ...)` | `OPENJSON(doc, '$.tags')` (`[key]` is 0-based) |
| Documents to columns | `JSON_TABLE` (17), `jsonb_to_recordset` | `JSON_TABLE` | `JSON_TABLE` | `OPENJSON ... WITH (...)` |
| Contains | `doc @> '{"tags":["usb"]}'` | `'usb' MEMBER OF (doc->'$.tags')`, `JSON_CONTAINS` | `JSON_EXISTS(doc, '$.tags[*]?(@ == "usb")')` | `EXISTS (SELECT 1 FROM OPENJSON(...) WHERE value = 'usb')` |
| Array length | `jsonb_array_length` | `JSON_LENGTH` | `'$.tags.size()'` | `(SELECT COUNT(*) FROM OPENJSON(...))` |
| Build | `jsonb_build_object`, `jsonb_agg(... ORDER BY)`, `JSON_OBJECT` | `JSON_OBJECT`, `JSON_ARRAYAGG` (no order) | `JSON_OBJECT('k' VALUE v)`, `JSON_ARRAYAGG(... ORDER BY)` | `FOR JSON PATH`, `JSON_OBJECT('k': v)`, `JSON_ARRAY` (2022) |
| Validate | `text IS JSON [OBJECT]` (16+) | `JSON_VALID`, `JSON_TYPE` | `IS JSON` | `ISJSON(text, OBJECT)` (type argument 2022) |
| Update part | `jsonb_set`, `\|\|`, `-` | `JSON_SET`, `JSON_REPLACE`, `JSON_INSERT`, `JSON_REMOVE` | `JSON_TRANSFORM` (21c+) | `JSON_MODIFY` (NULL removes) |
| Index any key | GIN (`jsonb_ops`, `jsonb_path_ops`) | none | `CREATE SEARCH INDEX ... FOR JSON` (needs Oracle Text) | none in 2022 (`CREATE JSON INDEX` in 2025) |
| Index one value | expression index `((doc->'stock'->>'warehouse'))` | generated column + index, or functional index | function-based index on `JSON_VALUE` | computed column + index |
| Index array elements | GIN | multi-valued index `CAST(doc->'$.tags' AS CHAR(20) ARRAY)` | `CREATE MULTIVALUE INDEX` (21c+) | child table |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/json DB=mysql      # or postgresql, oracle, sqlserver
make check LESSON=sql/json             # compare all four with expected.json
```

The Oracle JSON search index needs Oracle Text, which the slim `gvenzl/oracle-free` image in
`docker-compose.yml` does not install (`ORA-29833: The indextype does not exist`), so the script explains
it instead of creating it.

## When to use it

- Attributes that differ per row (specs of different product types), sparse optional fields,
  payloads you store as received and query occasionally, configuration documents.
- Keep the columns you join, filter and constrain on as real columns: foreign keys, `NOT NULL`,
  `CHECK` and statistics all work better on them. Extract a hot JSON value into a generated or
  computed column and index that.
- If everything is a document and the schema changes constantly, a document database (see
  `databases/mongodb`) may fit better; if every document has the same fields, use columns.

## Common mistakes

- Comparing a JSON number as text: `doc->>'price' > '50'` is a string comparison ('120' < '50').
  Cast, or use a typed `RETURNING`.
- PostgreSQL `json` instead of `jsonb`: no GIN index, no `@>`, re-parsed on every access.
- SQL Server without the `ISJSON` check constraint: anything can be stored, and every query
  pays for parsing the text again.
- An index on a JSON expression that queries spell differently (MySQL collation of `->>` versus
  `CAST(... AS CHAR)`, Oracle `JSON_VALUE` with different `ON ERROR` clauses): the index is
  silently not used. Check the plan.
- Expecting `JSON_ARRAYAGG` order in MySQL, or a default `VARCHAR2(4000)` result in Oracle to
  hold a big array (use `RETURNING CLOB` or `JSON`).
- Lax versus strict paths: a typo in a path returns NULL in lax mode (the default everywhere),
  not an error.
