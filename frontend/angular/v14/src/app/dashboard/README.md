# Dashboard (Angular 14)

**Concept.** A protected page that loads data and derives statistics from it.
`computeStats()` (shared logic) does the maths; the component only renders.

## Files

| File | Role |
|---|---|
| `dashboard.module.ts` | Lazy feature module; its route has `canActivate: [AuthGuard]` and `title: 'Dashboard'` |
| `order.service.ts` | `OrderService.getOrders()`: `GET /api/orders.json` |
| `dashboard.component.ts` | Welcome line, four stats, revenue table, Sign out |

## The Angular 14 idiom

No constructor: dependencies come from `inject()`, and the stats stream is a
field initializer.

```ts
private readonly auth = inject(AuthService);
readonly stats$ = toLoadState(inject(OrderService).getOrders().pipe(map(computeStats)));
```

The page title ("Dashboard · Angular 14 tutorial") comes from the route's
`title`, not from code in a component.

## Common mistakes

- Computing statistics in the template: untestable, and it runs on every
  change detection.
- Forgetting the error state (`role="alert"`).
- Signing out without navigating away: the guard only runs on navigation.
