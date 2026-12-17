# Sign in, session and guard (Angular 14)

**Concept.** A sign-in form, a service that remembers who is signed in, and a
route guard that keeps signed-out users away from the dashboard.

## Files

| File | Role |
|---|---|
| `auth.module.ts` | Lazy feature module for `/login` |
| `login.component.ts` | Typed form from `NonNullableFormBuilder`; shared `validateLogin` messages; `await firstValueFrom(...)` |
| `auth.service.ts` | `AuthService`: user in a `BehaviorSubject` and in `sessionStorage['tutorial.user']` |
| `auth.guard.ts` | `AuthGuard implements CanActivate`, dependencies from `inject()` |

There is **no backend**: `login()` checks the credentials with
`authenticate(DEMO_ACCOUNTS, ...)` from the shared logic, standing in for a
`POST /login`. A real app never ships passwords to the browser.

## The Angular 14 idiom

```ts
// login.component.ts: typed reactive form
readonly form = inject(NonNullableFormBuilder).group({ email: '', password: '' });
const { email, password } = this.form.getRawValue(); // { email: string; password: string }

// auth.guard.ts: still a class, but no constructor
@Injectable({ providedIn: 'root' })
export class AuthGuard implements CanActivate {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  canActivate(): boolean | UrlTree {
    return this.auth.isSignedIn() || this.router.parseUrl('/login');
  }
}
```

## Common mistakes

- Calling `inject()` outside an injection context (in a method or a
  `setTimeout`): it only works while Angular is creating the object, i.e. in
  field initializers, constructors and factory functions.
- Calling `router.navigate()` inside a guard and returning `false`: return a
  `UrlTree` instead.
- Providing the guard or `AuthService` in a lazy module: the guard runs before
  the module loads.
- Giving field errors `role="alert"`: the page should have a single alert,
  for the failed sign-in.
