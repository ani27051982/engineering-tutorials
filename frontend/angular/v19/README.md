# Angular 19 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--angular-v19.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Angular 19 was released on 19 November 2024. Components, directives and
pipes are **standalone by default**; `input()`, `output()`, `model()`, signal
queries and `@let` became **stable**; and new reactive primitives arrived:
**`linkedSignal()`**, **`resource()` / `rxResource()`** (experimental) and
**`afterRenderEffect()`** (experimental). For server-side rendering it added
**incremental hydration** (developer preview). 19.2 (February 2025) added
`httpResource()`.

This folder builds the same five screens as every other version (todos,
catalogue with a cart, sign-in, a protected dashboard, what's new) as a
zoneless app whose data loads through resources.

## How to run

Node.js **22** (`.nvmrc`; `nvm use`). From this folder:

```sh
make install        # npm ci
make dev            # ng serve on http://localhost:4200
make build          # production build into dist/angular-v19/browser
make test           # unit + integration + regression (Jest, jsdom, zoneless)
make test-e2e       # build, then the shared Playwright suite (Node 20+, Chromium)
npm run serve:e2e   # serve dist/angular-v19/browser on $PORT (default 4400)
```

The demo data in `public/api/` is copied to the site root by the build
(`assets: [{ glob: '**/*', input: 'public' }]`), so `GET /api/products.json`
works in `ng serve` and in the production build. Sign in with
`demo@example.com` / `Passw0rd!`.

As in v18 there is no zone.js: `polyfills` is empty and `zone.js` is not in
`package.json` (npm installs it only because `@angular/core` 19 lists it as
a peer dependency; nothing imports it).

## Lessons

| Path | Folder | Files | Concepts |
|---|---|---|---|
| `/todos` | `src/app/todos/` | `todo-store.ts`, `todos.component.ts`, `todo-item.component.ts`, `todo-filters.component.ts` | standalone by default, stable `input()` / `output()` / `model()` |
| `/catalog` | `src/app/catalog/` | `product.service.ts`, `catalog.component.ts`, `cart-store.ts`, `cart-summary.component.ts` | `rxResource()` over HttpClient, `linkedSignal()` from a query-param input, `@let` |
| `/login` | `src/app/auth/` | `auth.service.ts`, `auth.guard.ts`, `login.component.ts` | typed reactive form with `form.events`, functional guard, session in a signal |
| `/dashboard` | `src/app/dashboard/` | `order.service.ts`, `dashboard.component.ts`, `category-table.component.ts` | `rxResource()` + `computed()` stats, `@defer (on idle)` |
| `/whats-new` | `src/app/whats-new/` | one component per demo | the Angular 19 features below |

Shared pieces: `app.config.ts` (providers, zoneless), `app.routes.ts` (lazy
routes and a redirect function), `core/http/` (a functional interceptor
counting in-flight requests in a signal), `shared/` (`money` pipe,
`NoticeComponent`), and `core/logic/`, the framework-free lesson logic
synced from `frontend/shared/logic` (do not edit it here).

## What's new demos

| Feature | Demo |
|---|---|
| `linkedSignal()` | pick a delivery option, change country: the choice survives if offered, else resets |
| `resource()` (experimental) | step through ids; watch status, loading, value, abort on change, and errors |
| `afterRenderEffect()` (experimental) with `viewChild()` | "Edit" renders an input and the effect focuses it |
| Standalone by default | `isStandalone()` on this app's classes, none of which sets the flag |
| Incremental hydration (developer preview) | explained only; this app has no SSR |

## Upgrading from v18

What changed in this code compared with `../v18`:

- **`standalone: true` is gone** from every component, pipe and test host
  (`ng update` to 19 removes it); standalone is the default.
- **Requests became resources.** The catalogue and the dashboard use
  `rxResource({ loader: () => service.getX() })` and read `hasValue()`,
  `error()` and `value()`. `shared/load-state.ts` (`toLoadState()` +
  `toSignal()`) was deleted, and the dashboard's stats are a `computed()`
  over the resource value instead of a `map()` in the pipe.
- **`linkedSignal()` replaces signal + effect** for the catalogue's category:
  `selectedCategory = linkedSignal(() => this.category() || 'all')`.
- **Signal APIs are stable**: the comments no longer flag `input()`,
  `model()`, `output()` or `@let` as previews.
- Zoneless change detection is unchanged (still
  `provideExperimentalZonelessChangeDetection()`, still experimental, and it
  still works cleanly here).
- `angular.json`/`tsconfig.json` follow the CLI 19 defaults (larger
  component-style budget, no `lib`/`sourceMap` entries in `tsconfig.json`).

## Tests

Jest 29 with jest-preset-angular 14.6 runs everything in jsdom (no Karma, no
browser). `tests/setup-jest.ts` calls `setupZonelessTestEnv()`, so zone.js is
never loaded and every `TestBed` is zoneless, like the app. `settle()` in
`tests/helpers.ts` lets the zoneless scheduler and promises run a few
rounds; `fixture.autoDetectChanges()` plus `await fixture.whenStable()` is
used where a test must see what the scheduler alone renders (the
`afterRenderEffect` demo). `tsconfig.spec.json` switches to CommonJS / `node`
resolution for Jest.

- `tests/unit/`: stores, components (`componentRef.setInput()`), `model()`
  through a host component, the guard via `TestBed.runInInjectionContext()`,
  resources fed by `HttpTestingController`, `linkedSignal` overrides, each demo.
- `tests/integration/`: the real `appConfig` (zoneless, router, lazy routes,
  guard, redirect function, interceptor) with only the network mocked;
  `RouterTestingHarness` drives URLs, and the nav is clicked in the real
  `AppComponent`. Same journeys as `frontend/e2e`.
- `tests/regression/`: the synced shared suite, plus
  `zoneless.regression.spec.ts`, which fails if zone.js creeps back in.

`npm run test:unit`, `test:integration`, `test:regression`, or `npm test`.

## Common mistakes

- Showing "loading" only while `isLoading()` is true. A resource whose
  `request` returns `undefined` is idle, neither loading nor loaded (up to 19.1
  every resource also started out idle); check `error()` and `hasValue()`.
- Keeping an `effect()` that copies one signal into another where a
  `computed()` (read-only) or `linkedSignal()` (writable) belongs.
- Printing `resource.status()` and getting a number (19's enum is numeric).
- Expecting `standalone: false` components to work without an NgModule.
- Updating plain fields from async callbacks in a zoneless app.
