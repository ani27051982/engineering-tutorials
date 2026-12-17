# Dashboard (Next.js 13)

**Concept.** A protected page that is an async Server Component: it reads the
session with `cookies()`, redirects with `redirect()`, loads the orders and
runs `computeStats` on the server. Only the rendered numbers reach the browser.

## Files

| File | Role |
|---|---|
| `src/app/dashboard/page.tsx` | Route: `metadata` + the page |
| `DashboardPage.tsx` | `async` Server Component: guard, load, compute, render |
| `StatCards.tsx`, `CategoryTable.tsx` | Server Components (no hooks, no JavaScript shipped) |
| `src/auth/SignOutButton.tsx` | The one Client Component on the page |

## The Next.js 13 idiom

```tsx
export async function DashboardPage() {
  const user = currentUser();
  if (!user) redirect(LOGIN_PATH);
  const stats = computeStats(await loadOrders());
  return (<><h1>Dashboard</h1><p data-testid="welcome">Welcome, {user.name}</p>{/* ... */}</>);
}
```

`cookies()` is a dynamic function: using it makes the route render per
request (`λ` in the build output) without any extra config.

## Common mistakes

- Making the whole dashboard `'use client'` and fetching stats in an effect:
  the data then needs an API route and travels to the browser raw.
- Forgetting that `redirect()` returns `never` (it throws): code after it is
  unreachable, which is why `user` is non-null below the check.
- Reading `cookies()` in a component you also want prerendered at build time.
