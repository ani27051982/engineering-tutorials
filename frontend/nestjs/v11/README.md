# NestJS 11: the API behind the frontend lessons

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
npm run start:prod  # the built app: node dist/main.js
LOG_FORMAT=json npm run start:prod   # the same, logging one JSON object per line
```

Configuration (environment or a `.env` file, see `.env.example`):
`PORT` (default 3000), `JWT_SECRET` (default `dev-only-secret`, local use
only), `DATA_DIR` (default `./data`), `LOG_FORMAT` (`json` for JSON logs).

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
(TypeORM on sql.js), [`health/`](src/health/README.md), `logic/` (synced,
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
| Cache | `@nestjs/cache-manager` 2 + cache-manager 5, built-in memory store | `@nestjs/cache-manager` 3 + cache-manager 7 (v6+ API), `stores: [new Keyv()]` in `app.module.ts` |
| Logging | default `ConsoleLogger` | `main.ts` passes `new ConsoleLogger({ json })`, switched by `LOG_FORMAT` |
| `GET /api/orders` | `status` only | adds `from` through `ParseDatePipe`; `DashboardService.list` takes `{ status, from }` |
| What's new | `build` (SWC check) | `docs/*path`, `json-log`; the SWC builder stays on in `nest-cli.json` |
| class-validator, TypeScript, `@swc/cli` | 0.14, 5.7, 0.5 | 0.15, 5.9, 0.8 |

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

## Tests

| Suite | Folder | What it covers |
|---|---|---|
| unit | `tests/unit` | services with mocked repositories, the guard with hand-made `ExecutionContext`s, DTO validation, the resolver with a mocked service, the what's-new service and `ConsoleLogger({ json: true })` |
| integration | `tests/integration` | `Test.createTestingModule({ imports: [AppModule] })` with the real sql.js database, no HTTP: REST controller and GraphQL schema agree, login + guard with the real `JwtService`, per-user todos, dashboard stats, `overrideModule` |
| regression | `tests/regression` | `logic.regression.spec.ts` + `fixtures.ts` (synced from `frontend/shared`, do not edit) and named bugs: todo ids reused, GraphQL args stripped by `whitelist`, the public route list, login message order, the Express 5 wildcard |
| e2e | `tests/e2e` | supertest over HTTP against the full app (`configureApp` exactly as in `main.ts`): every route and status code in `api.md`, `from` dates, GraphQL queries, the what's-new demos |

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
- `synchronize: true` against a real database. It is here only because the
  database is in-memory and thrown away on exit.
- Mapping every `Error` to 400 in a global filter: a `TypeError` is a bug
  (500), not the client's fault. Translate known errors where you call the
  logic (`asBadRequest`).
