# Next.js 15 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--nextjs-v15.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Next.js 15 (October 2024; 15.1 in December 2024 through 15.5 in August 2025)
moved the App Router to **React 19** (`useActionState`, actions as
first-class form props), made the **request APIs asynchronous** (`await
cookies()`, `await params`, `await searchParams`), and turned the caching
defaults around: `fetch()`, **GET route handlers** and the client router
cache for pages are **no longer cached unless you opt in**. It added
`next/form`, `after()` (stable in 15.1), stable `instrumentation.ts` with
`onRequestError`, `next.config.ts`, and a stable **Turbopack** for
`next dev`.

This folder is v14 upgraded to 15: the same lessons, written the 15 way.

| | |
|---|---|
| Next.js | 15.5.31 (latest 15.x when written) |
| React | 19.2.9 (React 19 is the stable baseline of 15) |
| Node.js | 22 (`.nvmrc`); 15 needs 18.18 or later |
| Language | TypeScript 5.9, `next.config.ts` |
| Tests | Jest 29 through `next/jest` (SWC), Testing Library (React 16.3) against React 19 |

## How to run

```bash
nvm use                 # Node 22
make install            # npm ci
make dev                # http://localhost:3000 (next dev --turbopack)
make build              # next build (webpack; --turbopack builds are beta in 15.5)
make test               # unit + integration + regression
npm run serve:e2e       # next start on $PORT (default 4400), production build
make test-e2e           # shared Playwright suite (needs Chromium)
```

Telemetry is off in the Makefile. Sign in with `demo@example.com` /
`Passw0rd!`. Set `SESSION_SECRET` (and `SESSION_COOKIE_SECURE=true` behind
HTTPS) for anything but local use.

## Layout

```
src/
├── app/                      routes (App Router)
│   ├── layout.tsx            root layout: <html>, <body>, nav, metadata, viewport
│   ├── page.tsx not-found.tsx
│   ├── todos/page.tsx  login/page.tsx  dashboard/page.tsx
│   ├── whats-new/page.tsx    awaits searchParams, schedules after()
│   ├── catalog/              layout.tsx page.tsx loading.tsx error.tsx
│   └── api/whats-new/time/route.ts   an uncached GET route handler
├── instrumentation.ts        register() + onRequestError (stable in 15)
├── middleware.ts             redirect signed-out /dashboard requests
├── auth/actions.ts           Server Actions: signIn (logs with after()), signOut
├── todos/ catalog/ auth/ dashboard/ whats-new/   the lessons (each has a README)
├── layout/                   nav, site shell, useHydrated, route-announcer fix
├── server/                   data.ts reads data/*.json; started.ts (instrumentation)
└── logic/                    shared pure logic (synced, do not edit)
next.config.ts                typed config (new in 15)
```

## Lessons

