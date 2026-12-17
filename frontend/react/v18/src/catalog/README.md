# Catalog (React 18)

**Concept.** Load data over HTTP, then filter, sort and add to a cart, all
derived from three pieces of state: the products, the query and the cart.

| File | What it shows |
|---|---|
| `productsApi.ts` | the one function that knows the URL (`/api/products.json`) |
| `useProducts.ts` | a custom hook: `useEffect` + `AbortController`, a `loading / error / ready` union |
| `CatalogPage.tsx` | `useDeferredValue` for the search box, `useTransition` for the selects, `useMemo` for the filtered list, `useCallback` for a stable handler |
| `ProductList.tsx` | a `memo` component, so urgent renders skip it |
| `CartSummary.tsx` | a presentational component fed by props |

**React 18 idiom: two kinds of updates.** Typing must feel instant; the
list can lag a frame. React 18 lets you say so:

```tsx
const [search, setSearch] = useState('');
const deferredSearch = useDeferredValue(search);   // the list uses this copy

const [isPending, startTransition] = useTransition();
onChange={(e) => {
  setCategory(e.target.value);                     // urgent: the <select> itself
  startTransition(() => setListOptions(...));      // interruptible: the list
}}
```

`useDeferredValue` is for a value you receive (here, from the input);
`useTransition` is for an update you trigger and want `isPending` for.

**StrictMode and the fetch.** In development React 18 mounts, unmounts and
remounts the page, so the effect runs twice and the first request is
aborted by the cleanup. You will see two requests in the network tab in
`npm start`; the production build makes one.

**Common mistakes**

- Putting the controlled input's own state inside `startTransition`: the
  input then lags or jumps. Keep the input urgent, defer what it drives.
- Forgetting `memo` on the expensive child: `useDeferredValue` then saves
  nothing, because the child re-renders on the urgent render anyway.
- Storing the filtered list in state and syncing it with an effect.
  Compute it (`useMemo` if it is expensive).
- No cleanup in the loading effect: a slow first response can overwrite a
  newer one, or call `setState` after unmount.
