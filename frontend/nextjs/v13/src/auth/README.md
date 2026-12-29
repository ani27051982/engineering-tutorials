# Auth: sign-in, session and guard (Next.js 13)

**Concept.** The password is checked on the server, which then gives the
browser a signed, httpOnly session cookie. Two layers protect `/dashboard`:
middleware turns away requests without the cookie, and the dashboard Server
Component verifies the cookie's signature with `cookies()` and leaves with
`redirect()` if it is not valid.

## Files

| File | Role |
|---|---|
| `LoginForm.tsx` | `'use client'`: `validateLogin`, then `fetch('/api/login')` |
| `src/app/api/login/route.ts` | Route handler: `authenticate(DEMO_ACCOUNTS, ...)`, `response.cookies.set()` |
| `src/app/api/logout/route.ts` | Route handler: expires the cookie |
| `session.ts` | HMAC-SHA256 signed token (`crypto`, `server-only`) |
| `cookie.ts` | Cookie options (HttpOnly, SameSite=Lax, Path=/) |
| `current-user.ts` | `currentUser()`: `cookies().get()` + signature check |
| `constants.ts` | Cookie name and paths; no Node imports (middleware uses it) |
| `guard.ts` | The middleware's pure redirect decision |
| `src/middleware.ts` | Redirect `/dashboard` to `/login` without a cookie |
| `navigation.ts` | Full-page navigation after sign-in and sign-out |
| `SignOutButton.tsx` | `'use client'`: `POST /api/logout`, then go to `/login` |

## The Next.js 13 idiom

```ts
// src/app/api/login/route.ts: a route handler takes a Request, returns a Response
export async function POST(request: Request) {
  // ...validate, authenticate...
  const response = NextResponse.json({ user });
  response.cookies.set(SESSION_COOKIE, createSessionToken(user), sessionCookieOptions());
  return response;
}

// src/dashboard/DashboardPage.tsx: the real guard
const user = currentUser();        // cookies().get(...) + HMAC check
if (!user) redirect(LOGIN_PATH);   // throws; nothing below runs
```

**Why both checks?** Middleware runs in the Edge runtime (no `crypto`
module) and only sees that *a* cookie exists: anyone can send one named
`tutorial_session`, and middleware can be skipped by a bad matcher or a
framework bug (CVE-2025-29927, fixed in 13.5.9). The Server Component holds
the secret and checks signature and expiry, so it is the real guard.

**Why a full navigation after sign-in?** The App Router keeps a client-side
cache of visited and prefetched routes. The nav's `<Link href="/dashboard">`
may have prefetched `/dashboard` while you were signed out, and middleware
answered that prefetch with a redirect to `/login`; `router.push` could reuse
it. `window.location` asks the server again with the new cookie. Next.js 14's
Server Actions fix this properly (setting a cookie in an action clears that
cache), see the v14 tutorial.

## Common mistakes

- Calling `cookies().set()` in a Server Component: it can only read. Set
  cookies in a route handler, middleware or (from 14) a Server Action.
- Going to `/login` whatever `/api/logout` answered: if the request failed the
  cookie is still valid, and the visitor only looks signed out.
- Clearing a cookie without `path: '/'`: the browser treats it as a
  different cookie and keeps the old one.
- Catching the error that `redirect()` throws in a `try/catch`.
- Trusting middleware alone, or storing the session in `localStorage`.
