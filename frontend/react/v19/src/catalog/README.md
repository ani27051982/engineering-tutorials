# Catalog (React 19)

**Concept.** Load data over HTTP, then filter, sort and add to a cart, all
derived from three pieces of state: the products, the query and the cart.

| File | What it shows |
|---|---|
| `productsApi.ts` | the one function that knows the URL (`/api/products.json`) |
| `CatalogPage.tsx` | the request started once, read with `use(promise)` under `<Suspense>` and an `ErrorBoundary`; `useDeferredValue` search and `useTransition` selects as in v18 |
| `ProductList.tsx` | a `memo` component, so urgent renders skip it |
| `CartSummary.tsx` | a presentational component fed by props |
| `../app/ErrorBoundary.tsx` | the class component that turns a rejected promise into "Could not load products" |

**React 19 idiom: `use(promise)` instead of a loading effect.**

```tsx
export function CatalogPage({ loadProducts = fetchProducts }) {
  const [productsPromise] = useState(() => loadProducts()); // started once
  return (
    <ErrorBoundary fallback={<p role="alert">Could not load products</p>}>
      <Suspense fallback={<p>Loading products…</p>}>
        <LoadedCatalog productsPromise={productsPromise} />
      </Suspense>
    </ErrorBoundary>
  );
}

function LoadedCatalog({ productsPromise }) {
  const products = use(productsPromise); // suspends until resolved, throws if rejected
  return <Catalog products={products} />;
}
```

The v18 `useProducts` hook (effect, `AbortController`, a
`loading / error / ready` union) is gone: Suspense owns "loading", the
error boundary owns "error", and the child only ever sees data.

The filters did not change: the search box updates urgently and the list
follows a `useDeferredValue` copy; the category and sort selects update the
list inside `startTransition`, and `isPending` dims it.

**StrictMode note.** In development React 19 calls the lazy `useState`
initialiser twice (and keeps one result), so `npm start` shows two requests
for `/api/products.json`; the production build makes one. A real app would
put the promise in a cache or a router loader instead.

**Common mistakes**

- Creating the promise inside the component that calls `use()`
  (`use(fetchProducts())`): each retry creates a new promise, so the page
  suspends forever. Create it in a parent, a cache or a loader.
- No error boundary above `use()`: a rejected promise unmounts the whole
  app (and reaches `onUncaughtError`).
- Putting the controlled search input's own state inside
  `startTransition`: the input lags. Keep the input urgent, defer the list.
- Storing the filtered list in state and syncing it with an effect.
  Compute it during render (`useMemo` if expensive).
