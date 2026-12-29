# NestJS 11: the API behind the frontend lessons

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--nestjs-v11.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml) [![postgresql coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nestjs-databases--nestjs-v11-postgresql.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nestjs-databases.yml) [![mysql coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nestjs-databases--nestjs-v11-mysql.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nestjs-databases.yml) [![oracle coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nestjs-databases--nestjs-v11-oracle.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nestjs-databases.yml) [![sqlserver coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nestjs-databases--nestjs-v11-sqlserver.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nestjs-databases.yml)

NestJS 11.0.0 was released on 16 January 2025 (this folder pins **11.2.14**).
Headline changes: **Express 5** by default (new route syntax),
**JSON logging** in `ConsoleLogger`, **cache-manager v6+ with Keyv**, faster
startup through new module keys, termination hooks in reverse order, and
**Node.js 20** as the minimum. `ParseDatePipe`, which first shipped in a late
10.4 patch, is used here for the first time.

This project is the backend the Angular, React and Next.js lessons stand in
for: the same products, orders and demo account, the same shared logic, and
exactly the API in [`../../contracts/api.md`](../../contracts/api.md) (plus
an optional `from` date on `GET /api/orders`).

## How to run

Node.js **22** (`.nvmrc`; `nvm use`).

```bash
make install        # npm ci
make build          # nest build: SWC compiles, tsc type-checks
make test           # unit + integration + regression
make test-e2e       # supertest over HTTP, every route in api.md
make dev            # nest start --watch on http://localhost:3000
make db-demo DB=postgres   # TypeORM example on a real database (see Databases)
make test-db DB=postgres   # the API's e2e checks on PostgreSQL, MySQL, Oracle or SQL Server
npm run start:prod  # the built app: node dist/main.js
LOG_FORMAT=json npm run start:prod   # the same, logging one JSON object per line
```

Configuration (environment or a `.env` file, see `.env.example`):
`PORT` (default 3000), `JWT_SECRET` (default `dev-only-secret`, local use
only: with `NODE_ENV=production` the app refuses to start on it), `DATA_DIR` (default `./data`), `LOG_FORMAT` (`json` for JSON logs),
`DB_TYPE` (default `sqljs`; `postgres`, `mysql`, `oracle`, `mssql`, see
[Databases](#databases)) and the connection settings for each database.

### Calling it with curl

```bash
curl -s localhost:3000/api/health
curl -s 'localhost:3000/api/products?search=set&sort=price-asc'
TOKEN=$(curl -s localhost:3000/api/auth/login -H 'content-type: application/json' \
  -d '{"email":"demo@example.com","password":"Passw0rd!"}' | node -pe 'JSON.parse(fs.readFileSync(0)).accessToken')
curl -s localhost:3000/api/auth/me -H "Authorization: Bearer $TOKEN"
curl -s localhost:3000/api/todos -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' -d '{"title":"Learn Nest"}'
curl -s 'localhost:3000/api/orders?status=paid&from=2026-11-20' -H "Authorization: Bearer $TOKEN"
curl -s localhost:3000/api/whats-new/docs/guide/getting-started
curl -s localhost:3000/graphql -H 'content-type: application/json' -d '{"query":"{ categories }"}'
```

## How it pairs with the frontend lessons

| Frontend screen | What the SPA does on its own | The API that replaces it here |
|---|---|---|
| Catalogue | fetches `api/products.json`, runs `filterProducts` in the browser | `GET /api/products?search=&category=&sort=` runs the same `filterProducts` on the server; also `/graphql` |
| Sign-in | a fake auth service checks `validateLogin` and `authenticate` | `POST /api/auth/login`: the DTO calls `validateLogin`, the service calls `authenticate`, the answer is a JWT |
| Todos | state in memory with `addTodo`, `visibleTodos` ... | `/api/todos`, per user, stored in the `todo` table, titles checked by `validateTitle` |
| Dashboard (signed in) | `computeStats` over `api/orders.json` | `GET /api/dashboard` = `computeStats` over the `orders` table, behind the guard |

Same data (`data/*.json` is generated from `frontend/fixtures/api`), same
logic (`src/logic` is a synced copy of `frontend/shared/logic`), same login
(`demo@example.com` / `Passw0rd!`) and the same error messages, so a frontend
can switch from its fake service to this API without changing a string. CORS
is open so the dev servers on other ports can call it.

## The lessons

Each folder under `src/` is one Nest module with its own README.

| Lesson | Files | Concepts |
|---|---|---|
| [catalog/](src/catalog/README.md) | `catalog.controller.ts`, `catalog.service.ts`, `product.entity.ts`, `dto/` | controller / service / repository, `@InjectRepository`, `ParseIntPipe`, query DTOs, seeding in `OnModuleInit` |
| [auth/](src/auth/README.md) | `auth.controller.ts`, `auth.service.ts`, `jwt-auth.guard.ts`, `public.decorator.ts`, `dto/` | `JwtModule.registerAsync` + `ConfigService`, global guard via `APP_GUARD`, `@Public()` with `Reflector`, custom class-validator decorator, custom param decorator |
| [todos/](src/todos/README.md) | `todos.controller.ts`, `todos.service.ts`, `todo.entity.ts`, `dto/` | per-user CRUD, 201/204/404, DTO type checks + shared rule checks, `AUTOINCREMENT` ids |
| [dashboard/](src/dashboard/README.md) | `dashboard.controller.ts`, `dashboard.service.ts`, `order.entity.ts` | aggregates with `computeStats`, `CacheInterceptor` on a Keyv store, `ParseDatePipe` |
| [graphql/](src/graphql/README.md) | `catalog.resolver.ts`, `product.model.ts`, `products.args.ts`, `graphql-api.module.ts` | code-first schema, Apollo Server 5 on Express 5, reusing `CatalogService`, guards on resolvers |
| [whats-new/](src/whats-new/README.md) | `whats-new.controller.ts`, `whats-new.service.ts`, `json-log.ts`, `clock.module.ts`, `features.ts` | the NestJS 11 features below |

Support code: [`common/`](src/common/README.md) (`configureApp`,
`asBadRequest`, `readDataFile`), [`database/`](src/database/README.md)
(TypeORM on sql.js, PostgreSQL, MySQL, Oracle or SQL Server), [`health/`](src/health/README.md), `logic/` (synced,
do not edit), `app.module.ts`, `main.ts`.

## What's new in NestJS 11 (demos)

| Feature | Demo |
|---|---|
| Express 5 named wildcards | `GET /api/whats-new/docs/guide/getting-started` → `{"segments":["guide","getting-started"],...}` |
| JSON logging | `GET /api/whats-new/json-log?message=hello`; `LOG_FORMAT=json` for the whole app |
| `ParseDatePipe` | `GET /api/orders?from=2026-11-20` (signed in); `from=nope` is 400 |
| cache-manager v6+ / Keyv | `GET /api/dashboard` and `GET /api/whats-new/cached-clock` |
| Node 20+ | `GET /api/whats-new/runtime` |
| Module keys, reverse shutdown hooks | explained in [whats-new/README.md](src/whats-new/README.md) |

`GET /api/whats-new` lists them as JSON.

## Upgrading from v10

What changed in this code compared with [`../v10`](../v10/README.md):

| Area | v10 | v11 |
|---|---|---|
| Node.js | 20 (minimum 16) | 22 (minimum 20) |
| `@nestjs/*` | 10.4.22 | 11.2.14 (`@nestjs/config` 4, `@nestjs/jwt` 11, `@nestjs/typeorm` 11) |
| HTTP | Express 4 | Express 5; `@types/express` 5 |
| GraphQL | `@nestjs/graphql`/`apollo` 12, Apollo Server 4 | 13, Apollo Server 5 + `@as-integrations/express5` |
| Cache | `@nestjs/cache-manager` 2 + cache-manager 5, built-in memory store | `@nestjs/cache-manager` 3 + cache-manager 7 (v6+ API), `stores: [new Keyv()]` in `app.module.ts`, `@CacheKey()` on the cached routes (the Map behind Keyv has no size limit) |
| Logging | default `ConsoleLogger` | `main.ts` passes `new ConsoleLogger({ json })`, switched by `LOG_FORMAT` |
| `GET /api/orders` | `status` only | adds `from` through `ParseDatePipe`; `DashboardService.list` takes `{ status, from }` |
| What's new | `build` (SWC check) | `docs/*path`, `json-log`; the SWC builder stays on in `nest-cli.json` |
| class-validator, TypeScript, `@swc/cli` | 0.14, 5.7, 0.5 | 0.15, 5.9, 0.8 |
| SQL Server driver | `mssql` 11.0.3 (tedious 18, Node 18+) | `mssql` 12.8.9 (tedious 20, Node 22+) |

Everything else (entities, services, the guard, DTOs, resolvers, the tests)
is the same code, which is the point: a Nest 10 app with no wildcard routes
and no custom cache store upgrades with a `package.json` change. The usual
work in a real upgrade:

1. Node 20+, then `@nestjs/*` 11 and the matching `@nestjs/config`,
   `@nestjs/jwt`, `@nestjs/typeorm`, `@nestjs/graphql`/`apollo` majors.
2. Rename wildcard routes (`'*'` → `'*splat'`, `':id?'` → `'{/:id}'`), and
   read wildcard params as arrays. Watch the startup log for
   "Unsupported route path" warnings.
3. `npm i cache-manager@latest keyv` and pass Keyv stores
   (`stores: [...]`) instead of cache-manager 5 stores.
4. GraphQL: `npm i @apollo/server@5 @as-integrations/express5`.
5. If you rely on shutdown order, re-check it: termination hooks now run in
   reverse.

## Databases

By default the API runs on sql.js, SQLite in memory, and every test still
does. Set `DB_TYPE` and the very same entities, services, seeding and routes
run on **PostgreSQL 17**, **MySQL 8.4**, **Oracle 23ai Free** or **SQL
Server 2022** through TypeORM 0.3.31 (`@nestjs/typeorm` 11) instead. Nothing
outside `src/database/` and the entities had to change, which is the point
of a repository layer.

| File | What it adds |
|---|---|
| [`src/database/database-config.ts`](src/database/database-config.ts) | `DB_TYPE` to TypeORM options per database, read from the environment; `ensureNamespace()` creates this folder's own schema / database / user; its `main` prints the resolved options |
| [`src/database/database.module.ts`](src/database/database.module.ts) | `TypeOrmModule.forRootAsync` with `ConfigService`, so `DB_TYPE` may also come from `.env` |
| [`src/database/demo.ts`](src/database/demo.ts) | runnable example with plain TypeORM (no Nest): write, read, `SUM()`, a commit and a rollback |
| entities (`product`, `orders`, `todo`) | column types that map the same way on all five databases; `todo` gains a `createdAt` timestamp |
| [`tests/unit/database-config.spec.ts`](tests/unit/database-config.spec.ts) | the options per database, no connection (part of `make test`) |
| [`tests/database/database.e2e.spec.ts`](tests/database/database.e2e.spec.ts) | the app over HTTP on a real server; skipped unless `DB_TYPE` names one |

### Configuration per database

Defaults are the throwaway credentials of
[`databases/docker-compose.yml`](../../../databases/docker-compose.yml); each
can be overridden from the environment (see `.env.example`). Every object
lives in this folder's own namespace, `t_nestjsv11` (override with
`DB_NAMESPACE`), so the shared servers stay tidy and NestJS 10 and 11 never
see each other's tables.

| `DB_TYPE` | Driver | Settings (default) | Namespace |
|---|---|---|---|
| `sqljs` (default) | `sql.js` 1.13.0 | none | in memory, gone on exit |
| `postgres` (or `postgresql`) | `pg` 8.23.1 | `PG_HOST` (localhost), `PG_PORT` (5432), `PG_USER` / `PG_PASSWORD` (tutorial), `PG_DATABASE` (tutorial), or one `DATABASE_URL` | schema `t_nestjsv11` in database `tutorial` |
| `mysql` | `mysql2` 3.27.0 | `MYSQL_HOST` (127.0.0.1), `MYSQL_PORT` (3306), `MYSQL_USER` (root), `MYSQL_PASSWORD` (tutorial), or `DATABASE_URL` | database `t_nestjsv11` |
| `oracle` | `oracledb` 7.0.1, thin mode | `ORACLE_HOST` (localhost), `ORACLE_PORT` (1521), `ORACLE_SERVICE` (FREEPDB1); administrator `ORACLE_USER` / `ORACLE_PASSWORD` (system / tutorial); `ORACLE_APP_PASSWORD` (tutorial) | user `T_NESTJSV11`, which the app logs in as |
| `mssql` (or `sqlserver`) | `mssql` 12.8.9 (tedious 20) | `MSSQL_HOST` (localhost), `MSSQL_PORT` (1433), `MSSQL_USER` (sa), `MSSQL_PASSWORD` (Tutorial_Pass1), `MSSQL_TRUST_SERVER_CERTIFICATE` (true) | database `t_nestjsv11` |

The drivers are ordinary dependencies; TypeORM loads only the one it needs.
`oracledb` 6 and later talk to the server in **thin mode**, pure JavaScript,
so no Oracle Instant Client is needed.

What `databaseOptions()` returns for PostgreSQL with no variables set
(`url` is `undefined` and left out here):

```ts
{
  type: 'postgres',
  host: 'localhost', port: 5432, username: 'tutorial', password: 'tutorial', database: 'tutorial',
  schema: 't_nestjsv11',   // our tables, not public's
  synchronize: true,
  logging: false,
}
```

### Run it

```bash
# start one database (from the repository root), e.g. PostgreSQL
docker compose -f databases/docker-compose.yml up -d --wait postgresql   # mysql, oracle, sqlserver

# then, in this folder
make db-demo DB=postgres                # the runnable example; DB=mysql|oracle|mssql, none = sql.js
make test-db DB=postgres                # the database e2e suite (re-runnable)
DB_TYPE=postgres make dev               # the whole API on PostgreSQL
DB_TYPE=oracle DB_LOGGING=true npm run db:demo   # print every SQL statement TypeORM sends
DB_TYPE=mysql npx nest start --entryFile database/database-config   # show the resolved options
```

`make db-demo DB=postgres` prints:

```
Connected to postgres (namespace t_nestjsv11)
Saved 12 products and 16 orders
Three cheapest products:
  #10 Wooden Puzzle (toys) 14.99
  #12 Kite (toys) 19.99
  #6 USB-C Hub (electronics) 29.99
Paid revenue by category (SUM came back as string):
  electronics  609.95
  books        195.95
  kitchen      169.96
  toys         104.96
Same as the shared computeStats: yes
Committed order 9001 is visible afterwards: true
Rolled-back order 9002 is visible afterwards: false
```

The first start creates the namespace and the tables and seeds them; later
starts find the rows and skip seeding. To start over, drop the namespace:
`DROP SCHEMA t_nestjsv11 CASCADE` (PostgreSQL), `DROP DATABASE t_nestjsv11`
(MySQL, SQL Server), `DROP USER T_NESTJSV11 CASCADE` (Oracle, as system).

Keep `DB_TYPE` in the shell rather than in `.env`: `.env` is read by the
default test suites too, and they expect a fresh in-memory database.

### synchronize or migrations

The sql.js original used `synchronize: true`, and so does every database
here: at startup TypeORM compares the entities with the live tables and runs
the `CREATE TABLE` / `ALTER TABLE` statements itself. That is right for a
tutorial that owns its namespace, and wrong for production:

| | `synchronize: true` (used here) | migrations |
|---|---|---|
| Who writes the DDL | TypeORM, at every start, from every instance | you, once, reviewed in a pull request |
| Changing a column's type | may drop the column and re-add it: the data is gone | an `ALTER` you control (copy, convert, then drop) |
| History | none; the database is whatever the entities say today | one file per change, applied in order, recorded in a `migrations` table |
| Rollback | none | each migration has a `down()` |
| Fits | prototypes, tests, this tutorial | anything with data you want to keep |

The test "the entity mapping is stable" calls
`dataSource.driver.createSchemaBuilder().log()`, the dry run of
synchronize, and fails if it would change anything on an existing schema.
That is the trap that makes synchronize dangerous even when nobody edits an
entity: a column type the database reports back differently (say `int` read
back as `integer`) is "changed" on every start.

This folder shows the danger itself. Its first version declared `todo.title`
with `length: 100`; now it is 300. On a `t_nestjsv11` namespace that still
holds todos from then, synchronize drops the column and adds it again: MySQL
starts and every title is gone, PostgreSQL stops at startup (`column "title" of
relation "todo" contains null values`). Drop the old namespace first (see
above). A migration would have run `ALTER COLUMN "title" TYPE varchar(300)` and
kept the titles.

To switch to migrations: export one `DataSource` from a file
(`export default new DataSource({ ...databaseOptions(), entities: ENTITIES, synchronize: false, migrations: ['dist/migrations/*.js'] })`),
generate with `npx typeorm migration:generate src/migrations/Init -d dist/<that file>.js`
after a build, and set `migrationsRun: true` (or run
`npx typeorm migration:run -d ...` in the deploy step). Generated SQL is
specific to the database it was generated against, so an app that supports
several databases keeps one migration folder per database.

### Column types: one entity, five databases

TypeORM turns each entity column into a native type. The entities use the
forms that work everywhere (checked against the live servers):

| Entity column | sql.js | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|---|
| `@PrimaryColumn('integer')` | integer | integer | int | NUMBER | int |
| `@PrimaryGeneratedColumn()` | integer AUTOINCREMENT | integer + sequence (SERIAL) | int AUTO_INCREMENT | NUMBER identity | int IDENTITY |
| `@Column({ type: String, length: 100 })` | varchar(100) | character varying(100) | varchar(100) | VARCHAR2(100) | nvarchar(100) |
| `@Column({ type: Boolean })` | boolean | boolean | tinyint | NUMBER (0/1) | bit |
| `@CreateDateColumn()` | datetime | timestamp without time zone, `now()` | datetime(6), `CURRENT_TIMESTAMP(6)` | TIMESTAMP(6), `CURRENT_TIMESTAMP` | datetime2, `getdate()` |

Why these forms:

- **Booleans**: SQL Server and Oracle reject the string `'boolean'`, and
  their drivers turn 0/1 back into `true` / `false` only for `type: Boolean`.
  Oracle 23ai has a real `BOOLEAN` type, but TypeORM 0.3 still maps to `NUMBER`.
- **Text**: always give a length. `type: String` becomes `nvarchar` on SQL
  Server (Unicode; plain `varchar` there depends on the collation's code
  page). On Oracle, `VARCHAR2(100)` means 100 *bytes* by default. A title may
  have 100 characters, and 100 Hindi letters are 300 bytes in UTF-8, so
  `todo.title` has `length: 300`: with 100, Oracle refused a valid title
  (`ORA-12899`, a 500 for the caller). Do not reach for
  `NLS_LENGTH_SEMANTICS = CHAR` with `synchronize` instead: TypeORM 0.3 reads
  such a column back as 400 long, not 100, and drops and re-adds it on every
  start.
- **Ids**: 32-bit integers. PostgreSQL and SQL Server fail a query for
  `id = 2147483648` instead of finding nothing, so
  [`isPossibleId`](src/common/integer-id.ts) answers 404 first.
- **Timestamps**: none of the default types stores a time zone, so the value
  is the server's local time. Keep servers on UTC (the containers are); for
  real zone handling use `timestamptz` on PostgreSQL, `datetimeoffset` on SQL
  Server, `TIMESTAMP WITH TIME ZONE` on Oracle (each only valid on its own
  database). The MySQL options set `timezone: 'Z'` so mysql2 reads DATETIME as UTC.
- **Dates as text**: `orders.createdAt` stays `varchar(10)` `YYYY-MM-DD`:
  a `DATE` column comes back as a string from some drivers and as a JS `Date`
  from others, and Oracle's `DATE` has a time part.
- **Money**: integer cents, never `DECIMAL`, and never a float. A `DECIMAL`
  (`NUMERIC`, `NUMBER(p,s)`) comes back as the **string** `"1.50"` from
  node-postgres and mysql2 (so no digit is lost) but as the **number** `1.5`
  from oracledb, mssql and sql.js. If you need one, declare
  `@Column('decimal', { precision: 10, scale: 2, transformer: { to: (v) => v, from: (v) => (v === null ? null : Number(v)) } })`
  and accept the float, or keep it a string and use a decimal library.
- **Aggregates**: the same goes for `SUM()` / `COUNT()` in raw queries:
  `SUM(int)` is a BIGINT string on PostgreSQL and a DECIMAL string on MySQL.
  The demo prints which one you got and converts with `Number()`.

### Differences that show up in the code

| | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|
| Namespace | schema (`schema:` option) | database = schema (`database:`) | user = schema; log in as it | database (`database:`), schema `dbo` |
| Identifier case | quoted, kept: `"priceCents"` | columns never case-sensitive; tables are on Linux | quoted, kept; unquoted names are upper case | not case-sensitive by default |
| Text comparison | case-sensitive | case-insensitive (`utf8mb4_0900_ai_ci`) | case-sensitive | case-insensitive (`..._CI_AS`) |
| `take: 3` becomes | `LIMIT 3` | `LIMIT 3` | `FETCH NEXT 3 ROWS ONLY` | `OFFSET 0 ROWS FETCH NEXT 3 ROWS ONLY` (needs `ORDER BY`) |
| `SUM(int)` in JS | string | string | number | number |
| `''` (empty string) | `''` | `''` | stored as `NULL` | `''` |
| Connection extras | none | `charset: 'utf8mb4'`, `timezone: 'Z'` | `serviceName`, thin mode | `options.encrypt`, `trustServerCertificate` (local only) |

Gotchas the tests pin down:

- **Case-insensitive owners.** On MySQL and SQL Server `Ana@x.com` and
  `ana@x.com` own the same todos (a test asserts exactly that). Lower-case
  emails before they reach the database, or use a binary / case-sensitive
  collation for the column.
- **Oracle and `schema:`.** Connecting as `system` with `schema: 'T_...'`
  looks right: TypeORM 0.3 then *reads* from that schema, but synchronize
  *creates* the tables in `system`'s own schema. So the app logs in as its
  own user, which `ensureNamespace()` creates once with `CREATE SESSION`,
  `CREATE TABLE`, `CREATE SEQUENCE` and a tablespace quota: least privilege
  as a bonus.
- **Seeding twice.** Several app instances (or Jest workers) starting at once
  on an empty database all see `count() === 0` and all insert: duplicate
  keys. `make test-db` runs Jest with `--runInBand`; in production, seed from
  a migration.
- **Pools.** A script must `await dataSource.destroy()`, or Node waits for
  the server to drop idle connections before it exits.

### Why not MongoDB here

TypeORM has a `mongodb` driver (for the `mongodb` package 5.8 and 6), but
this app would not run on it unchanged, so it is left out:

- the API promises integer ids that are never reused; MongoDB's `_id` is an
  `ObjectId`, and there is no auto-increment;
- `DashboardService` filters with `MoreThanOrEqual(...)`; the MongoDB driver
  passes `where` to MongoDB as it is, without translating find operators;
- `MongoRepository.createQueryBuilder()` throws ("Query Builder is not
  supported by MongoDB"), so the demo's `SUM` cannot run;
- `MongoQueryRunner.startTransaction()` does nothing in TypeORM 0.3, so
  `dataSource.transaction()` would silently not roll back.

It would be a second set of entities and services, not the same app on
another database. For MongoDB in Nest, `@nestjs/mongoose` is the usual
choice; the MongoDB lessons themselves are in
[`databases/mongodb`](../../../databases/mongodb/README.md).

## Tests

| Suite | Folder | What it covers |
|---|---|---|
| unit | `tests/unit` | `databaseOptions` per database, services with mocked repositories, the guard with hand-made `ExecutionContext`s, DTO validation, the resolver with a mocked service, the what's-new service and `ConsoleLogger({ json: true })` |
| integration | `tests/integration` | `Test.createTestingModule({ imports: [AppModule] })` with the real sql.js database, no HTTP: REST controller and GraphQL schema agree, login + guard with the real `JwtService`, per-user todos, dashboard stats, `overrideModule` |
| regression | `tests/regression` | `logic.regression.spec.ts` + `fixtures.ts` (synced from `frontend/shared`, do not edit) and named bugs: todo ids reused, GraphQL args stripped by `whitelist`, the public route list, login message order, a PATCH with `null` or of a todo that is being deleted, GraphQL errors without stack traces, one cache entry per route, the Express 5 wildcard |
| e2e | `tests/e2e` | supertest over HTTP against the full app (`configureApp` exactly as in `main.ts`): every route and status code in `api.md`, `from` dates, GraphQL queries, the what's-new demos |
| database | `tests/database` | `make test-db DB=...`: the app over HTTP on a real PostgreSQL, MySQL, Oracle or SQL Server; stable schema, seeding, filters in SQL, text in any language, ids out of range, booleans and timestamps, collation, the demo; skipped without `DB_TYPE` |

`tests/support/app.ts` builds the app the same way `main.ts` does. Jest runs
with ts-jest (`jest.config.js`) and `--maxWorkers=2`.

## Common mistakes

- Upgrading and ignoring the "Unsupported route path" warnings: Nest 11
  rewrites old wildcard routes for now, but the conversion is a crutch.
- Keeping a cache-manager 5 store: `@nestjs/cache-manager` 3 expects Keyv.
- Forgetting `@as-integrations/express5`: Apollo cannot mount on Express 5
  without it.
- Setting the global prefix or the `ValidationPipe` only in `main.ts`: the
  e2e tests then test a different app. Put them in one function
  (`configureApp`) and call it from both.
- `synchronize: true` against a production database. It is here because the
  database is in memory, or a namespace this tutorial owns; with data you
  want to keep, use migrations (see [Databases](#databases)).
- Putting `DB_TYPE` in `.env`: the default test suites read it too and then
  run against a database that keeps rows between runs.
- Mapping every `Error` to 400 in a global filter: a `TypeError` is a bug
  (500), not the client's fault. Translate known errors where you call the
  logic (`asBadRequest`).
