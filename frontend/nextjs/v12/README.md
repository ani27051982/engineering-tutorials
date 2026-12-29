# Next.js 12 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--nextjs-v12.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Next.js 12 (October 2021, last minor 12.3 in September 2022) is the last
major release built only on the **Pages Router**. Its headline changes: the
Rust-based **SWC** compiler replaced Babel (and, opt-in, Terser), **middleware**
arrived (stable in 12.2), **React 18** became supported, `next/future/image`
previewed the modern image component, and **on-demand ISR** let you rebuild
static pages when data changes.

This folder builds the same five screens as every other frontend tutorial
(see `frontend/contracts/app.md`) the Next.js 12 way: `pages/`,
`getServerSideProps`, API routes and `middleware.ts`.

| | |
|---|---|
| Next.js | 12.3.7 (the final 12.x patch, includes the CVE-2025-29927 fix) |
| React | 18.2.0 |
| Node.js | 16 (`.nvmrc`) |
| Language | TypeScript 4.9 |
| Tests | Jest 29 through `next/jest` (SWC), Testing Library (React 14) |

## How to run

```bash
nvm use                 # Node 16
make install            # npm ci
make dev                # http://localhost:3000 (next dev)
make build              # next build
make test               # unit + integration + regression
npm run serve:e2e       # next start on $PORT (default 4400), production build
make test-e2e           # shared Playwright suite (Node 20+ and Chromium)
```

Telemetry is off in the Makefile (`NEXT_TELEMETRY_DISABLED=1`). Sign in with
`demo@example.com` / `Passw0rd!`. Set `SESSION_SECRET` (and
`SESSION_COOKIE_SECURE=true` behind HTTPS) for anything but local use.

## Layout

```
src/
├── pages/                  routes: one file per URL (Pages Router)
│   ├── _app.tsx            wraps every page: global CSS + layout with the nav
│   ├── _document.tsx       the HTML shell (lang="en")
│   ├── index.tsx todos.tsx catalog.tsx login.tsx dashboard.tsx 404.tsx
│   ├── whats-new/index.tsx whats-new/isr.tsx
│   └── api/                API routes: login, logout, middleware-demo, revalidate
├── middleware.ts           redirect signed-out /dashboard requests (Edge runtime)
├── todos/ catalog/ auth/ dashboard/ whats-new/   the lessons (each has a README)
├── layout/                 nav, route progress, route-announcer fix, site constants
├── server/data.ts          reads data/*.json on the server
├── logic/                  shared pure logic (synced, do not edit)
└── styles/globals.css
data/                       demo data (generated, do not edit)
```

## Lessons

| Lesson | Route | Files | Concepts |
|---|---|---|---|
| [Todos](src/todos/README.md) | `/todos` | `pages/todos.tsx`, `todos/*` | Static page, client state, immutable updates |
| [Catalog](src/catalog/README.md) | `/catalog` | `pages/catalog.tsx`, `catalog/*`, `server/data.ts` | `getServerSideProps`, props as JSON, router events |
| [Auth](src/auth/README.md) | `/login` | `pages/login.tsx`, `pages/api/login.ts`, `auth/*`, `middleware.ts` | API routes, signed httpOnly cookie, middleware |
| [Dashboard](src/dashboard/README.md) | `/dashboard` | `pages/dashboard.tsx`, `dashboard/*` | Server-side guard and redirect, server-computed props |
| [What's new](src/whats-new/README.md) | `/whats-new` | `pages/whats-new/*`, `whats-new/*` | Middleware, React 18, future image, on-demand ISR, SWC |

## What's new demos

- **Middleware**: a button calls `/api/middleware-demo`; the response carries
  `x-handled-by: middleware`, added by `src/middleware.ts` before the route ran.
- **React 18**: `useTransition` keeps an input responsive while 5,000 numbers
  are filtered; `useId` labels it.
- **next/future/image**: one `<img>` with native lazy loading, resizable.
- **On-demand ISR**: read the build-time stamp of `/whats-new/isr`, press
  *Revalidate it now* (`res.revalidate`), read the new stamp.
- **SWC**: explained only; it compiled the page you are reading.

## Upgrading from v11

There is no v11 folder; compared with a typical Next.js 11 app:

- `.babelrc` is gone: SWC compiles everything, and `next/jest` uses it for tests too.
- `_middleware.ts` inside `pages/` (12.0 beta) became one `middleware.ts`
  next to `pages/` with a `matcher` (12.2). This project uses the stable form.
- React 18 replaces React 17 (`createRoot` under the hood, automatic batching).
- `swcMinify: true` replaces Terser in `next.config.js`.
- `res.revalidate()` (on-demand ISR) is new; `revalidate: N` still works.

The [v13 folder](../v13/README.md) moves everything to the App Router.

## Tests

```
tests/
├── unit/          one piece at a time: session tokens, cookie headers, middleware,
│                  data loader, API route handlers, each component and demo
├── integration/   _app + pages + real next/link with a stand-in router; the todos,
│                  catalog (real getServerSideProps and data) and sign-in journeys,
│                  with fetch routed to the real API handlers in-process
├── regression/    shared golden fixtures (synced) + route-announcer regression
└── helpers/       fake API request/response, stand-in router
```

Components run in jsdom; server files start with a `@jest-environment node`
docblock. Jest runs with `--maxWorkers=2`. The browser journeys live in
`frontend/e2e` and run in CI with `make test-e2e`.

## Common mistakes

- Importing `fs` or `crypto` from a component: only `getServerSideProps`,
  `getStaticProps` and API routes run on the server.
- Treating middleware as the security boundary (see `src/auth/README.md`).
- Using `<Link>` without a child `<a>` in Next.js 12 (that arrived in 13).
- Testing for "no alert" in a Next.js app: Next mounts a route announcer with
  `role="alert"`. `src/layout/AnnouncerRoleFix.tsx` drops that role and keeps
  `aria-live="assertive"`, so screen readers still hear page changes and the
  app's own alerts are the only ones on the page.
