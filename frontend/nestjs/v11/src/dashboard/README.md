# Dashboard: aggregates, response caching and dates

**Concept.** Read-only figures over the `orders` table, with a short-lived
response cache, because a dashboard is polled far more often than its data
changes.

| File | Role |
|---|---|
| `order.entity.ts` | `@Entity('orders')` (`order` alone is an SQL keyword) |
| `dashboard.service.ts` | seeds from `data/orders.json`; `stats()` = shared `computeStats`; `list({ status, from })` newest first |
| `dashboard.controller.ts` | `GET /api/dashboard` (cached), `GET /api/orders?status=&from=` |
| `dto/orders-query.dto.ts` | the query DTO for `status` |

## The NestJS 11 idioms

**cache-manager v6+ with Keyv.** `@nestjs/cache-manager` 3 needs
`cache-manager` 6 or later, which stores everything through
[Keyv](https://keyv.org). Stores are Keyv instances or adapters; the old
`cache-manager-redis-store`-style packages are out. This folder pins
cache-manager 7 (the current line, same API as 6). TTLs stay in milliseconds.

```ts
// app.module.ts
import Keyv from 'keyv';
CacheModule.register({ isGlobal: true, ttl: 5_000, stores: [new Keyv()] }), // in-memory Map
// shared between instances: stores: [new KeyvRedis('redis://localhost:6379')] (@keyv/redis)

// dashboard.controller.ts: @CacheKey is new here, the rest as in Nest 10
@Get('dashboard')
@UseInterceptors(CacheInterceptor)
@CacheKey('dashboard')
@CacheTTL(5_000)
stats() { return this.dashboard.stats(); }
```

**One key per route.** `CacheInterceptor` uses the whole URL as the key, so
`?n=1`, `?n=2`, ... are separate entries. In Nest 10 that was bounded: the
memory store of cache-manager 5 is an LRU of 500 entries. `new Keyv()` is a
plain `Map` that removes an expired entry only when its key is read again: we
stored 20,000 keys with a TTL of 10 ms, and 200 ms later all 20,000 were still
there. Anyone could fill the memory through a public cached route, so both
cached routes here name their key with `@CacheKey()`. The alternative is a
store with a size limit, such as
`new Keyv({ store: new KeyvCacheableMemory({ lruSize: 500 }) })` from the
`cacheable` package, or Redis.

**`ParseDatePipe`.** `GET /api/orders?from=2026-11-20` keeps orders created
on or after that day; `from=not-a-date` is a 400 (`Validation failed
(invalid date format)`). The pipe first shipped in a late 10.4 patch
(10.4.10, November 2024) and is part of the 11 line; the NestJS 10 folder
does not use it.

```ts
@Get('orders')
list(
  @Query() query: OrdersQueryDto,
  @Query('from', new ParseDatePipe({ optional: true })) from?: Date,
) { return this.dashboard.list({ status: query.status, from }); }
```

`from` is an extension of `api.md`: without it the route behaves exactly as
the contract says.

## Common mistakes

- Passing a cache-manager 5 store (or `store: redisStore`) to
  `CacheModule.register` in Nest 11: use `stores: [keyv]`.
- Passing seconds: `ttl: 5` is five milliseconds.
- `ParseDatePipe` accepts whatever `new Date()` accepts (`2026-11`,
  `Nov 20 2026` in the server's time zone). If only `YYYY-MM-DD` is allowed,
  validate the format too (`@IsISO8601({ strict: true })`, or a regex).
- Caching per-user routes by URL: `/api/todos` must never be cached this way.