| Lesson | Route | Files | Concepts |
|---|---|---|---|
| [Todos](src/todos/README.md) | `/todos` | `app/todos/page.tsx`, `todos/*` | Server page + `'use client'` component |
| [Catalog](src/catalog/README.md) | `/catalog` | `app/catalog/*`, `catalog/*` | Async Server Component, `await searchParams`, `next/form`, `loading.tsx`, `error.tsx` |
| [Auth](src/auth/README.md) | `/login` | `app/login/page.tsx`, `auth/*`, `middleware.ts` | Server Actions, `useActionState`, `await cookies()`, `after()` |
| [Dashboard](src/dashboard/README.md) | `/dashboard` | `app/dashboard/page.tsx`, `dashboard/*` | `await cookies()`, `redirect()`, sign-out form action |
| [What's new](src/whats-new/README.md) | `/whats-new` | `app/whats-new/page.tsx`, `whats-new/*`, `instrumentation.ts` | React 19, async APIs, caching defaults, `after()`, instrumentation |

## What's new demos

- **React 19 `useActionState`**: *Shout on the server*; the button reads
  `isPending` from the hook. Sign-in uses the same hook.
- **Async request APIs + `next/form`**: *Greet me* submits a GET `<Form>`
  to `/whats-new?name=…`; the page awaits `searchParams`. The catalogue's
  filters are a `<Form>` too: *Update link* (or Enter) turns the current
  filter into a shareable `/catalog?search=…` URL, and that URL renders
  already filtered on the server.
- **Uncached by default**: *Ask the server for the time* calls
  `GET /api/whats-new/time`. Each answer is new; in 14 the same handler
  would have been frozen at build time.
- **`after()`**: each page view and each sign-in is logged after the
  response is sent; the list shows them on the next load.
- **`instrumentation.ts`**: `register()` stored the server's start time,
  shown on the page; `onRequestError` logs server errors with their route.
- **Turbopack dev (stable), `next build --turbopack` (beta in 15.5),
  Node.js middleware (stable in 15.5)**: explained only.

### Why the caching change matters

In 14, `fetch()` in a Server Component defaulted to `cache: 'force-cache'`,
and a GET route handler that did not read the request was rendered once at
build time. Both surprised people with stale data. 15 makes them dynamic by
default: you opt in to caching per call (`fetch(url, { cache:
'force-cache' })`), per route (`export const dynamic = 'force-static'`,
`export const revalidate = 60`) or with `'use cache'` (experimental). The
client router cache also stopped reusing page segments for 30 seconds
(`staleTimes.dynamic` is now 0), so following a link to a page you already
visited shows fresh server data (the browser's Back and Forward buttons still
reuse the cached page). Static pages (`/`, `/todos`, `/login` here) are still
prerendered: what changed is the default for data, not for pages.

## Upgrading from v14

What changed in this code compared with `../v14`:

| v14 | v15 |
|---|---|
| `next.config.js` | `next.config.ts` typed with `NextConfig` |
| `useFormState` (`react-dom`, canary) + `useFormStatus` button | `useActionState` from `react`, with `isPending` |
| controlled login inputs | uncontrolled inputs; React 19 resets the form after an action, so the action returns `email` for `defaultValue` |
| `cookies().set(...)`, `cookies().get(...)` | `(await cookies()).set(...)`, `currentUser()` is `async` |
| `export const dynamic = 'force-dynamic'` on `/catalog` | the page awaits `searchParams`, which already makes it dynamic |
| catalogue query only in client state | also read from the URL; controls wrapped in `next/form` `<Form>` |
| sign-in has no side work | `after(() => recordEvent('sign-in'))` |
| What's new: Server Actions + `revalidatePath`, form hooks, `viewport` | React 19, async APIs, `next/form`, caching defaults, `after()`, instrumentation |
| `next dev` | `next dev --turbopack` |
| React 18.2 in `package.json`, canary at runtime; Jest mapped to the canary | React 19.2 everywhere; Jest uses the installed React |
| Node 20, TypeScript 5.4 | Node 22, TypeScript 5.9 |

The codemod `npx @next/codemod@canary upgrade latest` does most of the
async-API rewrite; where it cannot, it leaves `UnsafeUnwrapped` casts to
remove by hand. Middleware, the session token, todos and the dashboard UI
are unchanged.

## Tests

```
tests/
├── unit/          session, cookie options, middleware, data loader, Server Actions
│                  (cookies() resolves to a jar, after() runs at once), LoginForm with
│                  a fake action, catalogue URL query + next/form, route handler,
│                  instrumentation, components and demos, server HTML before hydration
├── integration/   site shell + pages + real next/link; todos; catalog (awaiting the
│                  page with a searchParams Promise); the sign-in journey through the
│                  real actions, middleware and dashboard
├── regression/    shared golden fixtures (synced) + route-announcer regression
└── helpers/       stand-in router, cookie jar, followRedirects(), jsdom + Web fetch env
```

Notes on testing 15 in Jest:

- `next/link` and `next/form` resolve to their Pages Router versions in
  Jest; `jest.config.js` maps them to the App Router ones the bundler uses.
  Their router internals import the RSC client, which is stubbed
  (`tests/helpers/rsc-client-stub.ts`), and need `TextEncoder`/`fetch`, so
  the default environment is jsdom plus Node's Web classes.
- Since 15.3 `<Link>` dispatches to the router's action queue rather than
  calling `router.push`, so the navigation test mocks
  `dispatchNavigateAction`. `<Form>` still calls `router.push`.
- `isRedirectError` moved to `next/dist/client/components/redirect-error`.
- Async Server Components are awaited, then rendered: `render(await
  Page({ searchParams: Promise.resolve({...}) }))`.

## Common mistakes

- Reading `searchParams.search` without `await`: in 15 it is a Promise (the
  synchronous access that 15.0 still allowed with a warning is gone in 16).
- Calling `cookies().set()` without `await`.
- Expecting a GET route handler or `fetch()` to be cached as in 14.
- Doing slow logging before `redirect()` instead of inside `after()`.
- Keeping controlled inputs with `useActionState` and wondering why React
  19's automatic form reset does nothing, or uncontrolled ones and losing
  the email: return what the form should show from the action.
- Testing for "no alert" in a Next.js app: the App Router's route announcer
  has `role="alert"`; `AnnouncerRoleFix` drops it and keeps `aria-live`.
