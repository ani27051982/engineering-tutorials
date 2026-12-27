# CQRS (Command Query Responsibility Segregation)

Package `microservices.cqrs` · tests: `tests/unit/microservices/cqrs/`, plus the integration and regression suites. Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in `designpatterns/contracts/microservices_data.md`.

## How to run

`CatalogProjector.java` has a `main` that runs this lesson on a small example and prints one line per step: commands go to the write model, which validates them and records events; the read side (a denormalised list per category) only changes when the projector applies those events, so it is briefly stale and `lag()` says by how much. A rejected command records no event.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.cqrs.CatalogProjector
# or without make:
mvn -q compile && java -cp target/classes microservices.cqrs.CatalogProjector
```

## Concept
Writes and reads use different models. `CatalogWriteModel` takes commands for a product catalogue, validates them against its own state and appends events to its log. `ProductListView` is a denormalised read model (rows grouped by category with price and an in-stock flag) that is changed only by `CatalogProjector`, which applies the events the view has not seen yet.

```text
command --> CatalogWriteModel --events--> CatalogProjector.project() --> ProductListView <-- query
```

## How it works
- Commands (`createProduct`, `changePrice`, `adjustStock`) return nothing; a broken rule throws `CommandRejectedException` and records no event.
- Events carry a position (1, 2, 3, ...). `StockAdjusted` carries the resulting quantity, so the view needs no stock arithmetic.
- The view remembers its `checkpoint` (last applied position). `project()` applies only events after it, so running it twice applies each event once.
- The read side is eventually consistent: after a command the view shows old data until `project()` runs; `lag()` says how many events it is behind. The step is explicit here so tests can observe the stale read.

## When to use it
- Reads and writes have very different shapes or loads (a busy listing page over a rule-heavy write model).
- Several read views are needed from the same data (a list, a search index, a report).

## Trade-offs
| Pro | Con |
|---|---|
| Each side has a model shaped for its job | Two models to keep in step, plus the projector |
| Read views are cheap to query and scale separately | Reads are stale for a while (eventual consistency) |
| New views can be built by replaying events | More moving parts than plain CRUD; overkill for simple data |

## API
| Member | Meaning |
|---|---|
| `CatalogWriteModel()` | `createProduct(sku, name, category, priceCents)`, `changePrice(sku, priceCents)`, `adjustStock(sku, delta)`, `eventsAfter(position)`, `lastPosition()` |
| `CatalogEvent` | sealed: `ProductCreated`, `PriceChanged`, `StockAdjusted(position, sku, delta, quantity)` |
| `ProductListView()` | `apply(event)`, `listCategory(category)` (sorted by sku), `categories()` (sorted), `checkpoint()` |
| `ProductRow` | record `(sku, name, priceCents, inStock)` |
| `CatalogProjector(writeModel, view)` | `project()` → events applied, `lag()` |
| `CommandRejectedException` | a command was refused |

## Usage
```java
CatalogWriteModel catalog = new CatalogWriteModel();
ProductListView view = new ProductListView();
CatalogProjector projector = new CatalogProjector(catalog, view);
catalog.createProduct("p1", "Mug", "kitchen", 1200);
assertEquals(List.of(), view.listCategory("kitchen")); // stale until projected
projector.project();
assertEquals(List.of(new ProductRow("p1", "Mug", 1200, false)), view.listCategory("kitchen"));
```

## Common mistakes
- Letting the read model query the write model's state "just this once": the two sides are coupled again.
- Projecting from the start every time without a checkpoint, so events are applied twice.
- Validating in the projector: by the time an event exists it has already happened.
- Reading your own write from the read model immediately after a command and treating the stale answer as a bug.
- Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.
