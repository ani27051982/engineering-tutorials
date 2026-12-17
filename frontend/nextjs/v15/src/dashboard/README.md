# Dashboard (Next.js 15)

**Concept.** A protected async Server Component: `redirect()` and
`computeStats` on the server, sign-out as a Server Action form (as in v14).
New in 15: the cookie store is async, so `currentUser()` is awaited.

## Files

| File | Role |
|---|---|
| `src/app/dashboard/page.tsx` | Route: `metadata` + the page |
| `DashboardPage.tsx` | `async` Server Component: guard, load, compute, render |
| `StatCards.tsx`, `CategoryTable.tsx` | Server Components |
| `src/auth/SignOutForm.tsx` | `<form action={signOut}>` (Server Component) |

## The Next.js 15 idiom

```tsx
// DashboardPage.tsx
export async function DashboardPage() {
  const user = await currentUser();       // awaits cookies() inside
  if (!user) redirect(LOGIN_PATH);
  …
}

// SignOutForm.tsx: a Server Component posting to a Server Action
export function SignOutForm() {
  return (
    <form action={signOut}>
      <SubmitButton>Sign out</SubmitButton>
    </form>
  );
}
```

`signOut` expires the cookie with `(await cookies()).set(name, '', { maxAge: 0, path: '/' })`
and calls `redirect('/login')`.

## Common mistakes

- A sign-out link (`<a href="/logout">`): GET requests must not change state;
  prefetching would sign people out. Use a POST (a form/action).
- Making the dashboard a Client Component to get an `onClick` sign-out.
- Forgetting `path: '/'` when expiring the cookie.
- Forgetting `await currentUser()`: a Promise is always truthy, so the
  guard would let everyone in.
