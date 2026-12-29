# Sign in, session and guard (React 16)

**Concept.** A form that validates locally, asks an auth service, stores
the user and sends them to a protected page. A guard keeps signed-out
visitors out of `/dashboard`.

| File | What it shows |
|---|---|
| `authService.ts` | a fake backend: `authenticate(DEMO_ACCOUNTS, ...)` behind an async API with a delay. A real app would POST to a server; the password list would never reach the browser |
| `session.tsx` | the **new Context API** (16.3) + `useContext` (16.8): `SessionProvider` holds the user (persisted in `sessionStorage['tutorial.user']`), `useSession()` reads it |
| `LoginPage.tsx` | hooks form: controlled inputs, `noValidate`, field errors, pending state, `role="alert"`, `useHistory().push` |
| `PrivateRoute.tsx` | the React Router 5 guard: a `<Route>` whose `render` returns the page or `<Redirect>` |

**React 16 / React Router 5 idiom.**

```tsx
const SessionContext = createContext<Session | null>(null);

export function useSession(): Session {
  const session = useContext(SessionContext);
  if (!session) throw new Error('useSession must be used inside <SessionProvider>');
  return session;
}

export function PrivateRoute({ children, ...rest }: PrivateRouteProps) {
  const { user } = useSession();
  return <Route {...rest} render={() => (user ? children : <Redirect to="/login" />)} />;
}
```

`../v15` passed the session through *legacy* context
(`childContextTypes` / `getChildContext`), which silently stops updating
below a component whose `shouldComponentUpdate` returns false. The 16.3
API propagates through such components.

**Common mistakes**

- A context value built inline (`value={{ user, signIn }}`): every render
  re-renders every consumer. Memoise it.
- Reading `sessionStorage` on every render instead of in the lazy
  `useState` initialiser.
- `<Redirect push>` in a guard: it adds a history entry and Back loops.
- Handling only "right" and "wrong": a request can also fail, or be
  answered after the visitor left. Without a `catch` the button stays
  disabled for good; without the `mounted` check a late answer pulls the
  visitor to `/dashboard` (`tests/regression/late-sign-in.spec.tsx`).
- Forgetting `noValidate`: the browser shows its own bubbles instead of the
  app's messages.
- Treating the client-side guard as security; the server must still check.
