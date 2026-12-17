# Dashboard (Angular 19)

**Concept.** A protected page that loads data and derives statistics:
`GET /api/orders.json`, then `computeStats()` from the shared logic.

## Files

| File | What it does |
|---|---|
| `order.service.ts` | `HttpClient.get` of the orders |
| `dashboard.component.ts` | Welcome line, Sign out, `rxResource()` + `computed()` stats, deferred table |
| `category-table.component.ts` | Revenue per category (`input.required()`), loaded with `@defer` |

## The Angular 19 idiom

```ts
readonly orders = rxResource({ loader: () => this.orderService.getOrders() });
readonly stats = computed(() => computeStats(this.orders.value() ?? []));
```

The stats are an ordinary `computed()` over the resource's value, so the
`map(computeStats)` inside the Observable pipe of v16 to v18 is gone, and a
`this.orders.reload()` would refresh everything that depends on it.

## Common mistakes

- Deriving stats inside the loader: keep the loader to fetching, and derive
  with `computed()` so a reload or a local edit recomputes them.
- Referencing the deferred table component outside `@defer`, which makes it eager.
- Summing refunded or pending orders: only `paid` orders count.
