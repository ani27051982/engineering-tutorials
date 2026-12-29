# Angular 16 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--angular-v16.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Angular 16 was released on 3 May 2023. Its headline is **signals**
(`signal`, `computed`, `effect`, developer preview), with RxJS interop
(`toSignal`, `toObservable`), **required inputs**, **router input binding**,
`DestroyRef` / `takeUntilDestroyed()`, input transforms (16.1) and the
esbuild-based builder in developer preview (experimental since 14).

This folder builds the same five screens as every other version (todos,
catalogue with a cart, sign-in, a protected dashboard, what's new) as a
standalone app whose state lives in signals.

## How to run

Node.js **18** (`.nvmrc`; `nvm use`). From this folder:

```sh
make install        # npm ci
make dev            # ng serve on http://localhost:4200
make build          # production build into dist/angular-v16
make test           # unit + integration + regression (Jest, jsdom)
make test-e2e       # build, then the shared Playwright suite (Node 20+, Chromium)
npm run serve:e2e   # serve the production build on $PORT (default 4400)
npm run build:esbuild   # try the developer-preview esbuild builder (dist/angular-v16-esbuild)
```

The demo data in `public/api/` is copied to the site root by the build
(`assets: [{ glob: '**/*', input: 'public', output: '/' }]`), so
`GET /api/products.json` works in `ng serve` and in the production build.
Sign in with `demo@example.com` / `Passw0rd!`.

## Lessons

| Path | Folder | Files | Concepts |
|---|---|---|---|
| `/todos` | `src/app/todos/` | `todo-store.ts`, `todos.component.ts`, `todo-item.component.ts`, `todo-filters.component.ts` | store in `signal()`/`computed()`, required inputs, attribute selector, self-closing tags |
| `/catalog` | `src/app/catalog/` | `product.service.ts`, `catalog.component.ts`, `cart-store.ts`, `cart-summary.component.ts` | HttpClient, `toSignal()` over a request and a typed form, router input binding (`?category=`) |
| `/login` | `src/app/auth/` | `auth.service.ts`, `auth.guard.ts`, `login.component.ts` | typed reactive forms, session in a signal + sessionStorage, functional guard, `takeUntilDestroyed()` |
| `/dashboard` | `src/app/dashboard/` | `order.service.ts`, `dashboard.component.ts`, `category-table.component.ts` | guarded lazy route, stats derived from a request |
| `/whats-new` | `src/app/whats-new/` | one component per demo | the Angular 16 features below |

Shared pieces: `app.config.ts` (providers), `app.routes.ts` (lazy routes),
`core/http/` (a functional interceptor that counts in-flight requests in a
signal, shown as "loading…" in the header), `shared/` (the `money` pipe and
`toLoadState()`), and `core/logic/`, the framework-free lesson logic synced
from `frontend/shared/logic` (do not edit it here).

## What's new demos

| Feature | Demo |
|---|---|
| Signals: `signal`, `computed`, `effect` (developer preview) | a counter with derived values and an effect log |
| RxJS interop: `toObservable` → `debounceTime` → `toSignal` (developer preview) | a debounced, upper-cased echo of an input |
| Required inputs and `booleanAttribute` input transform (16.1) | `<app-greeting name="Ada" shout />` and a bound copy |
| `DestroyRef` and `takeUntilDestroyed()` | create/destroy a listener and watch its subscription end |
| Router input binding | links to `/catalog?category=toys` and `/catalog?category=books&q=code` |

## Upgrading from v15

What changed in this code compared with `../v15`:

- **State moved from RxJS to signals.** The todo and cart stores hold a
  `signal()` and expose `computed()` values; templates call `store.visible()`
  instead of `store.visible$ | async`.
- **Requests and forms become signals** with `toSignal()`, and the visible
  product list is a `computed()` over both, instead of `combineLatest` plus
  the `async` pipe.
- **`app.config.ts`** holds the providers (the layout `ng new --standalone`
  generates in 16); `main.ts` only bootstraps.
- **Required inputs**: `@Input({ required: true })` on every input a
  component cannot work without, so the `!` assertion is checked by the compiler.
- **Router input binding**: `withComponentInputBinding()`; the catalogue
  reads `?category=` and `?q=` as inputs.
- **`takeUntilDestroyed()`** replaces the `destroy$` Subject pattern in the
  login form.
- The CLI's `browser-esbuild` builder is available as a second target; the
  default build is still webpack.

## Tests

Jest with jest-preset-angular 13 runs everything in jsdom (no Karma, no
browser). `tests/setup-jest.ts` loads zone.js and the TestBed environment and
clears sessionStorage before each test.

- `tests/unit/`: one piece at a time: stores, components with
  `fixture.componentRef.setInput()`, the guard via
  `TestBed.runInInjectionContext()`, services with `provideHttpClient()` +
  `provideHttpClientTesting()` / `HttpTestingController`, each demo.
- `tests/integration/`: the real `appConfig` (router, lazy routes, guard,
  interceptor) with only the network mocked by `HttpTestingController`;
  `RouterTestingHarness` drives URLs, and the nav is clicked in the real
  `AppComponent`. Same journeys as `frontend/e2e`.
- `tests/regression/`: `logic.regression.spec.ts` and `fixtures.ts` are synced
  from `frontend/shared/tests` and replay `frontend/fixtures/regression`.

`npm run test:unit`, `test:integration`, `test:regression`, or `npm test`.

## Common mistakes

- Reading a signal without calling it (`count` instead of `count()`).
- Deriving state in `effect()` instead of `computed()`.
- Mutating objects inside a signal; signals compare by identity, so always
  produce a new object (the shared logic already does).
- `toSignal()` in `ngOnInit` (no injection context) or without `initialValue`.
- Expecting the dev server to serve `public/`: it only does because
  `angular.json` lists it under `assets` (projects generated by CLI 18+ get a `public/` folder by default).
