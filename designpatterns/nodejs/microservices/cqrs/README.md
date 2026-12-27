# CQRS (Node.js)

**What it is.** Command Query Responsibility Segregation: writes and reads use
different models. `CatalogWriteModel` takes commands for a product catalogue,
validates them against its own state and appends events. `ProductListView` is a
denormalised read model (rows grouped by category with price and an in-stock
flag) changed only by `CatalogProjector`.

```text
command --> CatalogWriteModel --events--> CatalogProjector.project() --> ProductListView <-- query
```

Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

**How it works.** Commands return nothing; a broken rule throws
`CommandRejectedError` and records no event. Events carry positions 1, 2, 3...
and `StockAdjusted` carries the resulting quantity, so the view needs no stock
arithmetic. The view remembers its `checkpoint()`; `project()` applies only
later events, so a second call applies nothing. The read side is eventually
consistent: it shows old data until `project()` runs, and `lag()` says how far
behind it is. The step is explicit so tests can observe the stale read.

**When to use it.** Reads and writes have very different shapes or loads, or
several read views are needed from the same data.

## Trade-offs

- **Pro:** each side has a model shaped for its job; read views are cheap and scale separately.
- **Pro:** a new view can be built by replaying the events.
- **Con:** two models plus a projector to keep in step.
- **Con:** reads are stale for a while; overkill for simple CRUD.

## API

| Member | Description |
|---|---|
| `new CatalogWriteModel()` | `createProduct(sku, name, category, priceCents)`, `changePrice(sku, priceCents)`, `adjustStock(sku, delta)`, `eventsAfter(position)`, `lastPosition()` |
| Events | `ProductCreated`, `PriceChanged`, `StockAdjusted(position, sku, delta, quantity)` (frozen classes) |
| `new ProductListView()` | `apply(event)`, `listCategory(category)` → `[{ sku, name, priceCents, inStock }]` sorted by sku, `categories()`, `checkpoint()` |
| `new CatalogProjector(writeModel, view)` | `project()` → events applied, `lag()` |
| `CommandRejectedError` | a command was refused |

## Usage

```js
const catalog = new CatalogWriteModel();
const view = new ProductListView();
const projector = new CatalogProjector(catalog, view);
catalog.createProduct('p1', 'Mug', 'kitchen', 1200);
view.listCategory('kitchen'); // [] - stale until projected
projector.project();
view.listCategory('kitchen'); // [{ sku: 'p1', name: 'Mug', priceCents: 1200, inStock: false }]
```

## Common mistakes

- Letting the read model query the write model's state "just this once".
- Projecting from the start every time without a checkpoint, so events apply twice.
- Validating in the projector: an event that exists has already happened.
- Treating the stale read right after a command as a bug.
- Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.

## How to run

`cqrs.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/cqrs/cqrs.js
```
