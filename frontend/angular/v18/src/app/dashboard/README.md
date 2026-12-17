# Dashboard (Angular 18)

**Concept.** A protected page that loads data and derives statistics:
`GET /api/orders.json`, then `computeStats()` from the shared logic.

## Files

| File | What it does |
|---|---|
| `order.service.ts` | `HttpClient.get` of the orders |
| `dashboard.component.ts` | Welcome line, Sign out, `@let stats`, deferred table |
| `category-table.component.ts` | Revenue per category (`input.required()`), loaded with `@defer` |

## The Angular 18 idioms

```html
} @else {
  @let stats = state().data;
  @if (stats) {
    ...
    @defer (on idle) {
      <app-category-table [rows]="stats.revenueByCategory" />
    } @placeholder { ... }
  }
}
```

`@defer` is stable in 18 (it was developer preview in 17). `@let` names the
stats; the plain `@if` narrows away `null` for the type checker.

## Common mistakes

- Referencing the deferred component outside `@defer`, which makes it eager.
- Using `on viewport` and testing in jsdom (no IntersectionObserver); `on idle`
  works everywhere.
- Summing refunded or pending orders: only `paid` orders count.
