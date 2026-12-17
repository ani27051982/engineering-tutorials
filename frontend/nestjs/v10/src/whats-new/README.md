# What's new in NestJS 10

NestJS 10.0.0 was released on 15 June 2023. Each feature below is either
demonstrated by an endpoint under `/api/whats-new` (all public) or, where this
API has nothing to show it with, explained.

| Feature | Where | Demo |
|---|---|---|
| **SWC builder** | `nest-cli.json` (`"builder": "swc"`, `"typeCheck": true`), `@swc/cli` + `@swc/core` | `GET /api/whats-new/build` answers `{"builder":"swc"}` after `make build` |
| **`CacheModule` moved to `@nestjs/cache-manager`** | `app.module.ts`, `dashboard.controller.ts`, `whats-new.controller.ts` | `GET /api/whats-new/cached-clock` twice: the second answer is cached |
| **`overrideModule()` in tests** | `clock.module.ts`, `tests/integration/override-module.spec.ts` | the test swaps `ClockModule` for a frozen clock |
| **Node.js 16+ / TypeScript 4.8+** | `.nvmrc` (20), `package.json` (TypeScript 5.7) | `GET /api/whats-new/runtime` |
| **Redis wildcard subscriptions** | microservices only | explained, not demoed |

## SWC

`nest build` normally runs `tsc`. With `compilerOptions.builder: "swc"` it
runs SWC, a compiler written in Rust that the Nest team measured at about 20
times faster. SWC only strips types, so `typeCheck: true` runs the type
checker alongside it (in a separate process) and keeps type errors fatal:

```json
{ "compilerOptions": { "builder": "swc", "typeCheck": true, "deleteOutDir": true } }
```

`make build` prints `Found 0 issues` (tsc) and `Successfully compiled: N
files with swc`. The `build` endpoint proves it at run time: it reads its own
compiled file and finds SWC's `_ts_decorate(` helper where tsc would emit
`__decorate(`. The tests still compile with ts-jest (tsc), so there it
answers `ts-node/ts-jest (no build)`.

## Cache

```ts
import { CacheInterceptor, CacheModule, CacheTTL } from '@nestjs/cache-manager'; // not '@nestjs/common'
```

## Redis wildcards

With the Redis transporter, `{ transport: Transport.REDIS, options: { wildcards: true } }`
subscribes with `PSUBSCRIBE`, so `@EventPattern('orders.*')` receives
`orders.created` and `orders.refunded`.

## Common mistakes

- Turning SWC on without `typeCheck`: a type error then builds and ships.
- SWC and circular imports between entity files: use `Relation<T>` wrapper
  types for TypeORM relations (not needed here: no relations).
