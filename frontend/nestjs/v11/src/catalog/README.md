# Catalogue: controller, service, entity

**Concept.** The classic Nest layering. A *controller* maps HTTP to method
calls, a *service* holds the rules, a TypeORM *repository* talks to the
database. Each layer is injected into the one above it, so each can be tested
with the layer below mocked.

| File | Role |
|---|---|
| `product.entity.ts` | `@Entity('product')`: the table, implementing the shared `Product` interface |
| `catalog.service.ts` | `CatalogService`: seeds the table, then `list`, `findOne`, `categories` with the shared `filterProducts` / `categories` |
| `catalog.controller.ts` | `GET /api/products`, `GET /api/products/:id`, `GET /api/categories` (all `@Public()`) |
| `dto/product-query.dto.ts` | the query-string DTO checked by the global `ValidationPipe` |
| `catalog.module.ts` | `TypeOrmModule.forFeature([ProductEntity])`, exports `CatalogService` for GraphQL |

## The idioms used here

- `@InjectRepository(ProductEntity)` gives a typed `Repository<ProductEntity>`.
- `ParseIntPipe` on `:id` answers `400` for `abc` before the method runs.
- The service returns `null` for an unknown id; the **controller** turns that
  into `404`, the **resolver** into GraphQL `null`. Transport concerns stay out
  of the service.
- `OnModuleInit` seeds the table from `data/products.json` when it is empty:
  on every start with sql.js, only the first time on a real database.

```ts
@Get('products/:id')
async findOne(@Param('id', ParseIntPipe) id: number): Promise<Product> {
  const product = await this.catalog.findOne(id);
  if (!product) throw new NotFoundException(`No product with id ${id}`);
  return product;
}
```

Filtering runs in memory with the shared `filterProducts`, the same function
the frontend lessons run, so the rules can never drift apart. With a large
table you would translate the query to SQL (`ILike`, `ORDER BY`) and keep the
shared function as the oracle in tests.

## In NestJS 11

Nothing in this lesson changed from the NestJS 10 folder: controllers,
pipes, TypeORM and DTOs work the same on Express 5. (Express 5's stricter
route syntax only matters for wildcard and optional routes; see
[whats-new](../whats-new/README.md).)

## Common mistakes

- Putting `NotFoundException` in the service: the GraphQL resolver then can't
  return `null` for "not found".
- `filterProducts` sorts the array it is given. Pass a fresh array (TypeORM's
  `find()` does), never a cached one shared between requests.
- Forgetting `@Public()`: the global guard then demands a token to browse.
