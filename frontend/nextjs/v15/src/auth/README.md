# Auth: sign-in, session and guard (Next.js 15)

**Concept.** Signing in and out are **Server Actions**, as in v14. New in 15:
the form state comes from React 19's **`useActionState`**, the cookie store
is **awaited** (`await cookies()`), and the sign-in is logged with
**`after()`** once the redirect has been sent. Two layers still protect
`/dashboard`: middleware turns away requests without the cookie, and the
dashboard Server Component verifies the signature.

## Files

| File | Role |
|---|---|
| `actions.ts` | `'use server'`: `signIn(prevState, formData)` and `signOut()` |
| `LoginForm.tsx` | `'use client'`: `useActionState(action)`, browser validation in `onSubmit` |
| `SubmitButton.tsx` | `'use client'`: `useFormStatus()` for the sign-out button |
| `SignOutForm.tsx` | Server Component: `<form action={signOut}>` |
| `src/app/login/page.tsx` | Passes `signIn` to `LoginForm` as a prop |
| `session.ts` | HMAC-SHA256 signed token (`crypto`, `server-only`) |
| `cookie.ts` | Cookie options (HttpOnly, SameSite=Lax, Path=/) |
| `current-user.ts` | `async currentUser()`: `(await cookies()).get()` + signature check |
| `constants.ts`, `guard.ts`, `src/middleware.ts` | Middleware: redirect `/dashboard` to `/login` without a cookie |
| `src/whats-new/server-log.ts` | Where `after()` records the sign-in |

## The Next.js 15 idiom

```ts
// actions.ts
'use server';
export async function signIn(_previous: SignInState, formData: FormData): Promise<SignInState> {
  const email = String(formData.get('email') ?? '');
  const password = String(formData.get('password') ?? '');
  const fieldErrors = validateLogin({ email, password });
  if (hasErrors(fieldErrors)) return { email, error: null, fieldErrors };
  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return { email, error: 'Invalid email or password', fieldErrors: null };
  const cookieStore = await cookies();               // async in 15
  cookieStore.set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  after(() => recordEvent('sign-in'));              // runs after the response
  redirect(AFTER_LOGIN_PATH);
}
```

```tsx
// LoginForm.tsx
const [state, formAction, isPending] = useActionState(action, INITIAL_STATE);
function handleSubmit(event: FormEvent<HTMLFormElement>) {
  const data = new FormData(event.currentTarget);
  const found = validateLogin({ email: String(data.get('email')), password: String(data.get('password')) });
  setClientErrors(found);
  if (hasErrors(found)) event.preventDefault(); // stops the action: nothing is sent
}
return (
  <form action={formAction} onSubmit={handleSubmit} noValidate>
    <input name="email" defaultValue={state.email} />
    …
    <button disabled={isPending}>Sign in</button>
  </form>
);
```

**Client validation first.** React runs `onSubmit` before it starts a form
action; `preventDefault()` there cancels the action, so `not-an-email` never
reaches the server. The action validates again anyway: an action is a public
POST endpoint.

**React 19 resets the form.** After an action finishes, React resets an
uncontrolled form, like a native submit would. The action returns the email
so `defaultValue` puts it back; the password stays cleared.

**Works without JavaScript.** The server renders a real `action` and hidden
fields naming the action, so a click before hydration (or with JavaScript
off) posts natively: the response shows the errors, or a `303` to
`/dashboard` with the cookie.

**Why the dashboard checks again.** Middleware only sees that *a* cookie
exists and can be skipped by a bad matcher or a framework bug
(CVE-2025-29927, fixed in 15.2.3). The Server Component checks the
signature and expiry with the secret.

## Common mistakes

- `cookies().set(...)` without `await`: in 15 `cookies()` returns a Promise.
- Importing `useActionState` from `react-dom` (it is in `react`), or keeping
  `useFormState`, which React 19 deprecates.
- Logging or calling analytics before `redirect()`: put it in `after()`.
- Treating an action as private: anyone can call it with any `FormData`.
- Wrapping `redirect()` in `try/catch`: it works by throwing.
