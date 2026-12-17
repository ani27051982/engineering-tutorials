# Dashboard (Angular 17)

**Concept.** A protected page that loads data and derives statistics:
`GET /api/orders.json`, then `computeStats()` from the shared logic.

## Files

| File | What it does |
|---|---|
| `order.service.ts` | `HttpClient.get` of the orders |
| `dashboard.component.ts` | Welcome line, Sign out, stats, and the deferred table |
| `category-table.component.ts` | Revenue per category (`input.required()`), loaded with `@defer` |

## The Angular 17 idiom: a deferrable view

```html
@defer (on idle) {
  <app-category-table [rows]="stats.revenueByCategory" />
} @placeholder {
  <p class="muted">The category table loads when the browser is idle.</p>
} @loading {
  <p class="muted">Loading the category table…</p>
}
```

The compiler moves `CategoryTableComponent` into its own chunk (see
`category-table-component` in the build output). It is only fetched when the
browser is idle, after the numbers above it are on screen.

## Common mistakes

- Referencing the deferred component anywhere outside `@defer` (in another
  template or in code): it is then eagerly loaded and the split silently stops.
- Using `on viewport` and testing in jsdom, which has no IntersectionObserver.
  `on idle` works everywhere (it falls back to `setTimeout`).
- Summing refunded or pending orders: only `paid` orders count.
