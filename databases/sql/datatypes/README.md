# Setup and data types: connecting, CREATE TABLE, choosing types

Author: Animesh Kumar Dubey

Every column has a type, and the type decides what the database stores, how it compares,
sorts and rounds, and which mistakes it refuses. Picking types is mostly the same decision
in all four databases (exact decimals for money, a real date type for dates, a length limit
where the business has one), but the names differ and so do a handful of behaviours that
regularly break code moved from one database to another: Oracle storing `''` as `NULL`,
MySQL's `BOOLEAN` being a small integer, SQL Server having no `BOOLEAN` at all, and integer
division giving 3 in some databases and 3.5 in others. This lesson creates a table with a
deliberate type for every column, then shows each of those behaviours running.

| Scripts | [`postgresql.sql`](postgresql.sql) · [`mysql.sql`](mysql.sql) · [`oracle.sql`](oracle.sql) · [`sqlserver.sql`](sqlserver.sql) |
|---|---|
| Uses | its own small tables (`product_catalog`, `payments`, `prices`, `labels`, `feature_flags`) plus `employees` from [`../seed`](../seed) |
| Checked results | [`expected.json`](expected.json); the differences that are the lesson are in [`expected.mysql.json`](expected.mysql.json) and [`expected.oracle.json`](expected.oracle.json); [`expected.sqlserver.json`](expected.sqlserver.json) holds a check only SQL Server runs |

## Connecting

With the containers from `databases/docker-compose.yml` running (`make up`), each database's
own command-line client connects like this. Every client can also be run inside its container
with `docker compose exec <service> ...` if it is not installed locally.

