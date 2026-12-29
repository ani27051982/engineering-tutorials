# Next.js 13 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--nextjs-v13.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Next.js 13 (October 2022, last minor 13.5 in September 2023) introduced the
**App Router**: the `app/` directory with nested layouts, **React Server
Components** by default, `'use client'` for interactive parts, special files
(`loading.tsx`, `error.tsx`, `not-found.tsx`), **streaming**, **route
handlers** and the **Metadata API**. The App Router was beta in 13.0 and
became stable in 13.4. `next/image` and `next/link` were modernised, and
Turbopack appeared as an alpha.

This folder builds the same five screens as v12, but every route moved from
`src/pages` to `src/app`.

| | |
|---|---|
| Next.js | 13.5.11 (the final 13.x patch, includes the CVE-2025-29927 fix) |
| React | 18.2.0 (the App Router runs the React canary that Next.js bundles) |
| Node.js | 18 (`.nvmrc`) |
| Language | TypeScript 5.2 |
| Tests | Jest 29 through `next/jest` (SWC), Testing Library (React 14) |

## How to run

```bash
nvm use                 # Node 18
make install            # npm ci
make dev                # http://localhost:3000 (next dev)
make build              # next build
make test               # unit + integration + regression
npm run serve:e2e       # next start on $PORT (default 4400), production build
make test-e2e           # shared Playwright suite (Node 20+ and Chromium)
```

Telemetry is off in the Makefile. Sign in with `demo@example.com` /
`Passw0rd!`. Set `SESSION_SECRET` (and `SESSION_COOKIE_SECURE=true` behind
HTTPS) for anything but local use. `next build` suggests installing `sharp`
for image optimisation in production; the tutorial keeps the built-in
fallback to stay dependency-light.

## Layout

```
src/
├── app/                      routes: a folder per URL segment, page.tsx makes it public
│   ├── layout.tsx            root layout: <html>, <body>, nav, metadata (replaces _app + _document)
│   ├── page.tsx not-found.tsx
│   ├── todos/page.tsx  login/page.tsx  dashboard/page.tsx  whats-new/page.tsx
│   ├── catalog/              layout.tsx page.tsx loading.tsx error.tsx
│   └── api/                  route handlers: login, logout, whats-new/{static,dynamic}-time
├── middleware.ts             redirect signed-out /dashboard requests (Edge runtime)
├── todos/ catalog/ auth/ dashboard/ whats-new/   the lessons (each has a README)
├── layout/                   nav (client), site shell, route-announcer fix, constants
├── server/data.ts            reads data/*.json (import 'server-only')
├── logic/                    shared pure logic (synced, do not edit)
└── styles/globals.css
```

Route files stay thin and import the lesson code from `src/<lesson>/`, so
each lesson's code sits together; the App Router would also let you colocate
it inside `app/<route>/`, because only `page.tsx` and `route.ts` are public.

## Lessons

| Lesson | Route | Files | Concepts |
|---|---|---|---|
| [Todos](src/todos/README.md) | `/todos` | `app/todos/page.tsx`, `todos/*` | Server page + `'use client'` component |
| [Catalog](src/catalog/README.md) | `/catalog` | `app/catalog/*`, `catalog/*`, `server/data.ts` | Async Server Component, `loading.tsx`, `error.tsx`, nested layout, `dynamic` |
| [Auth](src/auth/README.md) | `/login` | `app/login/page.tsx`, `app/api/*/route.ts`, `auth/*`, `middleware.ts` | Route handlers, `response.cookies.set`, middleware |
| [Dashboard](src/dashboard/README.md) | `/dashboard` | `app/dashboard/page.tsx`, `dashboard/*` | `cookies()`, `redirect()`, server-only computation |
| [What's new](src/whats-new/README.md) | `/whats-new` | `app/whats-new/page.tsx`, `whats-new/*` | RSC, streaming, route handlers, image, link, metadata |

## What's new demos

- **Server and Client Components**: a server-rendered timestamp next to a
  client counter; *Render the server parts again* (`router.refresh()`)
  updates the time and keeps the count.
- **Streaming**: an 800 ms async Server Component inside `<Suspense>`; the
  rest of the page arrives first.
- **Route handlers**: a static GET handler returns its build time on every
  call; a `force-dynamic` one returns the current time.
- **next/image**, **next/link**, **Metadata API**: see the page.

## Upgrading from v12

What changed in this code compared with `../v12`:

| v12 (Pages Router) | v13 (App Router) |
|---|---|
| `pages/_app.tsx` + `_document.tsx` | `app/layout.tsx` (root layout owns `<html>`/`<body>`) |
| `pages/catalog.tsx` + `getServerSideProps` | `app/catalog/page.tsx`, an `async` Server Component awaiting `loadProducts()` |
| Router events for "Loading products…" | `app/catalog/loading.tsx` (streamed Suspense fallback) |
| `products: null` prop on failure | `app/catalog/error.tsx` error boundary |
| `pages/api/login.ts` (`req`, `res.setHeader`) | `app/api/login/route.ts` (`Request` → `NextResponse`, `response.cookies.set`) |
| `req.cookies` + `{ redirect }` in `getServerSideProps` | `cookies()` + `redirect()` in the Server Component |
| `<Link href><a>…</a></Link>` | `<Link href>…</Link>` |
| `<Head><title>` per page | `export const metadata` + a title template |
| `useRouter` from `next/router` | `usePathname` / `useRouter` from `next/navigation` |
| `request.cookies.get(name)` returns a string | returns `{ name, value }`; use `.has(name)` |
| `next/future/image` | `next/image` |
| on-demand ISR demo | removed (still available: `revalidatePath` in 13.4+) |
| everything is client code | only `'use client'` files and what they import ship JavaScript |

## Tests

```
tests/
├── unit/          session, cookie options, middleware, data loader, route handlers,
│                  components, route files (layout/loading/error), demos
├── integration/   site shell + pages + real next/link (stand-in App Router); todos,
│                  catalog (awaiting the real Server Component), sign-in journey with
│                  fetch routed to the real route handlers and a cookie jar behind cookies()
├── regression/    shared golden fixtures (synced) + route-announcer regression
└── helpers/       stand-in router, fetch helpers, a jsdom environment with Web fetch classes
```

Async Server Components are tested by awaiting them (`render(await
CatalogPage())`). `next/headers` is mocked with a cookie jar; `redirect()`
is observed through the error it throws. `server-only` maps to an empty
module in Jest. Jest runs with `--maxWorkers=2`.

## Common mistakes

- Adding `'use client'` high up the tree: everything that file imports becomes
  client code. (Server Components passed in as `children` do not.)
- Importing `src/server/data.ts` from a Client Component: `server-only` turns
  that into a build error (on purpose).
- Assuming GET route handlers and pages without dynamic functions run per
  request: in 13 they are static unless they read the request or opt out.
- Testing for "no alert" in a Next.js app: the App Router mounts a route
  announcer with `role="alert"` (in a shadow root). `AnnouncerRoleFix` drops
  that role and keeps `aria-live="assertive"`, so screen readers still hear
  page changes and the app's own alerts are the only ones on the page.
