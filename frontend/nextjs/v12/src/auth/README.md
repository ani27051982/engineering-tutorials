# Auth: sign-in, session and guard (Next.js 12)

**Concept.** The password is checked on the server, which then gives the
browser a signed, httpOnly session cookie. Two layers protect `/dashboard`:
middleware turns away requests without the cookie, and the page verifies the
cookie's signature before reading any data.

## Files

| File | Role |
|---|---|
| `LoginForm.tsx` | Validates with `validateLogin`, then `fetch('/api/login')` |
| `src/pages/api/login.ts` | API route: `authenticate(DEMO_ACCOUNTS, ...)`, sets the cookie |
| `src/pages/api/logout.ts` | API route: expires the cookie |
| `session.ts` | HMAC-SHA256 signed token (`crypto`, server only) |
| `cookie.ts` | `Set-Cookie` header strings (HttpOnly, SameSite=Lax) |
| `constants.ts` | Cookie name and paths; no Node imports (middleware uses it) |
| `guard.ts` | The middleware's pure redirect decision |
| `src/middleware.ts` | Middleware: redirect `/dashboard` to `/login` without a cookie |
| `navigation.ts` | Full-page navigation after sign-in and sign-out |
| `SignOutButton.tsx` | `POST /api/logout`, then go to `/login` |

## The Next.js 12 idiom

```ts
// src/middleware.ts (stable since 12.2, Edge runtime)
export function middleware(request: NextRequest) {
  const target = guardRedirect(request.nextUrl.pathname, Boolean(request.cookies.get(SESSION_COOKIE)));
  if (target) return NextResponse.redirect(new URL(target, request.url));
  return NextResponse.next();
}
export const config = { matcher: ['/dashboard/:path*', '/api/middleware-demo'] };
```

**Why both checks?** Middleware runs in the Edge runtime (no `crypto` module)
and is a coarse filter: anyone can send a cookie named `tutorial_session`, and
middleware can be skipped by a bad matcher or a framework bug
(CVE-2025-29927, fixed in 12.3.5). `getServerSideProps` in
`pages/dashboard.tsx` verifies the signature and expiry with the secret, so it
is the real guard; middleware just saves a render for the common case.

**Why a full navigation after sign-in?** The cookie is httpOnly, so client
code cannot see it, and the router may hold a prefetched `/dashboard` that
middleware redirected while the visitor was signed out. `window.location`
makes the browser ask the server again with the new cookie.

## Common mistakes

- Storing the session in `localStorage`: any injected script can steal it.
- Trusting middleware alone, or verifying only on the client.
- Comparing signatures with `===` (timing leak); use `timingSafeEqual`.
- Shipping the dev secret: set `SESSION_SECRET` (and `SESSION_COOKIE_SECURE=true`
  behind HTTPS) in production.
- Going to `/login` whatever `/api/logout` answered: if the request failed the
  cookie is still valid, and the visitor only looks signed out.
- Skipping server-side validation because the form already validated.
