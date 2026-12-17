# Dashboard (React 16)

**Concept.** A protected page that loads orders, derives statistics with
the shared `computeStats`, and signs out.

| File | What it shows |
|---|---|
| `ordersApi.ts` | `GET /api/orders.json` through the shared `getJson` |
| `DashboardPage.tsx` | `useSession()` from context, effect + `AbortController` loading, `useMemo` for derived stats, sign out with `useHistory().replace` |

**React 16 idioms.** The page is code-split with `React.lazy` and guarded
by `<PrivateRoute>`; both live in `app/App.tsx`:

```tsx
const DashboardPage = lazy(() => import('../dashboard/DashboardPage').then((m) => ({ default: m.DashboardPage })));

<ErrorBoundary key={location.pathname}>
  <Suspense fallback={<p>Loading page…</p>}>
    <Switch>
      <PrivateRoute path="/dashboard">
        <DashboardPage />
      </PrivateRoute>
    </Switch>
  </Suspense>
</ErrorBoundary>
```

```tsx
const history = useHistory();              // React Router 5.1+
function signOut() {
  endSession();
  history.replace('/login');               // replace: Back should not return here
}
```

**Common mistakes**

- `React.lazy` on a module without a default export: map the named export
  (`.then((m) => ({ default: m.DashboardPage }))`).
- A lazy component with no `<Suspense>` above it: React 16 throws
  "A React component suspended while rendering, but no fallback UI was specified".
- Calling hooks after an early `return null`.
- Storing `stats` in state next to `orders`; derive it.
