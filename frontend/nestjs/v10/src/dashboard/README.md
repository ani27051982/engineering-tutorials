# Dashboard: aggregates and response caching

**Concept.** Read-only figures over the `orders` table, with a short-lived
response cache, because a dashboard is polled far more often than its data
changes.

| File | Role |
|---|---|
| `order.entity.ts` | `@Entity('orders')` (`order` alone is an SQL keyword) |
| `dashboard.service.ts` | seeds from `data/orders.json`; `stats()` = shared `computeStats`; `list(status)` newest first |
| `dashboard.controller.ts` | `GET /api/dashboard` (cached), `GET /api/orders?status=` |
| `dto/orders-query.dto.ts` | the query DTO |

## The NestJS 10 idiom: `@nestjs/cache-manager`

Nest 10 moved `CacheModule`, `CacheInterceptor` and `@CacheTTL()` out of
`@nestjs/common` into their own package, `@nestjs/cache-manager` (2.x, with
`cache-manager` 5, where TTLs are **milliseconds**).

```ts
// app.module.ts: one store for the whole app
CacheModule.register({ isGlobal: true, ttl: 5_000 }),

// dashboard.controller.ts
@Get('dashboard')
@UseInterceptors(CacheInterceptor)
@CacheTTL(5_000)
stats() { return this.dashboard.stats(); }
```

`CacheInterceptor` caches `GET` responses under the request URL. Guards run
before interceptors, so a caller without a token still gets 401, never a
cached body.

## Common mistakes

- Importing `CacheModule` from `@nestjs/common` (Nest 9 and earlier): it is
  gone in 10.
- Passing seconds: `ttl: 5` is five *milliseconds* in cache-manager 5.
- Caching per-user routes by URL. The stats are the same for every user, so
  caching them is safe; `/api/todos` is not.
- Forgetting that `/api/dashboard?x=1` is a different cache key.
