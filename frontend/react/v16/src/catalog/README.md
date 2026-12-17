# Catalog (React 16)

**Concept.** Load data over HTTP, then filter, sort and add to a cart, all
derived from three pieces of state: the products, the query and the cart.

| File | What it shows |
|---|---|
| `productsApi.ts` | the one function that knows the URL (`/api/products.json`) |
| `useProducts.ts` | a **custom hook**: `useEffect` + `AbortController`, a `loading / error / ready` union |
| `CatalogPage.tsx` | one query object in state, functional updates, `useMemo`, `useCallback` |
| `ProductList.tsx` | a `React.memo` component (16.6) |
| `CartSummary.tsx` | a presentational component fed by props |
| `CartToast.tsx` | "Added X to the cart" rendered with **`ReactDOM.createPortal`** into `<body>` |

The page is loaded with `React.lazy` (see `app/App.tsx`), so its code is a
separate chunk downloaded on the first visit.

**React 16 idioms.**

```tsx
// A custom hook (16.8): stateful logic shared like a function.
export function useProducts(load = fetchProducts): ProductsState {
  const [state, setState] = useState<ProductsState>({ status: 'loading' });
  useEffect(() => {
    const controller = new AbortController();
    load(controller.signal).then(
      (products) => setState({ status: 'ready', products }),
      () => { if (!controller.signal.aborted) setState({ status: 'error' }); },
    );
    return () => controller.abort();
  }, [load]);
  return state;
}

// A portal (16.0): DOM goes to <body>, React tree (props, events) stays here.
return ReactDOM.createPortal(<div role="status" className="toast">{message}</div>, document.body);
```

**Common mistakes**

- Forgetting the effect's dependency array (`useEffect(fn)`): the request
  runs after every render, and each response triggers another render.
- No cleanup: a late response calls `setState` on an unmounted page
  (`tests/regression/aborted-request.spec.tsx` guards this).
- A timer in the toast without `clearTimeout` in the cleanup.
- Storing the filtered list in state and syncing it with an effect;
  compute it instead.
