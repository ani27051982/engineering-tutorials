# Contract: the NestJS API

NestJS 10 and 11 each build the backend the frontend lessons stand in for.
Both versions serve exactly this API, so the same supertest suite shape
works in both and the differences between the versions stay visible.
Data: the products and orders in `frontend/fixtures/api/` (copied to each
project's `data/`), seeded into an SQLite database (TypeORM with `sql.js`,
an in-memory SQLite compiled to WebAssembly, so nothing native is built).
The logic is the shared `src/logic/*.ts` (see `logic.md`).

All routes are under the global prefix `/api`. Errors use Nest's standard
body: `{ "statusCode": 400, "message": ..., "error": "Bad Request" }`.

## Catalogue

| Method and path | Result |
|---|---|
| `GET /api/products?search=&category=&sort=` | `200` `Product[]` from `filterProducts` (missing params default to `''`, `all`, `name`). A sort other than `name`, `price-asc`, `price-desc` is `400`. |
| `GET /api/products/:id` | `200` the product, `404` when unknown, `400` when `:id` is not an integer (`ParseIntPipe`). |
| `GET /api/categories` | `200` `["books", "electronics", "kitchen", "toys"]` |

## Auth

| Method and path | Result |
|---|---|
| `POST /api/auth/login` `{email, password}` | `200` `{ accessToken, user: {email, name} }`. A body that fails `validateLogin` is `400` with `message` an array of the failing messages (`Email is required`, `Enter a valid email`, `Password is required`, `Password must be at least 8 characters`), enforced by a `ValidationPipe` with class-validator DTOs. Valid but wrong credentials: `401` with `message: "Invalid email or password"`. |
| `GET /api/auth/me` | `200` `{email, name}` with a valid `Authorization: Bearer <token>`, else `401`. |

Tokens are JWTs signed with `JWT_SECRET` (default `dev-only-secret`, read
through `ConfigService`), valid for one hour. A guard (`JwtAuthGuard`)
protects every route below except where noted, and a `@Public()` decorator
marks the open routes (the guard is global, so forgetting it fails closed).

## Todos (signed in)

Each user has their own list, stored in the `todo` table.

| Method and path | Result |
|---|---|
| `GET /api/todos?filter=all\|active\|completed` | `200` `{ todos: Todo[], remaining: number, label: string }`; another filter is `400`. |
| `POST /api/todos` `{title}` | `201` the new `Todo`; an invalid title is `400` with the `validateTitle` message. |
| `PATCH /api/todos/:id` `{title?, done?}` | `200` the updated todo; `404` for an id that is not yours. |
| `DELETE /api/todos/:id` | `204`; `404` for an id that is not yours. |
| `DELETE /api/todos?completed=true` | `200` `{ removed: n }` |

## Dashboard (signed in)

| Method and path | Result |
|---|---|
| `GET /api/dashboard` | `200` `computeStats(all orders)` |
| `GET /api/orders?status=` | `200` the orders, newest first, optionally filtered by status (`400` for an unknown status). |

## GraphQL (`/graphql`, code first, Apollo driver)

```graphql
type Product { id: Int!, name: String!, category: String!, priceCents: Int!, stock: Int!, rating: Int! }
type Query {
  products(search: String = "", category: String = "all", sort: String = "name"): [Product!]!
  product(id: Int!): Product          # null when unknown
  categories: [String!]!
}
```

GraphQL is public; it uses the same `CatalogService` as the REST controller,
which is the point of the lesson.

## Health

`GET /api/health` → `200` `{ status: "ok" }` (public).
