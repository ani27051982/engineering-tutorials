# Auth: JWT login, a global guard and `@Public()`

**Concept.** `POST /api/auth/login` checks the credentials and returns a
signed JWT. Every later request sends it as `Authorization: Bearer <token>`.
One guard, registered globally, checks it before *every* controller and
resolver; open routes opt out with `@Public()`. Forgetting the decorator
therefore fails closed (401), never open.

| File | Role |
|---|---|
| `dto/login.dto.ts` | `LoginDto`, validated by the global `ValidationPipe` |
| `dto/login-rule.validator.ts` | `@FollowsLoginRules('email')`: a custom class-validator decorator that calls the shared `validateLogin` |
| `auth.service.ts` | `authenticate` from the shared logic, then `JwtService.signAsync` |
| `auth.controller.ts` | `POST /api/auth/login` (200), `GET /api/auth/me` |
| `jwt-auth.guard.ts` | `JwtAuthGuard`: reads `@Public()` with `Reflector`, verifies the token, sets `request.user` (HTTP and GraphQL) |
| `public.decorator.ts` | `@Public()` = `SetMetadata('isPublic', true)` |
| `current-user.decorator.ts` | `@CurrentUser()` parameter decorator |
| `auth.module.ts` | `JwtModule.registerAsync` (secret from `ConfigService`, 1 h expiry) and `{ provide: APP_GUARD, useClass: JwtAuthGuard }` |

## The idioms used here

```ts
// auth.module.ts: the guard runs for every route in the app
providers: [AuthService, { provide: APP_GUARD, useClass: JwtAuthGuard }],

// jwt-auth.guard.ts
const isPublic = this.reflector.getAllAndOverride<boolean>(IS_PUBLIC_KEY, [
  context.getHandler(), // method first, so it can override the class
  context.getClass(),
]);
```

The DTO does not use `@IsEmail()` or `@MinLength(8)`: those have their own
patterns and messages. A custom decorator that delegates to `validateLogin`
keeps the API's answer word for word what the sign-in forms show:
`["Enter a valid email", "Password must be at least 8 characters"]`.

The secret comes from `JWT_SECRET` through `ConfigService` (default
`dev-only-secret`, for local runs only). Whoever knows it can sign a token for
any user, and the default is public, so `jwtSecret()` stops the start when
`NODE_ENV` is `production` and the secret is still the default. No Passport: Nest's own docs show
this guard-only approach, and it keeps the moving parts visible.

## In NestJS 11

Unchanged from the NestJS 10 folder (`@nestjs/jwt` 11 and `@nestjs/config` 4
keep the same API). One Nest 11 change to the `Reflector` that reads
decorators like `@Public()`: when only one target carries object metadata,
`getAllAndMerge` now returns that object instead of a one-element array.
`getAllAndOverride`, used here, is unaffected.

## Common mistakes

- Registering the guard with `@UseGuards()` on each controller: the first
  controller someone forgets is wide open.
- Returning different errors for "unknown email" and "wrong password": it
  tells an attacker which emails have accounts.
- Hard-coding the secret, or signing tokens without an expiry.
- Reading the request with `context.switchToHttp()` in a guard that also runs
  for GraphQL; use `GqlExecutionContext` there.
- Storing plain-text passwords. The demo accounts are shared fixtures; a real
  app stores bcrypt/argon2 hashes in a `user` table.
