# Dashboard (React 19)

**Concept.** A protected page: only reachable when signed in, it loads the
orders, derives statistics from them with the shared `computeStats`, and
offers "Sign out".

| File | What it shows |
|---|---|
| `DashboardPage.tsx` | the welcome line and "Sign out" render at once; the statistics suspend on `use(ordersPromise)` under their own `<Suspense>` and `ErrorBoundary`; `<title>` |
| `ordersApi.ts` | the one function that knows `/api/orders.json` |
| `../auth/requireAuth.ts` | the route loader that redirects signed-out visitors to `/login` |

**React 19 idiom.** The same pattern as the catalog, with the boundary
placed *around the part that waits*, so the rest of the page is usable
straight away:

```tsx
const [ordersPromise] = useState(() => loadOrders());
...
<p data-testid="welcome">Welcome, {user.name}</p>
<button onClick={signOut}>Sign out</button>
<ErrorBoundary fallback={<p role="alert">Could not load orders</p>}>
  <Suspense fallback={<p>Loading orders…</p>}>
    <Stats ordersPromise={ordersPromise} />   {/* computeStats(use(ordersPromise)) */}
  </Suspense>
</ErrorBoundary>
```

Signing out clears the store and calls `navigate('/login', { replace: true })`,
so Back does not return to the dashboard.

**Common mistakes**

- One `<Suspense>` around the whole page: the welcome line and "Sign out"
  then wait for the orders too. Put boundaries where loading really is.
- Storing derived numbers (revenue, average) in state: they go stale.
  Derive them from the orders during render.
- Doing money sums in floating-point dollars: the shared logic works in
  integer cents and formats once (`formatCents`).
- Relying only on the loader: `DashboardPage` still returns `null` if the
  session disappears while it is on screen.
