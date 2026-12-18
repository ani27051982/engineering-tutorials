# Next.js 14 tutorial

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/frontend--nextjs-v14.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/frontend.yml)

Next.js 14 (October 2023; 14.1 in January and 14.2 in April 2024) kept the
App Router of 13 and made its mutation story stable: **Server Actions**
(`'use server'` functions that forms post to), with `useFormState` and
`useFormStatus` from the React canary that Next.js bundles, and
`revalidatePath` to refresh cached pages after a change. Metadata gained a
separate **`viewport`** export, **Partial Prerendering** appeared as a
developer preview, Turbopack kept maturing, and Node.js 18.17 became the
minimum.

This folder is v13 with sign-in and sign-out rewritten as Server Actions.

| | |
|---|---|
| Next.js | 14.2.35 (the final 14.x patch, includes the CVE-2025-29927 fix) |
| React | 18.2.0 in `package.json`; the App Router runs the React canary bundled in Next.js |
| Node.js | 20 (`.nvmrc`) |
| Language | TypeScript 5.4 |
| Tests | Jest 29 through `next/jest` (SWC), Testing Library (React 16) against the bundled React canary |

## How to run

```bash
nvm use                 # Node 20
make install            # npm ci
make dev                # http://localhost:3000 (next dev)
make build              # next build
make test               # unit + integration + regression
npm run serve:e2e       # next start on $PORT (default 4400), production build
make test-e2e           # shared Playwright suite (Node 20+ and Chromium)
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
│   ├── todos/page.tsx  login/page.tsx  dashboard/page.tsx  whats-new/page.tsx
│   └── catalog/              layout.tsx page.tsx loading.tsx error.tsx
├── middleware.ts             redirect signed-out /dashboard requests (Edge runtime)
├── auth/actions.ts           Server Actions: signIn, signOut
├── whats-new/actions.ts      Server Actions: addLike, shout
├── todos/ catalog/ auth/ dashboard/ whats-new/   the lessons (each has a README)
├── layout/                   nav, site shell, useHydrated, route-announcer fix
├── server/data.ts            reads data/*.json (import 'server-only')
└── logic/                    shared pure logic (synced, do not edit)
```

There is no `app/api/` any more: the forms post to Server Actions.

## Lessons

| Lesson | Route | Files | Concepts |
|---|---|---|---|
| [Todos](src/todos/README.md) | `/todos` | `app/todos/page.tsx`, `todos/*` | Server page + `'use client'` component |
| [Catalog](src/catalog/README.md) | `/catalog` | `app/catalog/*`, `catalog/*` | Async Server Component, `loading.tsx`, `error.tsx` |
| [Auth](src/auth/README.md) | `/login` | `app/login/page.tsx`, `auth/*`, `middleware.ts` | Server Actions, `useFormState`, `useFormStatus`, `cookies().set` |
| [Dashboard](src/dashboard/README.md) | `/dashboard` | `app/dashboard/page.tsx`, `dashboard/*` | `cookies()`, `redirect()`, sign-out form action |
| [What's new](src/whats-new/README.md) | `/whats-new` | `app/whats-new/page.tsx`, `whats-new/*` | Server Actions, `revalidatePath`, form hooks, `viewport` |

## What's new demos

- **Server Actions + revalidatePath**: *Like this release* posts to
  `addLike`; the prerendered page is revalidated and comes back with the new
  count, with or without JavaScript.
- **useFormState / useFormStatus**: *Shout on the server* returns state to
  the form; the button disables itself while the action runs.
- **viewport**: read the `<meta name="theme-color">` generated from the
  root layout's `viewport` export.
- **Partial Prerendering**, **Turbopack**: explained only.

## Upgrading from v13

What changed in this code compared with `../v13`:

| v13 | v14 |
|---|---|
| `app/api/login/route.ts` + `fetch` from `LoginForm` | `signIn` Server Action in `auth/actions.ts`; `<form action={formAction}>` with `useFormState` |
| `app/api/logout/route.ts` + `SignOutButton` (`fetch`, client) | `signOut` Server Action; `SignOutForm` is a Server Component |
| `response.cookies.set()` in a route handler | `cookies().set()` inside the action |
| `window.location.assign('/dashboard')` after sign-in | `redirect('/dashboard')` in the action; setting the cookie clears the router cache |
| sign-in button disabled until hydration | not needed: the form posts natively before hydration (progressive enhancement) |
| `pending` state by hand | `useFormStatus()` in `SubmitButton` |
| What's new: RSC, streaming, route handlers, image, link, metadata | Server Actions, form hooks, `revalidatePath`, `viewport` |
| `metadata` only | plus `export const viewport` (theme colour) |
| Node 18, TypeScript 5.2 | Node 20, TypeScript 5.4 |
| Jest uses `react@18.2` | Jest maps `react`/`react-dom` to `next/dist/compiled/react*`, the canary the App Router runs |

Todos, catalog, middleware, the session token and the dashboard page are
unchanged, which is the point: 14 is an incremental release.

## Tests

```
tests/
├── unit/          session, cookie options, middleware, data loader, Server Actions
│                  (called as functions, cookies() backed by a jar), LoginForm with a
│                  fake action, components, route files, demos, server HTML before hydration
├── integration/   site shell + pages + real next/link; todos; catalog (awaiting the
│                  Server Component); the sign-in journey through the real actions,
│                  middleware and dashboard
├── regression/    shared golden fixtures (synced) + route-announcer regression
└── helpers/       stand-in router, cookie jar, followRedirects() for actions
```

`useFormState` only exists in the React canary, so `jest.config.js` points
`react` and `react-dom` at the copies inside `next/dist/compiled`, the same
build the App Router uses. An action that calls `redirect()` throws
`NEXT_REDIRECT`; `followRedirects()` in the tests plays the client router's
part and records the destination.

## Common mistakes

- Forgetting that Server Actions are public endpoints: validate and authorise
  inside them, even when the form validated first.
- Calling `useFormStatus()` outside a child of the `<form>`.
- Expecting the page to update after a mutation without `revalidatePath`.
- Testing App Router form hooks against the `react-dom@18.2` in
  `node_modules`: it has no `useFormState`.
- Testing for "no alert" in a Next.js app: the App Router's route announcer
  has `role="alert"`; `AnnouncerRoleFix` drops it and keeps `aria-live`.
