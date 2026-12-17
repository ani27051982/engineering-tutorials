# Dashboard (Angular 15)

**Concept.** A protected page that loads data and derives statistics from it.
`computeStats()` (shared logic) does the maths; the component only renders.

## Files

| File | Role |
|---|---|
| `dashboard.routes.ts` | `DASHBOARD_ROUTES`, lazy-loaded; the parent route in `app.routes.ts` has `canActivate: [authGuard]` |
| `dashboard.component.ts` | Standalone page: welcome line, four stats, revenue table, Sign out |
| `order.service.ts` | `OrderService.getOrders()`: `GET /api/orders.json` |

## The Angular 15 idiom

A guarded `loadChildren` that loads a **`Routes` array** instead of an
NgModule; the guard runs before the chunk is downloaded. The component is
standalone and imports `MoneyPipe` directly.

```ts
{ path: 'dashboard', canActivate: [authGuard], loadChildren: () => import('./dashboard/dashboard.routes').then((m) => m.DASHBOARD_ROUTES) }
```

## Common mistakes

- Computing statistics in the template: untestable, and it runs on every
  change detection.
- Forgetting the error state (`role="alert"`).
- Signing out without navigating away: the guard only runs on navigation.
