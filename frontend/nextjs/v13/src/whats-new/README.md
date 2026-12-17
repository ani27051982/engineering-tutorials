# What's new in Next.js 13

Next.js 13.0 shipped in October 2022 with the App Router in beta; 13.4 (May
2023) declared it stable and 13.5 (September 2023) is the last minor. The page
`/whats-new` explains each feature and runs a demo inside a
`data-testid="whatsnew-demo"` box.

| Feature | Release | Demo |
|---|---|---|
| App Router, React Server Components | 13.0 beta, stable in 13.4 | `ServerTime.tsx` (server) next to `Counter.tsx` (client); `RefreshButton.tsx` re-runs the server part |
| Streaming with Suspense / `loading.tsx` | 13.0 | `SlowServerData.tsx` inside `<Suspense>`; `/catalog` has a `loading.tsx` |
| Route handlers | 13.2 | `RouteHandlerDemo.tsx`: a static GET handler (cached at build) vs a dynamic one |
| New `next/image` | 13.0 | `ImageDemo.tsx` |
| `next/link` renders `<a>` | 13.0 | A `<Link>` with `className` and no child `<a>` |
| Metadata API | 13.2 | `MetadataDemo.tsx` reads the title built from `metadata` + the layout template |
| Turbopack, Server Actions | alpha/beta in 13 | Mentioned only |

```tsx
<Suspense fallback={<p>Waiting for slow server data…</p>}>
  <SlowServerData />  {/* async Server Component, streams in when ready */}
</Suspense>
```

## Common mistakes

- Expecting a GET route handler to run per request in 13: without request
  data or `dynamic = 'force-dynamic'` it is built once (Next.js 15 changes this).
- Importing a Server Component into a Client Component: it becomes client
  code. Pass it as `children` instead.
- `next/image` with a remote URL and no `images.remotePatterns` config.
