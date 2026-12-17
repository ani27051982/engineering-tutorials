# Dashboard (Next.js 14)

**Concept.** A protected async Server Component, as in v13: `cookies()`,
`redirect()`, `computeStats` on the server. New in 14: signing out is a
Server Action form, so the page needs no client-side JavaScript for it.

## Files

| File | Role |
|---|---|
| `src/app/dashboard/page.tsx` | Route: `metadata` + the page |
| `DashboardPage.tsx` | `async` Server Component: guard, load, compute, render |
| `StatCards.tsx`, `CategoryTable.tsx` | Server Components |
| `src/auth/SignOutForm.tsx` | `<form action={signOut}>` (Server Component) |

## The Next.js 14 idiom

```tsx
// SignOutForm.tsx: a Server Component posting to a Server Action
export function SignOutForm() {
  return (
    <form action={signOut}>
      <SubmitButton>Sign out</SubmitButton>
    </form>
  );
}
```

`signOut` expires the cookie with `cookies().set(name, '', { maxAge: 0, path: '/' })`
and calls `redirect('/login')`.

## Common mistakes

- A sign-out link (`<a href="/logout">`): GET requests must not change state;
  prefetching would sign people out. Use a POST (a form/action).
- Making the dashboard a Client Component to get an `onClick` sign-out.
- Forgetting `path: '/'` when expiring the cookie.
