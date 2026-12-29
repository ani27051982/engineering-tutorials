# Auth (Angular 16)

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
| `login.component.ts` | Typed reactive form, `validateLogin()` on submit, alert on wrong credentials |

## The Angular 16 idiom: takeUntilDestroyed()

```ts
constructor() {
  this.form.valueChanges.pipe(takeUntilDestroyed()).subscribe(() => this.failed.set(false));
}
```

The subscription ends with the component. Before 16 this needed a
`destroy$ = new Subject()`, `takeUntil(this.destroy$)` and `ngOnDestroy`.

## Common mistakes

- Calling `takeUntilDestroyed()` with no argument outside an injection
  context; pass `inject(DestroyRef)` when subscribing later.
- Navigating inside the guard (`router.navigate`) instead of returning a
  `UrlTree`: the router then drops the first navigation as superseded, and the
  caller's `navigateByUrl()` promise resolves to `false`. With a `UrlTree` the
  redirect belongs to the same call, which resolves to `true`.
- Letting the browser validate: the form has `novalidate`, so the app's own
  messages (the contract's) are the ones the user sees.
- Writing sessionStorage from an `effect()`: effects run later, after the
  router may already have checked the guard.
