# Sign in, session and guard (React 17)

**Concept.** A form that validates locally, asks an auth service, stores
the user and sends them to a protected page. A guard keeps signed-out
visitors out of `/dashboard`.

| File | What it shows |
|---|---|
| `authService.ts` | a fake backend: `authenticate(DEMO_ACCOUNTS, ...)` behind an async API with a delay. A real app would POST to a server; the password list would never reach the browser |
| `session.tsx` | `SessionProvider` (Context + `useState`, persisted in `sessionStorage['tutorial.user']`) and the `useSession()` hook |
| `LoginPage.tsx` | controlled inputs, `noValidate`, field errors, pending state, `role="alert"`, `useNavigate()` |
| `RequireAuth.tsx` | the React Router 6 guard: a wrapper component that renders `<Navigate>` or its children |

**React 17 / React Router 6 idiom.**

```tsx
<Route
  path="dashboard"
  element={
    <RequireAuth>
      <DashboardPage />
    </RequireAuth>
  }
/>

export function RequireAuth({ children }: { children: ReactElement }) {
  const { user } = useSession();
  if (!user) return <Navigate to="/login" replace />;
  return children;
}
```

React Router 5 (see `../v16`) used a `<PrivateRoute>` with a `render`
prop returning `<Redirect>`. v6 removed render props and `<Redirect>`; a
guard is now an ordinary component.

**Common mistakes**

- A context value built inline (`value={{ user, signIn }}`): a new object
  every render re-renders every consumer. Memoise it.
- Reading `sessionStorage` on every render instead of once, in the lazy
  `useState` initialiser.
- Forgetting `replace` on `<Navigate>`: Back returns to the guard and loops.
- Handling only "right" and "wrong": a request can also fail, or be
  answered after the visitor left. Without a `catch` the button stays
  disabled for good; without the `mounted` check a late answer pulls the
  visitor to `/dashboard` (`tests/regression/late-sign-in.spec.tsx`).
- Forgetting `noValidate`: the browser validates `type="email"` itself and
  your messages never show.
- Treating the client-side guard as security. It is UX; the server must
  still check every request.
