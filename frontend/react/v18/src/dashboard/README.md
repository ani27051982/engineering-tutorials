# Dashboard (React 18)

**Concept.** A protected page that loads orders, derives statistics with
the shared `computeStats`, and signs out.

| File | What it shows |
|---|---|
| `ordersApi.ts` | `GET /api/orders.json` through the shared `getJson` |
| `DashboardPage.tsx` | `useSession()` for the user, effect + `AbortController` loading, `useMemo` for derived stats, sign out + `navigate('/login', { replace: true })` |

**React 18 idiom.** The route's loader (`auth/requireAuth.ts`) guards the
page; the component reads the user with `useSyncExternalStore`. When "Sign
out" clears the store, every subscribed component (the header, this page)
re-renders in the same batch, so no part of the screen still shows the old
user.

```tsx
const user = useSession();
const stats = useMemo(() => (state.status === 'ready' ? computeStats(state.orders) : null), [state]);

function signOut() {
  sessionStore.signOut();
  navigate('/login', { replace: true }); // replace: Back should not return here
}
```

**Common mistakes**

- Calling hooks after an early `return null`: hooks must run in the same
  order on every render, so the `if (!user) return null` comes last.
- Storing `stats` in state next to `orders`: two sources of truth that
  drift. Derive it.
- `navigate('/login')` without `replace`: the Back button lands on a
  dashboard that immediately redirects again.
