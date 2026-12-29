# Sign in, session and guard (Angular 13)

**Concept.** A sign-in form, a service that remembers who is signed in, and a
route guard that keeps signed-out users away from the dashboard.

## Files

| File | Role |
|---|---|
| `auth.module.ts` | Lazy feature module for `/login` |
| `login.component.ts` | Untyped reactive form; shared `validateLogin` messages on submit; `await firstValueFrom(...)` |
| `auth.service.ts` | `AuthService`: user in a `BehaviorSubject` and in `sessionStorage['tutorial.user']` |
| `auth.guard.ts` | `AuthGuard implements CanActivate`, returns `true` or a `UrlTree` |

There is **no backend**: `login()` checks the credentials with
`authenticate(DEMO_ACCOUNTS, ...)` from the shared logic, standing in for a
`POST /login`. A real app never ships passwords to the browser.

## The Angular 13 idiom

```ts
@Injectable({ providedIn: 'root' })
export class AuthGuard implements CanActivate {
  constructor(private readonly auth: AuthService, private readonly router: Router) {}
  canActivate(): boolean | UrlTree {
    return this.auth.isSignedIn() || this.router.parseUrl('/login');
  }
}

// app-routing.module.ts
{ path: 'dashboard', canActivate: [AuthGuard], loadChildren: () => import('./dashboard/dashboard.module').then((m) => m.DashboardModule) }
```

`login()` returns a lazy observable (`defer`), like an `HttpClient` call. With
RxJS 7 (new in Angular 13) the component awaits it instead of subscribing:

```ts
async submit(): Promise<void> {
  // ...validateLogin first...
  const user = await firstValueFrom(this.auth.login(email, password));
  if (user) await this.router.navigateByUrl('/dashboard');
  else { this.failed = true; this.cdr.markForCheck(); }
}
```

## Common mistakes

- Calling `router.navigate()` inside a guard and returning `false`: return a
  `UrlTree` instead, so the redirect belongs to the navigation that caused it
  (its `navigateByUrl()` promise resolves to `true`, not `false`).
- Providing the guard or `AuthService` in a lazy module: the guard runs before
  the module is loaded, and a second `AuthService` would not know the user.
- Trusting `sessionStorage`: parse it defensively (`readStoredUser`).
- Using the deprecated `toPromise()`: it resolves to `undefined` when the
  observable completes empty; `firstValueFrom` rejects with `EmptyError`.
- Forgetting `markForCheck()` after an `await` in an `OnPush` component.
- Giving field errors `role="alert"`: screen readers would announce every one,
  and the page should have a single alert for the failed sign-in.
