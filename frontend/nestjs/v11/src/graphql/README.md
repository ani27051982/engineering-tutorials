# GraphQL: code first, one service for two APIs

**Concept.** The same catalogue, served as GraphQL at `/graphql` by Apollo
Server. *Code first*: decorated TypeScript classes generate the schema, so the
types cannot drift from the code. The resolver reuses `CatalogService`, which
is the point: REST and GraphQL are two faces of one service.

| File | Role |
|---|---|
| `product.model.ts` | `@ObjectType('Product')` with `@Field(() => Int)` for the integers |
| `products.args.ts` | `@ArgsType()` with defaults (`search = ""`, `category = "all"`, `sort = "name"`) |
| `catalog.resolver.ts` | `products`, `product(id)`, `categories` queries, `@Public()` |
| `graphql-api.module.ts` | `GraphQLModule.forRoot<ApolloDriverConfig>({ driver: ApolloDriver, autoSchemaFile: true, ... })` |

The generated schema (tested against `contracts/api.md`):

```graphql
type Product { id: Int!, name: String!, category: String!, priceCents: Int!, stock: Int!, rating: Int! }
type Query {
  products(category: String = "all", search: String = "", sort: String = "name"): [Product!]!
  product(id: Int!): Product
  categories: [String!]!
}
```

## The idioms used here

- `@nestjs/graphql` 13 + `@nestjs/apollo` 13 + Apollo Server 5 on Express 5,
  the stack that matches Nest 11. The driver mounts Apollo with
  `@as-integrations/express5`, which you install yourself (it is a peer
  dependency; without it `/graphql` fails at startup). The resolver, model
  and args classes did not change from the NestJS 10 folder.
- `context: ({ req }) => ({ req })` hands the request to the global
  `JwtAuthGuard`, which knows how to find it in a GraphQL context.
- An unknown sort throws `BadRequestException` in the service; Apollo returns
  it as an entry in `errors` with HTTP 200, the GraphQL convention.
- Two settings keep server internals out of `errors`.
  `includeStacktraceInErrorResponses: false`: by default Apollo Server adds the
  stack trace, file paths included, unless `NODE_ENV` is `production` or
  `test`. `formatError: hideUnexpectedError`: the text of an unexpected error
  (a database host, a piece of SQL) becomes "Internal server error", as REST
  does it; Nest logs the original.

```bash
curl -s localhost:3000/graphql -H 'content-type: application/json' \
  -d '{"query":"{ products(search: \"set\") { id name priceCents } }"}'
```

## Common mistakes

- `@Field() price: number` becomes `Float`; integers need `() => Int`.
- With the global `ValidationPipe({ whitelist: true })`, `@ArgsType()` fields
  without a class-validator decorator are silently stripped (see
  `tests/regression/graphql-args-whitelist.regression.spec.ts`).
- Expecting `/api/graphql`: GraphQLModule ignores the global prefix.
