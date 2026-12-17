# Catalog (React 17)

**Concept.** Load data over HTTP, then filter, sort and add to a cart, all
derived from three pieces of state: the products, the query and the cart.

| File | What it shows |
|---|---|
| `productsApi.ts` | the one function that knows the URL (`/api/products.json`) |
| `useProducts.ts` | a custom hook: `useEffect` + `AbortController`, a `loading / error / ready` union |
| `CatalogPage.tsx` | one query object in state, functional updates, `useMemo` for the filtered list, `useCallback` for a stable handler |
| `ProductList.tsx` | a `memo` component |
| `CartSummary.tsx` | a presentational component fed by props |

**React 17 idiom.** Filtering is synchronous: each keystroke updates the
query and re-renders the list in the same render. With twelve products
that is instant; React 18 adds `useDeferredValue` / `useTransition` for
lists that are not.

```tsx
const [query, setQuery] = useState<CatalogQuery>(DEFAULT_QUERY);
const visible = useMemo(() => filterProducts(products, query), [products, query]);
const update = (patch: Partial<CatalogQuery>) => setQuery((q) => ({ ...q, ...patch }));
```

**Effect cleanup in 17.** React 17 runs `useEffect` cleanups
*asynchronously*, after the screen updates. The loading hook's cleanup only
calls `controller.abort()`, so the timing does not matter. A cleanup that
reads `ref.current` would: copy the ref into a variable inside the effect.

**Common mistakes**

- Storing the filtered list in state and syncing it with an effect.
  Compute it (`useMemo` if it is expensive).
- `setQuery({ ...query, search })` from a closure: two quick updates can
  lose one. Use the functional form.
- No cleanup in the loading effect: a late response calls `setState` on an
  unmounted page ("Can't perform a React state update on an unmounted
  component"). `tests/regression/aborted-request.spec.tsx` guards this.
