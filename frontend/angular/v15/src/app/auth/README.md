# Sign in, session and guard (Angular 15)

**Concept.** A sign-in form, a service that remembers who is signed in, and a
route guard that keeps signed-out users away from the dashboard.

## Files

| File | Role |
|---|---|
| `login.component.ts` | Standalone; typed form from `NonNullableFormBuilder`; shared `validateLogin` messages; `await firstValueFrom(...)` |
| `auth.service.ts` | `AuthService`: user in a `BehaviorSubject` and in `sessionStorage['tutorial.user']` |
| `auth.guard.ts` | **`authGuard: CanActivateFn`**, a plain function |

There is **no backend**: `login()` checks the credentials with
`authenticate(DEMO_ACCOUNTS, ...)` from the shared logic, standing in for a
`POST /login`. A real app never ships passwords to the browser.

## The Angular 15 idiom

```ts
export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.isSignedIn() || inject(Router).parseUrl('/login');
};

// app.routes.ts
{ path: 'dashboard', canActivate: [authGuard], loadChildren: () => import('./dashboard/dashboard.routes').then((m) => m.DASHBOARD_ROUTES) }
```

Angular 15.2 deprecated class-based guards (`implements CanActivate`) in
favour of functions like this one. The tests use `RouterTestingHarness`
(15.2) to navigate to a guarded route.

## Common mistakes

- Calling `inject()` after an `await` or inside a `subscribe` in a guard:
  only the synchronous body runs in the injection context.
- Navigating inside the guard and returning `false`: return a `UrlTree`.
- Keeping the user only in memory: a reload would sign you out.
- Giving field errors `role="alert"`: the page should have one alert, for
  the failed sign-in.
