# Catalog (Next.js 15)

**Concept.** An async Server Component loads the products on the server and
hands them to a Client Component that does the searching, sorting and cart.
In 15 the page also awaits its `searchParams` Promise, so a filtered view
is a URL, and the filters sit in a `next/form` `<Form>`.
The route's special files handle the other states: `loading.tsx` while the
data loads, `error.tsx` if it fails, and `layout.tsx` keeps the heading.

## Files

| File | Role |
|---|---|
| `src/app/catalog/page.tsx` | `metadata` + re-exports the page |
| `query.ts` | `parseCatalogQuery(await searchParams)` |
| `src/app/catalog/layout.tsx` | `<h1>Catalog</h1>` above every state |
| `src/app/catalog/loading.tsx` | `Loading products…` (an automatic Suspense boundary) |
| `src/app/catalog/error.tsx` | `Could not load products` (an automatic error boundary) |
| `CatalogPage.tsx` | `async` Server Component: `await loadProducts()`, `await searchParams` |
| `CatalogError.tsx` | The error UI, with a retry that refreshes the route |
| `CatalogView.tsx` | `'use client'`: query and cart state |
| `CatalogControls.tsx` | The filters, inside a `next/form` `<Form>` |
| `ProductList.tsx`, `CartSummary.tsx` | Client UI pieces |
| `src/server/data.ts` | Reads `data/*.json` (`import 'server-only'`) |

## The Next.js 15 idiom

```tsx
// src/catalog/CatalogPage.tsx (Server Component, the page itself)
export async function CatalogPage({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const [products, params] = await Promise.all([loadProducts(), searchParams]);
  const query = parseCatalogQuery(params);
  return <CatalogView key={JSON.stringify(query)} products={products} initialQuery={query} />;
}

// src/catalog/CatalogControls.tsx (Client Component)
<Form action="/catalog">                    {/* next/form, new in 15 */}
  <input name="search" value={query.search} onChange={…} />
  <select name="category" …/> <select name="sort" …/>
  <button type="submit">Update link</button>
</Form>
```

`searchParams` is a **Promise** in 15. Awaiting it makes the page dynamic,
so the `export const dynamic = 'force-dynamic'` of v13/v14 is gone. The list
still filters live in the browser as you type; submitting the `<Form>`
(Enter or *Update link*) navigates client-side to
`/catalog?search=…&category=…&sort=…`, a link that renders already filtered
on the server. `parseCatalogQuery` treats the URL as user input (an unknown
`sort` falls back to name).

**Why the `key`.** When only the search params change, the App Router keeps
the page mounted: `useState(initialQuery)` would ignore the new prop, and
following the *Catalog* link from `/catalog?search=set` would show `/catalog`
in the address bar above a list that is still filtered. The `key` ties the
state to the URL. The price is that the in-memory cart starts empty again
whenever the URL's query changes.

## Common mistakes

- Passing functions or class instances from a Server to a Client Component:
  props crossing the boundary must be serialisable.
- `error.tsx` without `'use client'`: error boundaries are client code.
- Calling only `reset()` in `error.tsx`: it re-renders the boundary but does
  not re-run the Server Component. Refresh the router as well.
- Starting state from the URL (`useState(initialQuery)`) without a `key`: the
  state outlives a navigation that only changes the search params.
- Reading `searchParams.search` without awaiting `searchParams` first.
- Using `<Form>` for a POST: it is for GET navigations; give a mutation a
  Server Action instead.
- Letting people type into server-rendered controlled inputs before
  hydration: the text appears but React's state never sees it. The controls
  and cart buttons render disabled until `useHydrated()` turns true.
