# Sign in, session and guard (React 18)

**Concept.** A form that validates locally, asks an auth service, stores
the user and sends them to a protected page. A guard keeps signed-out
visitors out of `/dashboard`.

| File | What it shows |
|---|---|
| `authService.ts` | a fake backend: `authenticate(DEMO_ACCOUNTS, ...)` behind an async API with a delay. A real app would POST to a server; the password list would never reach the browser |
| `sessionStore.ts` | the session as an external store (`subscribe` / `getSnapshot`), persisted in `sessionStorage['tutorial.user']` |
| `useSession.ts` | `useSyncExternalStore` to read it |
| `LoginPage.tsx` | `useId` for label/input/error ids, `noValidate`, field errors, pending state, `role="alert"` for the server error |
| `requireAuth.ts` | the guard as a React Router *loader* that throws `redirect('/login')` |

**React 18 idioms.**

```tsx
// useSyncExternalStore: one consistent snapshot per render, no tearing.
export function useSession(store = sessionStore) {
  return useSyncExternalStore(store.subscribe, store.getSnapshot, () => null);
}

// useId: unique and identical on server and client.
const id = useId();
<label htmlFor={`${id}-email`}>Email</label>
<input id={`${id}-email`} type="email" ... />
```

The guard runs before rendering, so there is no flash of the dashboard:

```ts
{ path: 'dashboard', loader: requireAuth, element: <DashboardPage /> }
// requireAuth: if (!store.getSnapshot()) throw redirect('/login');
```

**Common mistakes**

- A `getSnapshot` that returns a new object every call
  (`JSON.parse(storage.getItem(...))`): infinite re-render. Cache it;
  `tests/regression/session-snapshot-cache.spec.ts` guards this.
- Hard-coded ids (`id="email"`): two forms on a page clash, and SSR ids
  must match. Use `useId` (but not for list keys).
- Handling only "right" and "wrong": a request can also fail, or be
  answered after the visitor left. Without a `catch` the button stays
  disabled for good; without the `mounted` check a late answer pulls the
  visitor to `/dashboard` (`tests/regression/late-sign-in.spec.tsx`).
- Forgetting `noValidate`: the browser shows its own bubble for
  `type="email"` and your validation never runs.
- Treating the client-side guard as security. It is UX; the server must
  still check every request.
