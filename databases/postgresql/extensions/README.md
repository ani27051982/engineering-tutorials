# Extensions: CREATE EXTENSION, pg_trgm fuzzy search and pgcrypto

Author: Animesh Kumar Dubey

Much of PostgreSQL's reputation comes from extensions: packages of types, functions,
operators and even index methods that plug into the server. pgvector, PostGIS, TimescaleDB
and Citus are all extensions. An extension's files must be present on the server (installed
with the operating system package or baked into the Docker image); `CREATE EXTENSION` then
installs its objects into one database, and `DROP EXTENSION` removes them all again. This
lesson lists what the tutorial's image offers, installs `pg_trgm` for typo-tolerant search
with a trigram index, and `pgcrypto` for hashing, password storage and encryption.

| Script | [`postgresql.sql`](postgresql.sql) |
|---|---|
| Uses | the shared sample data in [`../../sql/seed`](../../sql/seed) (products) plus an `app_users` table it creates |
| Checked results | [`expected.json`](expected.json); the full list of available extensions and their versions is printed with `-- show:` |

## How it works

```sql
SELECT name, default_version, installed_version FROM pg_available_extensions;  -- on the server
CREATE EXTENSION pg_trgm;                        -- into the first schema of search_path
CREATE EXTENSION IF NOT EXISTS pgcrypto SCHEMA extensions;   -- the usual production form
ALTER EXTENSION vector UPDATE;                   -- after installing newer files
DROP EXTENSION pg_trgm CASCADE;                  -- also drops objects that use it
```

- An extension belongs to one database and can be installed once per database, in one schema.
  Users in other schemas reach it through `search_path` (or schema-qualified names). Many teams
  put all extensions in a dedicated `extensions` schema that is on everyone's `search_path`.
- Because of that one-per-database rule, the lesson drops both extensions again at the end, so
  other schemas in the tutorial database can still create them.
- Every object it creates is recorded as a member (`pg_depend` type `e`); that is how
  `DROP EXTENSION` and `pg_dump` know what belongs to it.
- Installing needs superuser, except for extensions marked trusted (`pg_trgm`, `pgcrypto`,
  `hstore`, `citext` and others), which a user with `CREATE` on the database may install.
- Some extensions also need a server setting: `pg_stat_statements` must be listed in
  `shared_preload_libraries` and the server restarted before it collects anything.

### What the pgvector/pgvector:pg17 image contains

The image is the official `postgres` image plus pgvector, so it offers the standard contrib
modules and `vector`: amcheck, autoinc, bloom, btree_gin, btree_gist, citext, cube, dblink,
dict_int, dict_xsyn, earthdistance, file_fdw, fuzzystrmatch, hstore, insert_username, intagg,
intarray, isn, lo, ltree, moddatetime, pageinspect, pg_buffercache, pg_freespacemap, pg_prewarm,
pg_stat_statements, pg_surgery, pg_trgm, pg_visibility, pg_walinspect, pgcrypto, pgrowlocks,
pgstattuple, plpgsql (always installed), postgres_fdw, refint, seg, sslinfo, tablefunc, tcn,
tsm_system_rows, tsm_system_time, unaccent, uuid-ossp, vector and xml2. PostGIS, TimescaleDB and
Citus are not included; they have their own images. The lesson checks a few of these names.

### pg_trgm

A trigram is three consecutive characters; `show_trgm('desk')` returns `{"  d"," de",des,esk,"sk "}`
(words are padded with two spaces in front and one behind). Two strings are similar when they
share many trigrams.

| Function / operator | Meaning |
|---|---|
| `similarity(a, b)` | shared trigrams / all distinct trigrams, 0 to 1 |
| `a % b` | similarity above `pg_trgm.similarity_threshold` (0.3) |
| `word_similarity(a, b)`, `a <% b` | best match of `a` against any part of `b` (threshold 0.6) |
| `a <-> b` | distance = 1 - similarity, for `ORDER BY ... LIMIT` with a GiST index |
| `USING gin (col gin_trgm_ops)` | makes `%`, `LIKE`/`ILIKE '%x%'` and `~` regular expressions indexable |

### pgcrypto

| Function | Use |
|---|---|
| `digest(data, 'sha256')`, `hmac(data, key, 'sha256')` | checksums, signatures, deterministic hashes |
| `crypt(password, gen_salt('bf', 12))` | password storage with bcrypt; 12 is the cost (each step doubles the work; the lesson uses 8 to stay fast); verify with `hash = crypt(attempt, hash)` |
| `pgp_sym_encrypt` / `pgp_sym_decrypt` | encrypt a value with a key (OpenPGP format) |
| `gen_random_uuid()` | built into the core server since PostgreSQL 13; pgcrypto's copy remains for older code |

## Comparison with the other databases

| | PostgreSQL | MySQL 8.4 | Oracle 23ai | SQL Server 2022 |
|---|---|---|---|---|
| Plug-in model | `CREATE EXTENSION` per database | server plugins and components (`INSTALL PLUGIN`, `INSTALL COMPONENT`) | options and features of the edition; no user extensions | none; CLR assemblies for custom code |
| Fuzzy text search | `pg_trgm` | `SOUNDEX`, full-text n-gram parser | Oracle Text fuzzy search, `UTL_MATCH` | `SOUNDEX`, `DIFFERENCE`, full-text search |
| Hashing | `pgcrypto` (`digest`, `hmac`), core `sha256()` | `SHA2()`, `MD5()` | `STANDARD_HASH`, `DBMS_CRYPTO` | `HASHBYTES` |
| Random UUID | `gen_random_uuid()` | `UUID()` (version 1, time-based) | `SYS_GUID()` (RAW, not an RFC UUID) | `NEWID()` |

## Run it

From `databases/` with the databases running (`make up`):

```bash
make run LESSON=postgresql/extensions DB=postgresql
make check LESSON=postgresql/extensions
```

## When to use them

- `pg_trgm`: search boxes that must survive typos, `LIKE '%term%'` on large tables, finding
  near-duplicate names.
- `pgcrypto`: password hashes in the database, HMAC signatures, encrypting a few sensitive
  columns. For whole-database encryption at rest, use disk or cloud storage encryption instead.
- Before adding any extension in production, check that your managed service (RDS, Cloud SQL,
  Azure) supports it; each publishes an allow list.

## Common mistakes

- Running `CREATE EXTENSION` in one database and expecting it in another: extensions are per database.
- Installing into a schema that is not on the application's `search_path`, then getting
  "function similarity(text, unknown) does not exist".
- Hashing passwords with `digest()` or `md5()`: use `crypt()` with bcrypt, or hash in the application.
- Forgetting `shared_preload_libraries` for `pg_stat_statements`, so it installs but stays empty.
- Dropping an extension with `CASCADE` without checking what depends on it (indexes, columns, views).
