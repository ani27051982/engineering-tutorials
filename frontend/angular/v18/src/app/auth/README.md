# Auth (Angular 18)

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

## The Angular 18 idiom: unified form events

```ts
this.form.events
  .pipe(filter((event) => event instanceof ValueChangeEvent), takeUntilDestroyed())
  .subscribe(() => this.failed.set(false));
```

`events` carries `ValueChangeEvent`, `StatusChangeEvent`,
`TouchedChangeEvent`, `PristineChangeEvent`, and on a form
`FormSubmittedEvent` and `FormResetEvent`. Before 18 only value and status
changes were observable.

Zoneless note: the form's own state is not a signal, but the template only
reads `errors()` and `failed()`, which are, and the submit is a template
event, so the view always updates.

## Common mistakes

- Reading `form.valid` in an `OnPush`/zoneless template and expecting it to
  update after an async validator: nothing tells Angular to render. Mirror it
  into a signal (for example from `form.events`).
- Navigating inside the guard instead of returning a `UrlTree`.
- Putting `role="alert"` on the field errors too.
