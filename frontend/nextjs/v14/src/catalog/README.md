# Catalog (Next.js 14)

**Concept.** An async Server Component loads the products on the server and
hands them to a Client Component that does the searching, sorting and cart.
The route's special files handle the other states: `loading.tsx` while the
data loads, `error.tsx` if it fails, and `layout.tsx` keeps the heading.

## Files

| File | Role |
|---|---|
| `src/app/catalog/page.tsx` | Route config (`dynamic`, `metadata`) + the page |
| `src/app/catalog/layout.tsx` | `<h1>Catalog</h1>` above every state |
| `src/app/catalog/loading.tsx` | `Loading products…` (an automatic Suspense boundary) |
| `src/app/catalog/error.tsx` | `Could not load products` (an automatic error boundary) |
| `CatalogPage.tsx` | `async` Server Component: `await loadProducts()` |
| `CatalogError.tsx` | The error UI, with a retry that refreshes the route |
| `CatalogView.tsx` | `'use client'`: query and cart state |
| `CatalogControls.tsx`, `ProductList.tsx`, `CartSummary.tsx` | Client UI pieces |
| `src/server/data.ts` | Reads `data/*.json` (`import 'server-only'`) |

## The Next.js 14 idiom (unchanged from 13)

```tsx
// src/catalog/CatalogPage.tsx (Server Component)
export async function CatalogPage() {
  const products = await loadProducts(); // fs on the server; throws -> error.tsx
  return <CatalogView products={products} />;
}

// src/app/catalog/page.tsx
export const dynamic = 'force-dynamic'; // read the file per request, like a query
export default CatalogPage;
```

As in v13 (and unlike v12), the data is awaited in the
component. With `dynamic = 'force-dynamic'` the HTML streams: `loading.tsx`
arrives first, the products follow. Without it Next.js would prerender the
page once at build time, because it uses no request data.

## Common mistakes

- Passing functions or class instances from a Server to a Client Component:
  props crossing the boundary must be serialisable.
- `error.tsx` without `'use client'`: error boundaries are client code.
- Calling only `reset()` in `error.tsx`: it re-renders the boundary but does
  not re-run the Server Component. Refresh the router as well.
- Expecting route segment config (`dynamic`, `revalidate`) to work when
  re-exported from another file: write it in `page.tsx` itself.
- Letting people type into server-rendered controlled inputs before
  hydration: the text appears but React's state never sees it. The controls
  and cart buttons render disabled until `useHydrated()` turns true.
