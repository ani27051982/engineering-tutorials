# Angular 17 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--angular-v17.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Angular 17 was released on 8 November 2023. Its headlines are a new template
syntax, **built-in control flow** (`@if`, `@for`, `@switch`), **deferrable
views** (`@defer`), both in developer preview, and the esbuild-based
**application builder** with a Vite dev server as the default. `signal()` and
`computed()` became stable. The minor releases added **signal inputs**
(`input()`, 17.1), **`model()`** and two-way binding to signals (17.2) and
**`output()`** (17.3), all in developer preview.

This folder builds the same five screens as every other version (todos,
catalogue with a cart, sign-in, a protected dashboard, what's new) as a
standalone app with control flow in every template and signal-based
component APIs throughout.

## How to run

Node.js **20** (`.nvmrc`; `nvm use`). From this folder:

```sh
make install        # npm ci
make dev            # ng serve (Vite-based dev server) on http://localhost:4200
make build          # production build into dist/angular-v17/browser
make test           # unit + integration + regression (Jest, jsdom)
make test-e2e       # build, then the shared Playwright suite (Node 20+, Chromium)
npm run serve:e2e   # serve dist/angular-v17/browser on $PORT (default 4400)
```

The demo data in `public/api/` is copied to the site root by the build
(`assets: [{ glob: '**/*', input: 'public', output: '/' }]`), so
`GET /api/products.json` works in `ng serve` and in the production build.
Sign in with `demo@example.com` / `Passw0rd!`.

## Lessons

| Path | Folder | Files | Concepts |
|---|---|---|---|
| `/todos` | `src/app/todos/` | `todo-store.ts`, `todos.component.ts`, `todo-item.component.ts`, `todo-filters.component.ts` | `@for ... track` / `@empty`, `input.required()`, `output()`, `model()`, `[(ngModel)]` into a signal |
| `/catalog` | `src/app/catalog/` | `product.service.ts`, `catalog.component.ts`, `cart-store.ts`, `cart-summary.component.ts` | `toSignal()` over HttpClient, filter state as signals, `?category=` into a signal `input()` |
| `/login` | `src/app/auth/` | `auth.service.ts`, `auth.guard.ts`, `login.component.ts` | typed reactive form, `@if (...; as message)`, functional guard, session in a signal |
| `/dashboard` | `src/app/dashboard/` | `order.service.ts`, `dashboard.component.ts`, `category-table.component.ts` | `@defer (on idle)` with `@placeholder` / `@loading` |
| `/whats-new` | `src/app/whats-new/` | one component per demo | the Angular 17 features below |

Shared pieces: `app.config.ts` (providers), `app.routes.ts` (lazy routes),
`core/http/` (a functional interceptor counting in-flight requests in a
signal), `shared/` (`money` pipe, `toLoadState()`), and `core/logic/`, the
framework-free lesson logic synced from `frontend/shared/logic` (do not edit
it here).

## What's new demos

| Feature | Demo |
|---|---|
| Built-in control flow (developer preview) | add fruit, switch between list / count / JSON views (`@for`, `@empty`, `@switch`, `@if`/`@else`) |
| Deferrable views (developer preview) | `@defer (on interaction)`: the placeholder button loads a prime-number component from its own chunk |
| `input()`, `model()`, `output()` (developer preview) | a star rating whose `model()` is bound two-way to the parent's signal |

## Upgrading from v16

What changed in this code compared with `../v16`:

- **Every `*ngIf` / `*ngFor` became `@if` / `@for`**, and `NgIf` / `NgFor`
  left the `imports` arrays. `trackBy` functions became `track todo.id`.
  The catalogue's "no products" message moved into `@for`'s `@empty` block.
- **Decorator inputs and outputs became functions**: `@Input({ required: true }) todo!: Todo`
  is now `todo = input.required<Todo>()`, read as `todo()`; `@Output() x = new EventEmitter()`
  is now `x = output()`.
- **The filter bar uses `model()`**: the `filter` input plus `filterChange`
  output pair became one `model.required<TodoFilter>()`, bound with
  `[(filter)]="store.filter"` straight into the store's signal.
- **The catalogue dropped its reactive form**: search, category and sort are
  signals bound with `[(ngModel)]="search"` (two-way binding to signals,
  17.2); `toSignal(valueChanges)` is gone. `?category=` is now a signal
  `input()`, copied into the select by an `effect()`. (The `?q=` binding
  from v16 was dropped to keep the example small.)
- **The dashboard defers its category table** with `@defer (on idle)`.
- **The build uses the application builder** (esbuild + Vite) instead of the
  webpack `browser` builder: `browser` replaces `main` in `angular.json`, and
  the output moved to `dist/angular-v17/browser`, so `serve:e2e` serves that folder.

## Tests

Jest 29 with jest-preset-angular 14.0 runs everything in jsdom (no Karma, no
browser). `tests/setup-jest.ts` loads zone.js and the TestBed environment and
clears sessionStorage before each test. TestBed's default
`DeferBlockBehavior.Playthrough` lets `@defer` blocks load as they would in a
browser, so the tests just wait with `fixture.whenStable()`.

- `tests/unit/`: stores, components with `componentRef.setInput()` (works
  for signal inputs too), `model()` through a host component, the guard via
  `TestBed.runInInjectionContext()`, HTTP with `provideHttpClientTesting()` /
  `HttpTestingController`, each demo.
- `tests/integration/`: the real `appConfig` (router, lazy routes, guard,
  interceptor) with only the network mocked; `RouterTestingHarness` drives
  URLs, and the nav is clicked in the real `AppComponent`. Same journeys as
  `frontend/e2e`.
- `tests/regression/`: the synced shared suite replaying `frontend/fixtures/regression`,
  plus `defer-chunk.regression.spec.ts`: deferred components have their own file.

`npm run test:unit`, `test:integration`, `test:regression`, or `npm test`.

## Common mistakes

- `@for` without `track`, or tracking by `$index` for a list whose items move.
- Literal `@`, `{` or `}` in template text; escape them (`&#64;`, `&#123;`, `&#125;`).
- `@else if (x; as y)`: aliases only work on `@if` in 17.
- Reading a signal input without calling it (`todo.title`), or trying to `set()` an `input()`.
- Expecting `dist/<name>` to hold `index.html`: with the application builder it is in `dist/<name>/browser`.
