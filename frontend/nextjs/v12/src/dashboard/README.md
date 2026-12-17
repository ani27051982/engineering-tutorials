# Dashboard (Next.js 12)

**Concept.** A protected, server-rendered page. `getServerSideProps` reads
the session cookie, redirects to `/login` if it is missing or invalid,
otherwise loads the orders and runs `computeStats` on the server. The page
receives finished numbers; raw orders never reach the browser.

## Files

| File | Role |
|---|---|
| `src/pages/dashboard.tsx` | `getServerSideProps`: verify cookie, load, compute |
| `DashboardView.tsx` | Welcome line, stats, table, sign out |
| `StatCards.tsx` | Revenue, paid orders, average, top category |
| `CategoryTable.tsx` | One `<tr data-testid="category-row">` per category |

## The Next.js 12 idiom

```ts
export const getServerSideProps: GetServerSideProps<DashboardViewProps> = async ({ req, res }) => {
  const token = req.cookies[SESSION_COOKIE];
  const user = readSessionToken(token);
  if (!user) {
    if (token) res.setHeader('Set-Cookie', clearedSessionCookie());
    return { redirect: { destination: LOGIN_PATH, permanent: false } };
  }
  return { props: { user, stats: computeStats(await loadOrders()) } };
};
```

A reload keeps you signed in because the browser sends the cookie with the
request and the server renders the page again.

## Common mistakes

- `permanent: true` on an auth redirect: browsers cache 308s, so the user is
  sent to `/login` even after signing in.
- Protecting the page in a `useEffect` on the client: the HTML (and the data
  in `__NEXT_DATA__`) has already been sent by then.
- Passing the whole orders array as props "to compute in the browser": it
  ends up in the page source.
