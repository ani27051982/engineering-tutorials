# Dashboard (Angular 12)

**Concept.** A protected page that loads data and derives statistics from it.
`computeStats()` (shared logic) does the maths; the component only renders.

## Files

| File | Role |
|---|---|
| `dashboard.module.ts` | Lazy feature module; the route that loads it has `canActivate: [AuthGuard]` |
| `order.service.ts` | `OrderService.getOrders()`: `GET /api/orders.json` |
| `dashboard.component.ts` | Welcome line, four stats, revenue table, Sign out |

## The Angular 12 idiom

Two `async` pipes, one for the user and one for the stats, both `OnPush`.
The template uses **nullish coalescing**, new in Angular 12 templates:

```html
<dd data-testid="stat-top-category">{{ stats.topCategory ?? 'None' }}</dd>
```

Before Angular 12 you had to write `stats.topCategory || 'None'` (wrong for
`''` or `0`) or a ternary.

## Common mistakes

- Computing statistics in the template (`*ngFor` + sums): logic in templates
  is untestable and runs on every change detection.
- Forgetting the error state: a failed request should say so with
  `role="alert"` rather than spin forever.
- Signing out without navigating away: the guard only runs on navigation.