| Database | Client | Connect command |
|---|---|---|
| PostgreSQL 17 | psql | `psql "host=localhost port=5432 dbname=tutorial user=tutorial"` (password `tutorial`) |
| MySQL 8.4 | mysql | `mysql -h 127.0.0.1 -P 3306 -u root -p` (password `tutorial`; use `127.0.0.1`, because `localhost` means the Unix socket to the mysql client) |
| Oracle 23ai Free | SQLcl or SQL*Plus | `sql system/tutorial@//localhost:1521/FREEPDB1` or `sqlplus system/tutorial@//localhost:1521/FREEPDB1` (connect to the pluggable database FREEPDB1, not the container root FREE) |
| SQL Server 2022 | sqlcmd | `sqlcmd -I -S localhost,1433 -U sa -P Tutorial_Pass1 -C` (`-I` turns `QUOTED_IDENTIFIER` on, which filtered indexes and indexed views need and sqlcmd leaves off; `-C` trusts the container's self-signed certificate; the port follows a comma) |

Inside the client, run a file with `\i file.sql` (psql), `SOURCE file.sql` (mysql),
`@file.sql` (SQLcl / SQL*Plus) or `:r file.sql` (sqlcmd), or pass it on the command line
(`psql -f`, `mysql db < file`, `sqlcmd -i`). What a "database" is differs: PostgreSQL has
databases that contain schemas, MySQL calls its schemas databases, Oracle has one schema per
user, and SQL Server has databases that contain schemas (`dbo` by default). The lesson runner
hides this by giving each lesson its own schema, database or user.

## How it works

1. **CREATE TABLE with a type per column.** `product_catalog` uses an identity column for the
   key, a short `VARCHAR` with `UNIQUE` for the SKU, long text, an exact `DECIMAL` price with
   a `CHECK`, a floating-point weight, an integer with `DEFAULT 0`, a boolean, a date and a
   timestamp. Leaving a column out of `INSERT` lets its `DEFAULT` fill it; a column with no
   default becomes `NULL`.
2. **Constraints refuse bad rows**: `NOT NULL`, `CHECK`, `UNIQUE`, and the identity column
   refusing a value you supply (except in MySQL, where `AUTO_INCREMENT` accepts it and jumps).
   Identity numbers are not gap-free: failed inserts and rollbacks use numbers up.
3. **Exact versus approximate.** Ten payments of 0.10 sum to exactly 1 in `DECIMAL`, and to
   0.9999999999999999 in a binary float, so `= 1` is false. Money is always `DECIMAL`/`NUMBER`.
4. **Decimals round on the way in** (`2.345` stored in `DECIMAL(5,2)` is `2.35`) and refuse
   values that do not fit (`1234.5`). Small integer types refuse out-of-range values.
5. **Text length**: `'café'` is 4 characters and 5 UTF-8 bytes. `VARCHAR(5)` allows 5 characters
   in PostgreSQL and MySQL, but 5 **bytes** in SQL Server and in Oracle's plain `VARCHAR2(5)`.
   Too-long text is an error in all four (MySQL needs strict mode, the default).
6. **`''` and `NULL`** are different, except in Oracle (the lesson's first override).
7. **Dates**: adding days, counting days, and adding a month to 31 January (29 February 2024).
8. **Fractional seconds round** when stored in a whole-second type: `23:59:59.999` becomes the
   next midnight. Query a day with `>= day AND < next day`, never `BETWEEN ... 23:59:59.999`.
9. **Time zones**: converting a UTC instant to London (daylight saving applies) and Kolkata.
10. **Booleans** and what each database stores when you give it the number 2.
11. **Implicit conversion**: `'10' < '9'` as text, a quoted number matching an integer
    column, `'7abc'` (an error everywhere except MySQL), and `7 / 2` (the second override).

## Choosing types

| Need | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Whole numbers | `SMALLINT`, `INTEGER`, `BIGINT` | `SMALLINT`, `INT`, `BIGINT` (`UNSIGNED` doubles the positive range) | `NUMBER(p)`; `INTEGER`/`SMALLINT` are just `NUMBER(38)` | `TINYINT` (0 to 255), `SMALLINT`, `INT`, `BIGINT` |
| Money, exact | `NUMERIC(p,s)` | `DECIMAL(p,s)` | `NUMBER(p,s)` | `DECIMAL(p,s)` (avoid `MONEY`) |
| Floating point | `REAL`, `DOUBLE PRECISION` | `FLOAT`, `DOUBLE` | `BINARY_FLOAT`, `BINARY_DOUBLE` (`FLOAT` is a decimal `NUMBER`!) | `REAL`, `FLOAT` |
| Short text | `VARCHAR(n)` (or `TEXT`; same speed) | `VARCHAR(n)` | `VARCHAR2(n CHAR)` | `NVARCHAR(n)`, or `VARCHAR(n)` with a `_UTF8` collation |
| Long text | `TEXT` | `TEXT`, `MEDIUMTEXT`, `LONGTEXT` | `CLOB` | `NVARCHAR(MAX)` |
| Date only | `DATE` | `DATE` | `DATE` (always has a time part too) | `DATE` |
| Date and time | `TIMESTAMP` | `DATETIME(fsp)` | `TIMESTAMP(fsp)` | `DATETIME2(fsp)` |
| An instant (time zone aware) | `TIMESTAMPTZ` (stored as UTC) | `TIMESTAMP` (stored as UTC, 1970 to 2038 only) | `TIMESTAMP WITH TIME ZONE` / `WITH LOCAL TIME ZONE` | `DATETIMEOFFSET` |
| Yes / no | `BOOLEAN` | `BOOLEAN` = `TINYINT(1)`, any number fits | `BOOLEAN` (23ai); before: `NUMBER(1)` + `CHECK` | `BIT` (no `TRUE`/`FALSE` literals) |
| Auto-number | `GENERATED ALWAYS AS IDENTITY` (or `SERIAL`) | `AUTO_INCREMENT` | `GENERATED ALWAYS AS IDENTITY` (12c+) | `IDENTITY(1,1)` |
| Expression default | `DEFAULT CURRENT_DATE` | `DEFAULT (CURRENT_DATE)` (parentheses, 8.0.13+) | `DEFAULT TRUNC(SYSDATE)` (before the constraints) | `DEFAULT CAST(GETDATE() AS DATE)` |

## Syntax side by side

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Characters / bytes | `LENGTH` / `OCTET_LENGTH` | `CHAR_LENGTH` / `LENGTH` (bytes!) | `LENGTH` / `LENGTHB` | `LEN` (ignores trailing spaces) / `DATALENGTH` |
| Next day | `d + 1` | `d + INTERVAL 1 DAY` (`d + 1` is a number) | `d + 1` | `DATEADD(day, 1, d)` |
| Days between | `d2 - d1` | `DATEDIFF(d2, d1)` | `d2 - d1` | `DATEDIFF(day, d1, d2)` (counts boundaries) |
| Add a month | `d + INTERVAL '1 month'` | `d + INTERVAL 1 MONTH` | `ADD_MONTHS(d, 1)` (`+ INTERVAL '1' MONTH` fails on 31 Jan) | `DATEADD(month, 1, d)` |
| UTC to a zone | `tstz AT TIME ZONE 'Europe/London'` on a `TIMESTAMPTZ`; on a plain `TIMESTAMP` it converts the other way, so write `ts AT TIME ZONE 'UTC' AT TIME ZONE 'Europe/London'` | `CONVERT_TZ(ts, 'UTC', 'Europe/London')` (needs the zone tables) | `FROM_TZ(ts, 'UTC') AT TIME ZONE 'Europe/London'` | `dto AT TIME ZONE 'GMT Standard Time'` (Windows names) |
| `''` | empty string | empty string | `NULL` | empty string |
| `7 / 2` | 3 | 3.5000 (`7 DIV 2` is 3) | 3.5 (`TRUNC(7/2)` is 3) | 3 |
| `WHERE int_col = '7abc'` | error | matches 7, warning only | ORA-01722 | error 245 (`TRY_CAST` gives `NULL`) |
| Boolean column given 2 | error | stores 2 | stores `TRUE` | stores 1 |
| `SELECT` without `FROM` | yes | yes | 23ai (`FROM dual` before) | yes |

The expected results are shared except two checks that differ on purpose:
`empty_string` (Oracle says `''` is `NULL`) and `integer_division` (MySQL and Oracle return 3.5).

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=sql/datatypes DB=postgresql      # or mysql, oracle, sqlserver
make check LESSON=sql/datatypes                  # compare all four with the expected results
```

## When to use which type

- Use `DECIMAL`/`NUMERIC`/`NUMBER` for anything that is counted in decimal units and must
  add up exactly: money, quantities with fractions, percentages you store. Use floating point
  for measured values (sensor readings, coordinates, scores) where tiny errors do not matter.
- Use a real `DATE` or timestamp type, never text, for dates: you get validation, date
  arithmetic and correct sorting. Store instants (when something happened) as UTC or in the
  time zone aware type, and convert to local time when you display them.
- Use the smallest integer type that safely fits the future, but do not over-optimise:
  running out of `INT` on a busy key (2.1 billion) is a painful migration, so keys that grow
  forever are often `BIGINT`.
- Add `NOT NULL`, `CHECK` and `UNIQUE` for every rule that must always hold. The database
  enforces them for every program and every manual fix, which application code cannot.

## Common mistakes

- Money in `FLOAT`/`DOUBLE` (or Oracle `FLOAT`, which is decimal but has no scale): totals stop
  matching invoices by a cent.
- Oracle `VARCHAR2(10)` meaning 10 **bytes**: non-English text no longer fits. Write `VARCHAR2(10 CHAR)`.
- SQL Server `VARCHAR(10)` counts bytes too, and without a `_UTF8` collation it turns every character
  outside its code page into `?` without an error. Use `NVARCHAR` and `N'...'` literals.
- Using `''` to mean "no value" in code that must also run on Oracle, where it is `NULL` and
  fails `NOT NULL` and `= ''` comparisons.
- MySQL `LENGTH()` for a character count; SQL Server `LEN()` when trailing spaces matter.
- Day ranges written as `BETWEEN '2025-01-01' AND '2025-01-01 23:59:59.999'`: the end rounds
  to the next midnight in a whole-second or `DATETIME` column. Use `>= start AND < next_day`.
- Fixed offsets (`'+01:00'`) instead of zone names: daylight saving changes are ignored.
- Comparing a text column to a number (`WHERE phone = 123`): MySQL converts every row and
  matches surprising values, the others fail, and in all of them an index on the column is no
  longer used. Compare text to text.
- Expecting `7 / 2` to be 3.5 in PostgreSQL or SQL Server. Cast one side to `DECIMAL` first.
- Relying on identity values being consecutive, or on an explicit id never colliding with a
  later automatic one.
