# Sign in, session and guard (React 19)

**Concept.** A form that validates locally, asks an auth service, stores
the user and sends them to a protected page. A guard keeps signed-out
visitors out of `/dashboard`.

| File | What it shows |
|---|---|
| `authService.ts` | a fake backend: `authenticate(DEMO_ACCOUNTS, ...)` behind an async API with a delay. A real app would POST to a server; the password list would never reach the browser |
| `LoginPage.tsx` | `<form action>` + **`useActionState`**: the action validates, calls the service, signs in and navigates, or returns the errors; `useId` ids; `<title>`; focus moves to the first invalid field |
| `SubmitButton.tsx` | **`useFormStatus`**: the button disables itself while its form's action runs |
| `../app/TextField.tsx` | **`ref` as a prop**: a label + input + error component that receives `ref` with no `forwardRef` |
| `sessionStore.ts` | the session as an external store (`subscribe` / `getSnapshot`) in `sessionStorage['tutorial.user']` |
| `session.tsx` | `SessionStoreContext` (the context is its own provider), `use(Context)`, `useSyncExternalStore` |
| `requireAuth.ts` | the guard as a React Router loader that throws `redirect('/login')` |

**React 19 idiom: Actions.**

```tsx
const [state, formAction] = useActionState(async (_previous, formData: FormData) => {
  const email = String(formData.get('email') ?? '');
  const password = String(formData.get('password') ?? '');
  const errors = validateLogin({ email, password });
  if (hasErrors(errors)) return { email, errors, serverError: null };   // field errors first
  const user = await authService.signIn(email, password).catch(() => undefined);  // undefined: request failed
  if (!user) return { email, errors: NO_ERRORS, serverError: user === null ? 'Invalid ...' : 'Could not sign in ...' };
  sessionStore.signIn(user);
  navigate('/dashboard');
  return INITIAL;
}, INITIAL);

<form noValidate action={formAction}>
  <TextField ref={emailRef} name="email" defaultValue={state.email} error={state.errors.email} ... />
  ...
  <SubmitButton pendingText="Checking…">Sign in</SubmitButton>
</form>
```

No `useState` per field, no `pending` flag, no `preventDefault`. The
inputs are uncontrolled; React resets the form after the action, so the
returned state carries the email back into `defaultValue`.

**Context as a provider.** Tests (or a Storybook) swap the store with
`<SessionStoreContext value={fakeStore}>`; components read it with
`use(SessionStoreContext)`, which, unlike `useContext`, may be called
after an early return or inside a condition.

**Common mistakes**

- Calling `useFormStatus` in the component that renders the `<form>`: it
  reads a *parent* form, so it always says "not pending". Use a child.
- Expecting typed values to survive a failed action: the form resets
  after every action; return what you want to keep.
- Letting the action throw when the request fails: React hands the error to
  the nearest error boundary, which replaces the whole form. Return it as
  state instead.
- Keeping `forwardRef` in new code: it still works in 19 but is on the way
  out. Note that `ref` is only a prop for function components; class
  components still get it as an instance ref.
- A `getSnapshot` that returns a new object each call: infinite
  re-render. `tests/regression/session-snapshot-cache.spec.ts` guards this.
- Treating the client-side guard as security. It is UX; the server must
  still check every request.
