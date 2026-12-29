# Angular 18 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--angular-v18.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Angular 18 was released on 22 May 2024. Its headline is **experimental
zoneless change detection** (`provideExperimentalZonelessChangeDetection()`):
an app can drop zone.js and let signals drive rendering. The v17 control
flow and `@defer` became **stable**, `redirectTo` accepts a **function**,
`<ng-content>` can hold **default content**, and forms gained a unified
**`control.events`** stream. 18.1 (July 2024) added the **`@let`** template
variable (developer preview).

This folder builds the same five screens as every other version (todos,
catalogue with a cart, sign-in, a protected dashboard, what's new) as a
standalone app that runs **without zone.js**: every piece of state is a
signal, and zoneless change detection renders it.

## How to run

Node.js **20** (`.nvmrc`; `nvm use`). From this folder:

```sh
make install        # npm ci
make dev            # ng serve on http://localhost:4200
make build          # production build into dist/angular-v18/browser
make test           # unit + integration + regression (Jest, jsdom, zoneless)
make test-e2e       # build, then the shared Playwright suite (Node 20+, Chromium)
npm run serve:e2e   # serve dist/angular-v18/browser on $PORT (default 4400)
```

The demo data in `public/api/` is copied to the site root by the build
(`assets: [{ glob: '**/*', input: 'public' }]`, the CLI 18 default), so
`GET /api/products.json` works in `ng serve` and in the production build.
Sign in with `demo@example.com` / `Passw0rd!`.

`zone.js` is not in `package.json` and `polyfills` is empty. npm still
installs it, because `@angular/core` 18 lists it as a peer dependency, but
nothing imports it (`tests/regression/zoneless.regression.spec.ts` checks).

## Lessons

| Path | Folder | Files | Concepts |
|---|---|---|---|
| `/todos` | `src/app/todos/` | `todo-store.ts`, `todos.component.ts`, `todo-item.component.ts`, `todo-filters.component.ts` | signal state that renders without zone.js, `model()`, `<ng-content>` default (`shared/notice.component.ts`) |
| `/catalog` | `src/app/catalog/` | `product.service.ts`, `catalog.component.ts`, `cart-store.ts`, `cart-summary.component.ts` | `toSignal()` over HttpClient, `@let`, `/shop/:category` redirect function |
| `/login` | `src/app/auth/` | `auth.service.ts`, `auth.guard.ts`, `login.component.ts` | typed reactive form with `form.events`, functional guard, session in a signal |
| `/dashboard` | `src/app/dashboard/` | `order.service.ts`, `dashboard.component.ts`, `category-table.component.ts` | `@let stats`, stable `@defer (on idle)` |
| `/whats-new` | `src/app/whats-new/` | one component per demo | the Angular 18 features below |

Shared pieces: `app.config.ts` (providers, zoneless), `app.routes.ts` (lazy
routes and a redirect function), `core/http/` (a functional interceptor
counting in-flight requests in a signal), `shared/` (`money` pipe,
`toLoadState()`, `NoticeComponent`), and `core/logic/`, the framework-free
lesson logic synced from `frontend/shared/logic` (do not edit it here).

## What's new demos

| Feature | Demo |
|---|---|
| Zoneless change detection (experimental) | one timer changes a signal, another a plain field; only the signal reaches the screen, the field waits for the next render |
| `@let` (18.1, developer preview) | a quantity × price calculation written as `@let` lines |
| Redirect functions | links to `/shop/toys` and `/shop/kitchen` that land on `/catalog?category=...` |
| `<ng-content>` default content | `<app-notice />` versus `<app-notice>projected text</app-notice>` |
| `control.events` | a live log of value, status, pristine and touched events |

## Upgrading from v17

What changed in this code compared with `../v17`:

- **zone.js is gone.** `app.config.ts` adds
  `provideExperimentalZonelessChangeDetection()`, `angular.json` has
  `"polyfills": []`, and `zone.js` left `package.json`. Because v17 already
  kept every piece of state in signals and used `OnPush` everywhere, no
  component needed changing for this, which is the real lesson.
- **`@let` replaces nested `@if (...; as x)`** in the catalogue and the
  dashboard.
- **A redirect function**: `/shop/:category` → `/catalog?category=...`.
- **`<app-notice />`** (an `<ng-content>` with default text) replaces the
  hard-coded empty-list text in the todo list.
- **The sign-in form listens to `form.events`** filtered to
  `ValueChangeEvent` instead of `form.valueChanges`.
- **`angular.json`** uses the CLI 18 `public/` asset entry and `tsconfig.json`
  the CLI 18 defaults (`moduleResolution: "bundler"`, `isolatedModules`).
- **Tests run zoneless** (see below), and `settle()` in `tests/helpers.ts` no
  longer relies on `fixture.whenStable()`.

## Tests

Jest 29 with jest-preset-angular 14.6 runs everything in jsdom (no Karma, no
browser). `tests/setup-jest.ts` calls `setupZonelessTestEnv()`, so zone.js is
never loaded and every `TestBed` uses zoneless change detection, as the app
does. Tests drive rendering with `fixture.detectChanges()` or
`fixture.autoDetectChanges()` plus `await fixture.whenStable()`;
`settle()` waits a few macrotasks instead of `whenStable()` while an HTTP
request is still unflushed (an open request counts as a pending task).
`tsconfig.spec.json` switches to CommonJS / `node` resolution for Jest.

- `tests/unit/`: stores, components (`componentRef.setInput()` works for
  signal inputs), `model()` through a host component, the guard via
  `TestBed.runInInjectionContext()`, HTTP with `HttpTestingController`, each demo.
- `tests/integration/`: the real `appConfig` (zoneless, router, lazy routes,
  guard, redirect function, interceptor) with only the network mocked;
  `RouterTestingHarness` drives URLs, and the nav is clicked in the real
  `AppComponent`. Same journeys as `frontend/e2e`.
- `tests/regression/`: the synced shared suite, plus
  `zoneless.regression.spec.ts`, which fails if zone.js creeps back in.

`npm run test:unit`, `test:integration`, `test:regression`, or `npm test`.

## Common mistakes

- Updating plain component fields from timers, promises or library
  callbacks in a zoneless app: the view does not update. Use signals.
- Awaiting `fixture.whenStable()` in a zoneless test before flushing an
  `HttpTestingController` request: it waits forever.
- Reassigning a `@let` variable, or using it above its declaration.
- Mixing the zone and zoneless providers, or keeping `zone.js` in `polyfills`.
