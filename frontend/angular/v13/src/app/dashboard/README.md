# Dashboard (Angular 13)

**Concept.** A protected page that loads data and derives statistics from it.
`computeStats()` (shared logic) does the maths; the component only renders.

## Files

| File | Role |
|---|---|
| `dashboard.module.ts` | Lazy feature module; the route that loads it has `canActivate: [AuthGuard]` |
| `order.service.ts` | `OrderService.getOrders()`: `GET /api/orders.json` |
| `dashboard.component.ts` | Welcome line, four stats, revenue table, Sign out |

## The Angular 13 idiom

Two `async` pipes, one for the user and one for the stats, both `OnPush`.
The template uses **nullish coalescing** (`??`, allowed in templates since Angular 12):

```html
<dd data-testid="stat-top-category">{{ stats.topCategory ?? 'None' }}</dd>
```

`stats.topCategory || 'None'` would also replace an empty string.

## Common mistakes

- Computing statistics in the template (`*ngFor` + sums): logic in templates
  is untestable and runs on every change detection.
- Forgetting the error state: a failed request should say so with
  `role="alert"` rather than spin forever.
- Signing out without navigating away: the guard only runs on navigation.
