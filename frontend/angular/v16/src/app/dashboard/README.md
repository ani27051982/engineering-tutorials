# Dashboard (Angular 16)

**Concept.** A protected page that loads data and derives statistics:
`GET /api/orders.json`, then `computeStats()` from the shared logic.

## Files

| File | What it does |
|---|---|
| `order.service.ts` | `HttpClient.get` of the orders |
| `dashboard.component.ts` | Welcome line, Sign out, stats; `toSignal()` over the request |
| `category-table.component.ts` | Revenue per category table (required `rows` input) |

The route is guarded in `app.routes.ts` with `canActivate: [authGuard]`.

## The Angular 16 idiom

```ts
readonly state = toSignal(toLoadState(inject(OrderService).getOrders().pipe(map(computeStats))), {
  initialValue: loadingState<DashboardStats>(),
});
```

The template reads `state().loading`, `state().error` and `state().data`; the
derived numbers are computed once per response, not on every change detection.

## Common mistakes

- Summing refunded or pending orders: only `paid` orders count.
- Rounding the average up: it is `Math.floor(revenue / paidCount)`.
- Trusting the guard alone in a real app: the server must refuse the data too.
