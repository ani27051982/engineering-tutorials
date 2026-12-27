# CQRS (Command Query Responsibility Segregation)

**Separate the model that changes data from the model that is read. Commands
are validated by the write model and recorded as events; a projector keeps a
denormalised read model up to date.**

```text
commands --> CatalogWriteModel --events--> CatalogProjector.project() --> ProductListView <-- queries
             (rules, stock)     (positions 1, 2, 3, ...)                  (rows by category)
```

Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## The problem it solves

One model for both sides is a compromise. Shaped for the rules, every list
screen needs joins and computed fields; shaped for the screens, the rules get
scattered. CQRS gives each side the shape it needs.

## How it works

- `CatalogWriteModel` handles `create_product`, `change_price` and
  `adjust_stock`. It checks the rules against its own state (empty fields,
  price <= 0, unknown or duplicate sku, delta 0, stock below 0) and raises
  `CommandRejectedError` without recording anything. Otherwise it appends
  `ProductCreated`, `PriceChanged` or `StockAdjusted` with the next position.
- `ProductListView` holds rows `(sku, name, price_cents, in_stock)` grouped by
  category. It never reads the write model's state, only events.
  `StockAdjusted` carries the stock level after the change, so the view needs
  no arithmetic.
- `CatalogProjector.project()` applies the events after the view's checkpoint,
  in order, and returns how many it applied; a second call applies nothing.
  `lag()` says how far behind the view is.
- Until `project()` runs, queries return the old data: the read side is
  eventually consistent. The explicit step lets the tests show the stale read;
  in production a background worker projects continuously.
- `list_category` is sorted by sku, `categories()` alphabetically.

## When to use

- Reads and writes have very different shapes or loads (many list views, few
  updates).
- Several read models are needed from the same data (search, reports, a
  mobile list).
- Together with event sourcing (`../eventsourcing`), where the events exist
  anyway.

## Trade-offs

- Pro: each model stays simple and can be stored and scaled on its own; a new
  read model is built by replaying the events.
- Con: eventual consistency. A user may not see their own change at once
  (common fixes: read from the write side right after a command, or wait until
  the checkpoint reaches the command's position).
- Con: more moving parts (events, projector, checkpoints) than plain CRUD; not
  worth it for simple forms.

## API

| Member | Meaning |
|---|---|
| `CatalogWriteModel()` | `create_product(sku, name, category, price_cents)`, `change_price(sku, price_cents)`, `adjust_stock(sku, delta)`, `events_after(position) -> list[CatalogEvent]`, `last_position() -> int` |
| `ProductCreated`, `PriceChanged`, `StockAdjusted` | Frozen dataclasses, each with a `position`; `CatalogEvent` is their union |
| `ProductListView()` | `apply(event)`, `list_category(category) -> list[ProductRow]`, `categories() -> list[str]`, `checkpoint() -> int` |
| `ProductRow` | Frozen dataclass `(sku, name, price_cents, in_stock)` |
| `CatalogProjector(write_model, view)` | `project() -> int`, `lag() -> int` |
| `CommandRejectedError` | Raised by every refused command |

## Usage

```python
from microservices.cqrs import CatalogProjector, CatalogWriteModel, ProductListView, ProductRow

write, view = CatalogWriteModel(), ProductListView()
projector = CatalogProjector(write, view)
write.create_product("p1", "Mug", "kitchen", 1200)
write.adjust_stock("p1", 3)
assert view.list_category("kitchen") == []  # not projected yet
assert projector.project() == 2
assert view.list_category("kitchen") == [ProductRow("p1", "Mug", 1200, True)]
```

## Common mistakes

- Projecting from the start every time, or losing the checkpoint, so stock or
  counters are applied twice.
- Recording the event before validating the command (the read side shows a
  change the write side refused).
- Querying the write model from screens "just this once", coupling the two
  sides again.
- Putting business rules in the read model; it only reflects what happened.
- Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.

## How to run

The `main()` at the end of [catalog.py](catalog.py) is a runnable demo
(commands change the write model, a projector feeds the read model, and the
view can lag); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.cqrs.catalog
```
