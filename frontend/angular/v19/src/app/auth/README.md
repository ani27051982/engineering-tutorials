# Auth (Angular 19)

**Concept.** Sign-in form, session and route protection. `AuthService` keeps
the signed-in user in a signal and in `sessionStorage` (`tutorial.user`), so
a reload stays signed in. `authGuard` sends signed-out visitors of
`/dashboard` to `/login`.

> **Demo only.** `AuthService` stands in for a backend: it checks the password
> with `authenticate(DEMO_ACCOUNTS, ...)` from the shared logic, which ships
> the demo password to the browser. A real app posts credentials to a server.

## Files

| File | What it does |
|---|---|
| `auth.service.ts` | `signIn`, `signOut`, `user` and `isSignedIn` signals, sessionStorage |
| `auth.guard.ts` | Functional `CanActivateFn` that returns `true` or a `UrlTree` |
| `login.component.ts` | Typed reactive form, `validateLogin()` on submit, `form.events` |

## In Angular 19

This lesson's code is the same as in v18 apart from the dropped
`standalone: true`: reactive forms have no signal-based API in 19 (signal
forms arrived later), so the form stays a typed `FormGroup` and only the
values the template reads (`errors()`, `failed()`) are signals.

```ts
this.form.events
  .pipe(filter((event) => event instanceof ValueChangeEvent), takeUntilDestroyed())
  .subscribe(() => this.failed.set(false));
```

## Common mistakes

- Reading `form.valid` directly in a zoneless template after async work:
  mirror it into a signal.
- Navigating inside the guard instead of returning a `UrlTree`.
- Putting `role="alert"` on the field errors too.
