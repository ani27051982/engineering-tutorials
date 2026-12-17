# What's new in NestJS 11

NestJS 11.0.0 was released on 16 January 2025. Each feature below is either
demonstrated by an endpoint (all under `/api/whats-new` are public) or, where
it has no visible effect, explained.

| Feature | Where | Demo |
|---|---|---|
| **Express 5 by default** | `whats-new.controller.ts` (`@Get('docs/*path')`) | `GET /api/whats-new/docs/guide/getting-started` |
| **JSON logging** (`ConsoleLogger({ json: true })`) | `main.ts` (`LOG_FORMAT=json`), `json-log.ts` | `GET /api/whats-new/json-log?message=hello` |
| **`ParseDatePipe`** (first shipped in 10.4.10) | `dashboard/dashboard.controller.ts` | `GET /api/orders?from=2026-11-20` (signed in) |
| **cache-manager v6+ with Keyv** | `app.module.ts` | `GET /api/whats-new/cached-clock` twice: the second answer is cached |
| **Faster startup (new module keys)** | Nest core | explained |
| **Node.js 20+** | `.nvmrc` (22) | `GET /api/whats-new/runtime` |
| **Termination hooks in reverse order** | Nest core | explained |

## Express 5

Express 5 uses path-to-regexp 8, which changed the route syntax:

| Express 4 (Nest 10) | Express 5 (Nest 11) |
|---|---|
| `@Get('docs/*')`, read `req.params[0]` | `@Get('docs/*path')`, `@Param('path')` is `string[]` |
| `@Get('users/:id?')` | `@Get('users{/:id}')` |

```ts
@Get('docs/*path')
docs(@Param('path') segments: string[]) { // /docs/a/b -> ['a', 'b']
  return { segments, path: segments.join('/') };
}
```

`*path` needs at least one segment (`/docs` is a 404); `docs{/*path}` makes
it optional. Nest 11 still accepts old patterns with a warning and converts
them, but new code should use the named form.

## JSON logging

```ts
const app = await NestFactory.create(AppModule, {
  logger: new ConsoleLogger({ json: true, colors: false }),
});
// {"level":"log","pid":123,"timestamp":1734000000000,"message":"Nest application successfully started","context":"NestApplication"}
```

Run `LOG_FORMAT=json npm run start:prod` to see every startup line as JSON.
The demo endpoint logs one message with a subclass that also keeps the line
it printed (`CapturingJsonLogger`), and returns it.

## Faster startup

Before 11, Nest identified each module by hashing its entire metadata (for a
dynamic module, the whole `forRoot(...)` options object), which got slow in
apps with many dynamic modules. Nest 11 gives modules cheap, reference-based
keys instead. Nothing to change in your code.

## Termination hooks

`onModuleDestroy`, `beforeApplicationShutdown` and `onApplicationShutdown`
now run in the reverse order of initialisation, so a module that depends on
the database is shut down before the database module is.

## Common mistakes

- Copying Nest 10 wildcard routes (`'*'`) into Nest 11 and ignoring the
  startup warning.
- Reading the wildcard as a string: it is an array of URL-decoded segments.
- `json: true` together with `colors: true` (or `compact: false`): the logger
  then pretty-prints each object with `util.inspect`, which a log shipper
  cannot parse. Keep colours off in JSON mode.
