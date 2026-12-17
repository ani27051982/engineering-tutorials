# Dashboard (React 15)

**Concept.** A protected page: only reachable when signed in, it loads the
orders, derives statistics from them with the shared `computeStats`, and
offers "Sign out".

| File | What it shows |
|---|---|
| `DashboardPage.tsx` | `withSession` for the user, `componentDidMount` loading with a `mounted` flag, stats computed in `render`, `history.replace('/login')` on sign out |
| `ordersApi.ts` | the one function that knows `/api/orders.json` |
| `../auth/PrivateRoute.tsx` | the React Router 4 guard that sends signed-out visitors to `/login` |

**React 15 idiom.** The page is mounted by the router
(`<PrivateRoute path="/dashboard" component={DashboardPage} />`), so it
receives `history`, `location` and `match` as props; `withSession` adds
`user` and `session`.

```tsx
signOut = () => {
  this.props.session.signOut();
  this.props.history.replace('/login'); // replace: Back does not return here
};

render() {
  if (!this.props.user) return null;
  const stats = this.state.status === 'ready' ? computeStats(this.state.orders) : null;
  return <div>...</div>;
}
```

The statistics block is wrapped in a `<div>`: React 15 has no fragments.

**Common mistakes**

- Storing derived numbers (revenue, average) in state: they go stale.
  Derive them in `render`.
- Doing money sums in floating-point dollars: the shared logic works in
  integer cents and formats once (`formatCents`).
- `history.push('/login')` on sign out: Back then returns to a dashboard
  that immediately redirects again.
- Expecting `this.props.history` in a component the router did not mount:
  wrap it with `withRouter` (React Router 4) or pass it down.
