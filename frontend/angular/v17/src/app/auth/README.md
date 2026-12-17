# Auth (Angular 17)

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
| `login.component.ts` | Typed reactive form, `validateLogin()` on submit, `@if` for each message |

## The Angular 17 idiom

```html
@if (errors().email; as message) {
  <p class="error" data-testid="email-error">{{ message }}</p>
}
```

The message element only exists while there is a message, which is what the
contract asks for ("render nothing when valid"). `@if` needs no `NgIf` import.

## Common mistakes

- Putting `role="alert"` on the field errors too: the page then has several
  alerts and "the alert" is ambiguous. Only the wrong-credentials message is one.
- Navigating inside the guard instead of returning a `UrlTree`.
- Writing a literal `@` in a template (the demo account's e-mail): since 17 it
  starts a block, so write `&#64;`.
