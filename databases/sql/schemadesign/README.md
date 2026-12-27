# Schema design: keys, constraints and normalization

Author: Animesh Kumar Dubey

A good schema stores every fact **once**, and lets the database refuse bad data instead of
hoping every application checks it. This lesson starts from one wide "spreadsheet" table of
course enrolments, shows the update anomaly its redundancy causes, then splits it into
normalized tables (1NF, 2NF, 3NF) joined by a many-to-many **junction table**, and protects them
with `PRIMARY KEY`, `FOREIGN KEY` (with `ON DELETE CASCADE` and `SET NULL`), `UNIQUE`, `CHECK`,
`NOT NULL` and `DEFAULT`. Every constraint is then broken on purpose (`-- expect-error`), and
the lesson reads the constraints back from each database's catalog.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | its own tables (`enrolment_sheet`, `advisors`, `courses`, `students`, `enrolments`) |
| Checked results | [`expected.json`](expected.json), identical on all four databases |

## How it works

### Normalization on one example

`enrolment_sheet(student_id, student_name, advisor_name, advisor_phone, course_code,
course_title, credits, grade)` with key `(student_id, course_code)`:

| Normal form | Rule | What breaks it in the sheet |
|---|---|---|
| 1NF | one value per cell, no repeating groups | (the sheet passes: a column like `phones = '555-1, 555-2'` or `course1, course2, course3` would fail) |
| 2NF | every non-key column depends on the **whole** key | `student_name` needs only `student_id`; `course_title`, `credits` need only `course_code` |
| 3NF | no non-key column depends on another non-key column | `advisor_phone` depends on `advisor_name` (student -> advisor -> phone) |

The cost of breaking them is the **update anomaly** (check `update_anomaly`): renaming a course on
one row leaves two titles for the same course. The normalized design:

```
advisors (advisor_id PK identity, advisor_name, phone UNIQUE)
courses  (course_code PK natural, course_title, credits CHECK 1..10)
students (student_id PK, student_name, advisor_id FK -> advisors ON DELETE SET NULL)
enrolments (student_id FK -> students ON DELETE CASCADE,
            course_code FK -> courses (NO ACTION),
            grade CHECK IN ('A'..'F'), status DEFAULT 'active', enrolled_on DEFAULT today,
            PRIMARY KEY (student_id, course_code))           <- the junction table
```

Joining them back returns exactly the original rows (the split is **lossless**, check
`rebuilt_sheet`), and the rename becomes a one-row `UPDATE`.

### Natural versus surrogate keys

- A **natural key** is data the business already uses and that is stable and unique
  (`course_code`). No extra column, readable foreign keys, but painful if it ever changes.
- A **surrogate key** is a meaningless number the database generates (`advisor_id`). It never
  changes, is small and fast to join on; keep the natural candidate unique anyway
  (`UNIQUE (phone)`), or duplicates slip in under different ids.

### Foreign key actions

| `ON DELETE` | Deleting the parent... | Used here for |
|---|---|---|
| `NO ACTION` / `RESTRICT` (default) | is refused while children exist | a course with enrolments |
| `CASCADE` | deletes the children too | a student's enrolments |
| `SET NULL` | keeps the children with a NULL key (column must be nullable) | an advisor leaving |

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Identity column | `INTEGER GENERATED ALWAYS AS IDENTITY` (or `BY DEFAULT`; old: `SERIAL`) | `INT AUTO_INCREMENT` (must be a key) | `NUMBER GENERATED ALWAYS AS IDENTITY` (12c+; old: sequence + trigger) | `INT IDENTITY(1,1)` |
| Insert your own id | refused for `ALWAYS` (`OVERRIDING SYSTEM VALUE` forces it) | accepted, counter jumps past it | refused for `ALWAYS` (ORA-32795) | refused unless `SET IDENTITY_INSERT t ON` |
| Date default | `DEFAULT CURRENT_DATE` | `DEFAULT (CURRENT_DATE)` (expression in parentheses) | `DEFAULT SYSDATE` | `DEFAULT CAST(GETDATE() AS DATE)` (name it: defaults are constraints) |
| `CHECK` enforced | yes | yes since 8.0.16 (earlier: parsed and ignored) | yes | yes |
| `ON DELETE` actions | CASCADE, SET NULL, SET DEFAULT, RESTRICT, NO ACTION | CASCADE, SET NULL, RESTRICT, NO ACTION | CASCADE, SET NULL (no `ON UPDATE` at all) | CASCADE, SET NULL, SET DEFAULT, NO ACTION (refuses "multiple cascade paths") |
| Index on the FK column | you create it | created automatically | you create it | you create it |
| NULLs in a `UNIQUE` column | many allowed (`NULLS NOT DISTINCT` in 15+ to forbid) | many allowed | many allowed (all-NULL keys are not indexed) | **only one** NULL (use a filtered unique index for more) |
| List constraints | `information_schema.table_constraints` (17 also lists NOT NULL as `..._not_null` checks) | `information_schema.table_constraints` (PK is always named `PRIMARY`) | `USER_CONSTRAINTS` (types P, R, U, C; NOT NULL = C with a `SYS_C` name) | `INFORMATION_SCHEMA.TABLE_CONSTRAINTS`, `sys.foreign_keys`, `sys.default_constraints` |
| FK delete rule | `information_schema.referential_constraints.delete_rule` | same (has `referenced_table_name`) | `USER_CONSTRAINTS.delete_rule` | `sys.foreign_keys.delete_referential_action_desc` (`SET_NULL`) |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/schemadesign DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/schemadesign                  # compare all four with expected.json
```

The run prints each expected error, which is a good way to learn how each database words a
constraint violation (ORA-02292 "child record found", MySQL 1451, SQL Server 547...).

## When to use it

- Normalize to 3NF by default for data that is written (OLTP). Denormalize on purpose, and
  later, for read-heavy reporting (see [`../views`](../views) for materialized views), keeping
  the normalized tables as the source of truth.
- Put rules that must always hold in constraints, not only in application code: every
  writer (scripts, other services, a DBA at 2 a.m.) is checked.
- Name every constraint (`pk_`, `fk_`, `uq_`, `ck_`, `df_`): error messages, catalog queries
  and migration scripts become readable.

## Common mistakes

- A surrogate key with no `UNIQUE` on the natural key: the same advisor gets inserted twice.
- `ON DELETE CASCADE` everywhere "to make deletes work": one delete can silently remove far more
  than intended. Cascade only from a parent to rows that cannot exist without it.
- `ON DELETE SET NULL` on a `NOT NULL` column: MySQL (error 1830) and SQL Server (error 1761) refuse
  the table, but PostgreSQL and Oracle create it, and the first delete of a parent fails.
- Forgetting the index on a foreign key column (PostgreSQL, Oracle, SQL Server): deleting a
  parent scans the whole child table, and in Oracle can lock it.
- Relying on `CHECK` in MySQL before 8.0.16, or on a SQL Server `UNIQUE` column for many NULLs.
- Inserting children before parents during a data move: load advisors and courses first.
