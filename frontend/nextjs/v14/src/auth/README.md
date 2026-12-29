# Auth: sign-in, session and guard (Next.js 14)

**Concept.** Signing in and out are **Server Actions**: async functions
marked `'use server'` that a `<form>` posts to. The sign-in action checks the
password, sets a signed httpOnly cookie with `cookies().set()` and calls
`redirect('/dashboard')`. Two layers still protect `/dashboard`: middleware
turns away requests without the cookie, and the dashboard Server Component
verifies the signature.

## Files

| File | Role |
|---|---|
| `actions.ts` | `'use server'`: `signIn(prevState, formData)` and `signOut()` |
| `LoginForm.tsx` | `'use client'`: `useFormState(action)`, browser validation in `onSubmit` |
| `SubmitButton.tsx` | `'use client'`: `useFormStatus()` disables it while the action runs |
| `SignOutForm.tsx` | Server Component: `<form action={signOut}>` |
| `src/app/login/page.tsx` | Passes `signIn` to `LoginForm` as a prop |
| `session.ts` | HMAC-SHA256 signed token (`crypto`, `server-only`) |
| `cookie.ts` | Cookie options (HttpOnly, SameSite=Lax, Path=/) |
| `current-user.ts` | `currentUser()`: `cookies().get()` + signature check |
| `constants.ts`, `guard.ts`, `src/middleware.ts` | Middleware: redirect `/dashboard` to `/login` without a cookie |

## The Next.js 14 idiom

```ts
// actions.ts
'use server';
export async function signIn(_previous: SignInState, formData: FormData): Promise<SignInState> {
  const email = String(formData.get('email') ?? '');
  const password = String(formData.get('password') ?? '');
  const fieldErrors = validateLogin({ email, password });
  if (hasErrors(fieldErrors)) return { error: null, fieldErrors };
  const user = authenticate(DEMO_ACCOUNTS, email, password);
  if (!user) return { error: 'Invalid email or password', fieldErrors: null };
  cookies().set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  redirect(AFTER_LOGIN_PATH);
}
```

```tsx
// LoginForm.tsx
const [state, formAction] = useFormState(action, INITIAL_STATE);
function handleSubmit(event: FormEvent<HTMLFormElement>) {
  const data = new FormData(event.currentTarget);   // what is really in the fields
  const email = String(data.get('email') ?? '');    // (the state misses text typed
  const password = String(data.get('password') ?? ''); // before hydration)
  setEmail(email);
  setPassword(password);
  const found = validateLogin({ email, password });
  setClientErrors(found);
  if (hasErrors(found)) event.preventDefault(); // stops the action: nothing is sent
}
return <form action={formAction} onSubmit={handleSubmit} noValidate>…</form>;
```

**Client validation first.** React runs `onSubmit` before it starts a form
action; `preventDefault()` there cancels the action, so `not-an-email` never
reaches the server. The action validates again anyway: an action is a public
POST endpoint.

**Works without JavaScript.** The server renders the form with a real
`action` and hidden fields naming the action, so a click before hydration
(or with JavaScript off) posts it natively: the response shows the action's
errors, or a `303` to `/dashboard` with the cookie. That is why this form
needs no "disabled until hydrated" guard, unlike the v13 fetch form. The
price: `onSubmit` must read the fields themselves, because React's state never
saw what was typed before hydration.

**No full navigation needed.** In v13 the router could reuse a `/dashboard`
prefetched while signed out. Setting a cookie inside a Server Action clears
the client router cache, and the action's redirect response carries the
dashboard rendered with the new cookie.

**Why the dashboard checks again.** Middleware only sees that *a* cookie
exists and can be skipped by a bad matcher or a framework bug
(CVE-2025-29927, fixed in 14.2.25). The Server Component checks the
signature and expiry with the secret.

## Common mistakes

- Treating an action as private: anyone can call it with any `FormData`.
  Validate and authorise inside it.
- Calling `useFormStatus()` in the component that renders the `<form>`: it
  reads the status of a *parent* form, so it belongs in a child (`SubmitButton`).
- Wrapping `redirect()` in `try/catch`: it works by throwing.
- Exporting non-async values from a `'use server'` file (types are fine).
