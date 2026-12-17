# What's new in Next.js 15

Next.js 15.0 shipped in October 2024, followed by 15.1 (December 2024),
15.2 (February 2025), 15.3 (April 2025), 15.4 (July 2025) and 15.5 (August
2025). The page `/whats-new` explains each feature and runs a demo inside a
`data-testid="whatsnew-demo"` box.

| Feature | Release | Demo |
|---|---|---|
| React 19, `useActionState` | 15.0 (React 19 stable from 15.1) | `ShoutForm.tsx` + `shout` (`actions.ts`); `isPending` on the button. Sign-in uses it too |
| Async request APIs | 15.0 | `app/whats-new/page.tsx` awaits `searchParams`; `GreetingDemo.tsx` greets `?name=` |
| `next/form` | 15.0 | `GreetingDemo.tsx`, and the catalogue filters (`src/catalog/CatalogControls.tsx`) |
| GET route handlers and `fetch` uncached by default | 15.0 | `TimeDemo.tsx` calls `app/api/whats-new/time/route.ts` |
| `after()` | 15.1 stable (experimental in 15.0) | The page logs each visit, `signIn` each sign-in; `AfterDemo.tsx` lists them |
| `instrumentation.ts` stable, `onRequestError` | 15.0 | `src/instrumentation.ts` records the start time; `InstrumentationDemo.tsx` shows it |
| `next.config.ts` | 15.0 | This project's config |
| Turbopack for `next dev` | stable in 15.0 | `npm start` runs `next dev --turbopack` (mentioned only) |
| `next build --turbopack`, Node.js middleware | beta / stable in 15.5 | Mentioned only |

```ts
// src/app/whats-new/page.tsx
export default async function WhatsNewRoute({ searchParams }: { searchParams: Promise<Params> }) {
  const { name } = await searchParams;          // a Promise since 15
  after(() => recordEvent('visit'));             // runs once the response is sent
  return <WhatsNew name={…} />;
}

// src/app/api/whats-new/time/route.ts: runs per request in 15 (cached at build time in 14)
export function GET() {
  return Response.json({ now: new Date().toISOString() });
}
```

```ts
// src/instrumentation.ts
export function register() {
  if (process.env.NEXT_RUNTIME === 'nodejs') markServerStarted();
}
export const onRequestError: Instrumentation.onRequestError = (error, request, context) => { … };
```

The event log lives in server memory: fine for one `next start` process,
not for production, where `after()` would send it to a logging service.

## Common mistakes

- Relying on 14's caching: add `export const dynamic = 'force-static'` (or
  `revalidate`) to a GET handler, or `cache: 'force-cache'` to a `fetch`,
  when you do want caching.
- Destructuring `params`/`searchParams` without `await`.
- Using `after()` for work the response depends on: it runs too late for that.
- Doing heavy work at the top level of `instrumentation.ts` instead of in
  `register()`, or importing Node-only modules without checking
  `NEXT_RUNTIME` (it also runs in the Edge runtime).
