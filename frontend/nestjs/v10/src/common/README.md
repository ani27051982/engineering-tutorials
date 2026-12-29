# common/: the glue every lesson shares

Not a lesson of its own: four small files the modules lean on.

| File | What it does |
|---|---|
| `configure-app.ts` | `configureApp(app)`: global prefix `/api`, the global `ValidationPipe`, CORS. Called by `main.ts` **and** the e2e tests, so both run the same stack. |
| `logic-errors.ts` | `asBadRequest(fn)`: calls the shared logic and maps the plain `Error` it throws to `400 Bad Request` with the same message. A `TypeError` or `RangeError` passes through and stays a 500. |
| `integer-id.ts` | `isPossibleId(id)`: whether an id fits a 32-bit column, so an impossible one is a 404 on every database. |
| `data-file.ts` | `readDataFile('products')`: reads the generated demo data in `data/` for seeding. |

## Why no global exception filter?

Nest already turns every `HttpException` into the standard body
`{ statusCode, message, error }`, which is exactly what `api.md` asks for. A
global filter that turned *every* `Error` into a 400 would hide real bugs
(a `TypeError` is a 500, the server's fault). So the translation happens
explicitly, where the shared logic is called:

```ts
list(query: CatalogQuery) {
  return asBadRequest(() => filterProducts(products, query)); // "Unknown sort x" -> 400
}
```

The check inside is `error.constructor === Error`, not `error instanceof
Error`: every built-in error is an `instanceof Error`, so that test would turn
the `TypeError` into a 400 as well and send its text to the client.

## Common mistakes

- Calling `app.setGlobalPrefix` / `useGlobalPipes` only in `main.ts`; the e2e
  tests then exercise a different app than production.
- `whitelist: true` strips every property *without* a class-validator
  decorator, including fields of GraphQL `@ArgsType()` classes. Give each one
  at least `@IsOptional()`.
