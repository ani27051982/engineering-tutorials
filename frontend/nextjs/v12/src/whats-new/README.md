# What's new in Next.js 12

Next.js 12.0 shipped in October 2021; 12.3 (September 2022) is the last
minor. The page `/whats-new` explains each feature and runs a demo inside a
`data-testid="whatsnew-demo"` box.

| Feature | Release | Demo |
|---|---|---|
| Middleware | 12.0 beta, stable in 12.2 | `MiddlewareDemo.tsx`: `/api/middleware-demo` returns a header that `src/middleware.ts` added |
| React 18 support | 12.0 experimental; React 18 stable from 12.1 | `TransitionDemo.tsx`: `useTransition` + `useId` |
| `next/future/image` | 12.2 experimental, stable in 12.3 | `FutureImageDemo.tsx`: one `<img>`, native lazy loading |
| On-demand ISR | 12.1 beta (`unstable_revalidate`), stable in 12.2 | `OnDemandIsrDemo.tsx` + `pages/api/revalidate.ts` + `pages/whats-new/isr.tsx` |
| SWC compiler | 12.0 (minifier opt-in via `swcMinify`) | No runtime demo: it compiles everything, tests included |

```ts
// pages/api/revalidate.ts
await res.revalidate('/whats-new/isr'); // rebuild the static page now
```

## Common mistakes

- Expecting on-demand ISR to change anything in `next dev`: in development
  `getStaticProps` runs on every request anyway. Try it after `next build`.
- Leaving a revalidate endpoint open in production: check a secret token.
- Importing Node modules (`fs`, `crypto`) in middleware: it runs in the Edge
  runtime. Keep it to cookies, headers and redirects.
- Using `next/future/image` without `alt`: it is required.
