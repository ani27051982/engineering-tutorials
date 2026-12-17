# Catalog (Next.js 12)

**Concept.** Load data on the server, interact with it in the browser.
`getServerSideProps` reads `data/products.json` on every request (it stands
in for a database query) and hands the products to the page as props; the
search box, the selects and the cart are client state.

## Files

| File | Role |
|---|---|
| `src/pages/catalog.tsx` | `getServerSideProps` + the page |
| `src/server/data.ts` | Reads `data/*.json` with `fs` (server only) |
| `CatalogView.tsx` | Query and cart state, derived lists with `useMemo` |
| `CatalogControls.tsx` | Search, Category and Sort by controls |
| `ProductList.tsx` | Products with price, stock and add buttons |
| `CartSummary.tsx` | Count, total, Clear cart |
| `src/layout/RouteProgress.tsx` | "Loading products…" while navigating here |

## The Next.js 12 idiom

```tsx
export const getServerSideProps: GetServerSideProps<CatalogPageProps> = async () => {
  try {
    return { props: { products: await loadProducts() } };
  } catch {
    return { props: { products: null } }; // page shows "Could not load products"
  }
};
```

`getServerSideProps` and everything only it imports (`fs`, `path`) are removed
from the browser bundle by the compiler. There is no loading state on the page
itself: on a client-side navigation the router fetches the props as JSON
(`/_next/data/...`) and keeps the old page on screen until they arrive, so the
loading line lives in the layout and listens to `router.events`. The App
Router (Next.js 13) replaces this with `loading.tsx` and streaming.

## Common mistakes

- Fetching your own API route from `getServerSideProps` (`fetch('/api/...')`):
  you are already on the server; call the data function directly.
- Returning non-serialisable props (a `Date`, `undefined`): props travel as JSON.
- Putting the filter in `getServerSideProps` via the query string: every
  keystroke would become a server round trip.
- Letting people type into server-rendered controlled inputs before
  hydration: the text appears but React's state never sees it. The controls
  and cart buttons render disabled until `useHydrated()` turns true.
