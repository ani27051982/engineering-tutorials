# MERGE: OUTPUT $action, the known pitfalls, and UPDATE + INSERT

Author: Animesh Kumar Dubey

SQL Server's `MERGE` synchronises a target table with a source in one statement: update the
rows that match, insert the new ones and, with `WHEN NOT MATCHED BY SOURCE`, delete the
target rows the source no longer has. `OUTPUT $action` reports what happened to every row.
It is powerful and it has a well-known list of traps: a filter in the wrong place deletes
far too much, duplicate source rows make it fail, and without `HOLDLOCK` it is not safe
against concurrent upserts. Many teams use plain `UPDATE` + `INSERT` for upserts instead;
this lesson shows both.

| Script | [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (products) plus a supplier feed |
| Checked results | [`expected.json`](expected.json) |

## How it works

```sql
MERGE INTO price_list AS t
USING supplier_feed AS s
   ON t.product_id = s.product_id
WHEN MATCHED AND EXISTS (SELECT s.unit_price, s.note EXCEPT SELECT t.unit_price, t.note) THEN
    UPDATE SET t.unit_price = s.unit_price, t.note = s.note
WHEN NOT MATCHED BY TARGET THEN
    INSERT (product_id, category, unit_price, note) VALUES (...)
WHEN NOT MATCHED BY SOURCE AND t.category = 'Electronics' THEN
    DELETE
OUTPUT $action, inserted.product_id, deleted.unit_price, inserted.unit_price
INTO price_audit (action, product_id, old_price, new_price);   -- the semicolon is required
```

- `$action` is `INSERT`, `UPDATE` or `DELETE`; `inserted.*` holds new values, `deleted.*` old
  ones. `OUTPUT ... INTO` a table or table variable, or straight back to the client.
- `EXISTS (SELECT source EXCEPT SELECT target)` is a `NULL`-safe "something changed" test:
  `EXCEPT` treats `NULL`s as equal, `<>` does not.
- `@@ROWCOUNT` after `MERGE` is the total of all actions.
- **Filtering the target.** Putting `AND t.category = 'Home'` in `ON` does not limit the
  target: every other row simply does not match, and `WHEN NOT MATCHED BY SOURCE THEN
  DELETE` deletes them all (10 rows touched in the lesson instead of 6). Filter the target
  with a CTE and `MERGE INTO` the CTE.
- **Duplicate source keys** raise error 8672: deduplicate the source first.
- **Race conditions.** Under `READ COMMITTED`, two sessions upserting the same new key can
  both see "not matched" and both insert; one fails with a key violation. Single-row
  upserts need `MERGE INTO t WITH (HOLDLOCK)` (serializable range locks on the searched key).
- **The alternative.** In one transaction: `UPDATE t WITH (UPDLOCK, SERIALIZABLE) ... WHERE
  key = @k; IF @@ROWCOUNT = 0 INSERT ...`. The lock on the key (or the gap where it would be)
  keeps other sessions out between the two statements.

## Syntax side by side

| | SQL Server | PostgreSQL 17 | MySQL 8.4 | Oracle |
|---|---|---|---|---|
| `MERGE` | yes | yes (15+) | no | yes |
| Delete target rows missing from the source | `WHEN NOT MATCHED BY SOURCE` | `WHEN NOT MATCHED BY SOURCE` (17) | n/a | no (only `DELETE WHERE` on matched rows) |
| Per-row result | `OUTPUT $action, inserted.*, deleted.*` | `RETURNING merge_action(), *` (17) | n/a | `RETURNING ... INTO` in PL/SQL (23ai), without the action |
| Safe single-row upsert | `WITH (HOLDLOCK)` or `UPDATE` + `INSERT` under `SERIALIZABLE` | `INSERT ... ON CONFLICT DO UPDATE` (atomic) | `INSERT ... ON DUPLICATE KEY UPDATE` (atomic) | `MERGE` + retry on `ORA-00001` |
| Statement terminator | required (error 10713) | optional | n/a | optional |

The Oracle version, with `DELETE WHERE` and error logging, is [`../../oracle/merge`](../../oracle/merge).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sqlserver/merge DB=sqlserver
make check LESSON=sqlserver/merge
```

## When to use it

- Synchronising a whole table from a staging table or feed, with `OUTPUT` into an audit table.
- Slowly changing dimensions in a warehouse load.
- For single-row upserts from an application, prefer `UPDATE` + `INSERT` in a short
  serializable transaction, or `MERGE ... WITH (HOLDLOCK)`.

## Common mistakes

- Filtering the target in `ON` together with `WHEN NOT MATCHED BY SOURCE THEN DELETE`.
- Duplicate keys in the source (error 8672).
- Upsert `MERGE` without `HOLDLOCK` under concurrency.
- Updating every matched row even when nothing changed, or testing changes with `<>` on
  nullable columns.
- Forgetting the final semicolon (error 10713), or a trigger written for one action per
  statement (a `MERGE` fires the insert, update and delete triggers in one statement).
