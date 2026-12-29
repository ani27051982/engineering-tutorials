# Frontend: one app, every version

The same small app built again in every major version of Angular, React and
Next.js, plus the API it would talk to in NestJS. Open the same screen in two
neighbouring versions and the differences you see are exactly what that
release changed: NgModules turning into standalone components and then
signals, class components turning into hooks and then Actions, the Pages
Router turning into the App Router and then Server Actions.

| Framework | Versions | Node.js | Tests |
|---|---|---|---|
| [Angular](angular/) | [12](angular/v12) · [13](angular/v13) · [14](angular/v14) · [15](angular/v15) · [16](angular/v16) · [17](angular/v17) · [18](angular/v18) · [19](angular/v19) | 14 → 22 | Jest + jest-preset-angular, Playwright |
| [React](react/) | [15](react/v15) · [16](react/v16) · [17](react/v17) · [18](react/v18) · [19](react/v19) | 20, 22 | Vitest + Testing Library, Playwright |
| [Next.js](nextjs/) | [12](nextjs/v12) · [13](nextjs/v13) · [14](nextjs/v14) · [15](nextjs/v15) | 16 → 22 | Jest + Testing Library, Playwright |
| [NestJS](nestjs/) | [10](nestjs/v10) · [11](nestjs/v11) | 20, 22 | Jest, supertest; `make test-db DB=postgres\|mysql\|oracle\|mssql` |

Every version folder is a complete project: its own `package.json` with
exact versions, its own lockfile, and an `.nvmrc` with the Node.js version
the folder is built and tested with. Copy one out of the repo and it still works.

## The five lessons

Every Angular, React and Next.js app has the same screens, so the code is
the only thing that changes ([`contracts/app.md`](contracts/app.md) is the
exact spec):

| Lesson | Folder | What it teaches |
|---|---|---|
| Todos | `todos/` | local state, forms, lists, events, immutable updates |
| Catalog | `catalog/` | loading data over HTTP, search, filter and sort, derived state, a cart shared across components |
| Sign in | `auth/` | form validation, a session, route guards and redirects |
| Dashboard | `dashboard/` | protected pages, computed statistics, tables |
| What's new | `whats-new/` | the headline features of that exact release, each with a working demo |

NestJS 10 and 11 serve the matching API: products (REST and GraphQL), JWT
sign-in, per-user todos and the dashboard numbers, stored in SQLite through
TypeORM ([`contracts/api.md`](contracts/api.md)). Both NestJS versions also run on
PostgreSQL, MySQL, Oracle and SQL Server through TypeORM (`DB_TYPE=...`); see the Databases
section in each version's README.

### What changes from version to version

| | Old style | Middle | New style |
|---|---|---|---|
| **Angular** | 12–14: NgModules, class guards, `BehaviorSubject` + `async` pipe | 15: standalone components, functional guards and interceptors | 16–19: signals, `@if`/`@for`, `@defer`, zoneless (18, 19), `linkedSignal` and `resource` (19) |
| **React** | 15: class components, `PropTypes`, legacy context | 16–17: hooks, context, error boundaries, lazy routes, new JSX transform | 18–19: `createRoot`, transitions, `useSyncExternalStore`, Actions, `useActionState`, `useOptimistic`, `use()` |
| **Next.js** | 12: Pages Router, `getServerSideProps`, API routes, middleware | 13: App Router, Server Components, route handlers | 14–15: Server Actions, `useActionState`, async `cookies()`, `next/form`, `after()` |
| **NestJS** | 10: Express 4, SWC builder, `@nestjs/cache-manager` | | 11: Express 5 named wildcards, JSON logging, Keyv cache stores |

Each version's README has an "Upgrading from the previous version" section
listing what changed in this code and why.

## How it fits together

```
frontend/
├── contracts/       app.md (screens and selectors), logic.md (shared logic),
│                    api.md (NestJS API), project.md (layout of every version folder)
├── shared/
│   ├── logic/       money, todos, catalog, cart, auth, dashboard: framework-free TypeScript
│   └── tests/       the regression suite that replays the fixtures
├── fixtures/
│   ├── regression/  golden cases from the Python reference
│   └── api/         demo products and orders
├── tools/
│   ├── reference.py           reference implementation of the shared logic
│   ├── generate_fixtures.py   writes fixtures/ and copies the demo data into every project
│   ├── sync_shared.py         copies shared/ into every project (--check in CI)
│   └── serve-static.mjs       serves a built single-page app for the browser tests
├── e2e/             one Playwright suite that runs against every browser app
└── angular/ react/ nextjs/ nestjs/
    └── v<NN>/       a complete project: src/<lesson>/, tests/{unit,integration,regression}, README.md
```

The pure logic is not the lesson, so it is written once in `shared/logic`
and copied into every project. The framework code around it is what each
version teaches. Like the DSA and design-pattern folders, a Python
reference produces golden cases and every project must reproduce them.

## Tests

| Suite | Where | What it proves |
|---|---|---|
| Unit | `tests/unit` | one component, service, guard, hook or demo on its own |
| Integration | `tests/integration` | the app with its real router in jsdom: sign in then dashboard, guard redirects, the catalog through the real HTTP layer with the network mocked, the cart, the todo flow |
| Regression | `tests/regression` | every case in `fixtures/regression` (same file in all 19 projects) plus named bugs that are easy to reintroduce |
| End to end | `e2e/` (browser apps), `tests/e2e` (NestJS) | Playwright drives the production build of each app in Chromium through the same journeys; NestJS is tested over real HTTP with supertest |

```bash
cd frontend/react/v19       # any version folder
nvm use                     # the Node.js version in .nvmrc
make install
make test                   # unit + integration + regression
make test-e2e               # build, then the browser journeys (Node 20+, Chromium)
make dev                    # development server

cd frontend
make test FRAMEWORK=angular # every Angular version (switches Node with nvm if installed)
make fixtures               # after changing tools/reference.py or shared/
```

The first time you run browser tests locally: `make -C frontend/e2e install`
(installs Playwright and Chromium).

## Demo account

Sign in with `demo@example.com` / `Passw0rd!`. In the Angular and React
apps an auth service checks it in the browser, standing in for a backend
(a real app never ships passwords to the browser). Next.js checks it on the
server and keeps a signed, HTTP-only cookie; NestJS issues a JWT.

## Continuous integration

[`.github/workflows/frontend.yml`](../.github/workflows/frontend.yml) runs one
job per version: it installs with the Node.js version in that folder's
`.nvmrc`, runs unit, integration and regression tests, builds for
production, then runs the Playwright journeys (or the NestJS supertest suite).
A separate job fails if the fixtures, demo data or synced logic are stale.
