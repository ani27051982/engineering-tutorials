# NestJS 10: the API behind the frontend lessons

NestJS 10.0.0 was released on 15 June 2023 (this folder pins the last 10.x,
**10.4.22**). Headline changes: the **SWC** builder in the CLI, `CacheModule`
moved to **`@nestjs/cache-manager`**, `overrideModule()` in
`@nestjs/testing`, Redis wildcard subscriptions, and new minimums
(**Node.js 16**, **TypeScript 4.8**).

This project is the backend the Angular, React and Next.js lessons stand in
for: the same products, orders and demo account, the same shared logic, and
exactly the API in [`../../contracts/api.md`](../../contracts/api.md).

## How to run

Node.js **20** (`.nvmrc`; `nvm use`).

```bash
make install        # npm ci
make build          # nest build: SWC compiles, tsc type-checks
make test           # unit + integration + regression
make test-e2e       # supertest over HTTP, every route in api.md
make dev            # nest start --watch on http://localhost:3000
npm run start:prod  # the built app: node dist/main.js
```

Configuration (environment or a `.env` file, see `.env.example`):
`PORT` (default 3000), `JWT_SECRET` (default `dev-only-secret`, local use
only), `DATA_DIR` (default `./data`).

### Calling it with curl

```bash
curl -s localhost:3000/api/health
curl -s 'localhost:3000/api/products?search=set&sort=price-asc'
TOKEN=$(curl -s localhost:3000/api/auth/login -H 'content-type: application/json' \
  -d '{"email":"demo@example.com","password":"Passw0rd!"}' | node -pe 'JSON.parse(fs.readFileSync(0)).accessToken')
curl -s localhost:3000/api/auth/me -H "Authorization: Bearer $TOKEN"
curl -s localhost:3000/api/todos -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' -d '{"title":"Learn Nest"}'
curl -s 'localhost:3000/api/orders?status=paid' -H "Authorization: Bearer $TOKEN"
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
| [dashboard/](src/dashboard/README.md) | `dashboard.controller.ts`, `dashboard.service.ts`, `order.entity.ts` | aggregates with `computeStats`, `CacheInterceptor` + `@CacheTTL` from `@nestjs/cache-manager` |
| [graphql/](src/graphql/README.md) | `catalog.resolver.ts`, `product.model.ts`, `products.args.ts`, `graphql-api.module.ts` | code-first schema, Apollo driver, reusing `CatalogService`, guards on resolvers |
| [whats-new/](src/whats-new/README.md) | `whats-new.controller.ts`, `whats-new.service.ts`, `clock.module.ts`, `features.ts` | the NestJS 10 features below |

Support code: [`common/`](src/common/README.md) (`configureApp`,
`asBadRequest`, `readDataFile`), [`database/`](src/database/README.md)
(TypeORM on sql.js), [`health/`](src/health/README.md), `logic/` (synced,
do not edit), `app.module.ts`, `main.ts`.

## What's new in NestJS 10 (demos)

| Feature | Demo |
|---|---|
| SWC builder | `make build` compiles with SWC; `GET /api/whats-new/build` → `{"builder":"swc"}` |
| `@nestjs/cache-manager` | `GET /api/dashboard` and `GET /api/whats-new/cached-clock` are cached by `CacheInterceptor` |
| `overrideModule()` | `tests/integration/override-module.spec.ts` replaces `ClockModule` |
| Node 16+ / TypeScript 4.8+ | `GET /api/whats-new/runtime` |
| Redis wildcards | explained in [whats-new/README.md](src/whats-new/README.md) |

`GET /api/whats-new` lists them as JSON.

## Upgrading from v9

This is the first NestJS folder, so there is no `v9` folder to diff against;
these are the changes a Nest 9 app needs to look like this code:

- `npm i @nestjs/cache-manager cache-manager@5` and change the imports of
  `CacheModule`, `CacheInterceptor`, `CacheTTL`, `CacheKey` from
  `@nestjs/common` to `@nestjs/cache-manager`. cache-manager 5 TTLs are in
  milliseconds (cache-manager 4 used seconds).
- Node.js 16 or newer and TypeScript 4.8 or newer.
- `@nestjs/graphql` / `@nestjs/apollo` 12, on Apollo Server 4
  (`@apollo/server`). An app still on `apollo-server-express`
  (`@nestjs/graphql` 10 and older) migrates its driver config first.
- Optional: SWC (`npm i -D @swc/cli @swc/core`, `"builder": "swc"` in
  `nest-cli.json`).
- In tests, `overrideModule()` can now replace a whole module.

The next folder, [`../v11`](../v11/README.md), shows the upgrade to 11.

## Tests

| Suite | Folder | What it covers |
|---|---|---|
| unit | `tests/unit` | services with mocked repositories, the guard with hand-made `ExecutionContext`s, DTO validation, the resolver with a mocked service, the what's-new service |
| integration | `tests/integration` | `Test.createTestingModule({ imports: [AppModule] })` with the real sql.js database, no HTTP: REST controller and GraphQL schema agree, login + guard with the real `JwtService`, per-user todos, dashboard stats, `overrideModule` |
| regression | `tests/regression` | `logic.regression.spec.ts` + `fixtures.ts` (synced from `frontend/shared`, do not edit) and named bugs: todo ids reused, GraphQL args stripped by `whitelist`, the public route list, login message order |
| e2e | `tests/e2e` | supertest over HTTP against the full app (`configureApp` exactly as in `main.ts`): every route and status code in `api.md`, GraphQL queries, the what's-new demos |

`tests/support/app.ts` builds the app the same way `main.ts` does. Jest runs
with ts-jest (`jest.config.js`) and `--maxWorkers=2`.

## Common mistakes

- Setting the global prefix or the `ValidationPipe` only in `main.ts`: the
  e2e tests then test a different app. Put them in one function
  (`configureApp`) and call it from both.
- `synchronize: true` against a real database. It is here only because the
  database is in-memory and thrown away on exit.
- Mapping every `Error` to 400 in a global filter: a `TypeError` is a bug
  (500), not the client's fault. Translate known errors where you call the
  logic (`asBadRequest`).
- Forgetting that a global guard also guards GraphQL resolvers and the
  health check: mark the open ones `@Public()`.
