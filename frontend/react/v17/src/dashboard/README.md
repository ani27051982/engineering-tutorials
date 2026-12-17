# Dashboard (React 17)

**Concept.** A protected page that loads orders, derives statistics with
the shared `computeStats`, and signs out.

| File | What it shows |
|---|---|
| `ordersApi.ts` | `GET /api/orders.json` through the shared `getJson` |
| `DashboardPage.tsx` | `useSession()` from context, effect + `AbortController` loading, `useMemo` for derived stats, sign out + `useNavigate()` |

**React 17 idiom.**

```tsx
const { user, signOut: endSession } = useSession();
const navigate = useNavigate();              // React Router 6 (v5: useHistory)
const stats = useMemo(() => (state.status === 'ready' ? computeStats(state.orders) : null), [state]);

function signOut() {
  endSession();
  navigate('/login', { replace: true });     // v5: history.replace('/login')
}
```

**Common mistakes**

- Calling hooks after an early `return null`: hooks must run in the same
  order on every render, so `if (!user) return null` comes last.
- Storing `stats` in state next to `orders`: two sources of truth that drift.
- Navigating without `replace`: Back lands on a page that redirects again.
