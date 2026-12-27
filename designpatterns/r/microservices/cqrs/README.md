# CQRS (R)

**What it is.** Command Query Responsibility Segregation: the model that accepts changes
is not the model that answers queries. `CatalogWriteModel` validates commands and records
each accepted change as an event; `CatalogProjector` applies those events to
`ProductListView`, a read model shaped for one query (the products of a category with price
and an in-stock flag). The view changes only when `project()` runs, so it can be stale.

```text
command --> CatalogWriteModel --events--> CatalogProjector --> ProductListView <-- query
```

Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## How it works

* Commands (`create_product`, `change_price`, `adjust_stock`) are validated first and
  record an event only if they succeed; a refused command signals `command_rejected_error`
  and records nothing. Stock may not go below zero.
* Events are lists with `type` (`"ProductCreated"`, `"PriceChanged"`, `"StockAdjusted"`)
  and a 1-based `position`.
* `project()` applies the events after the view's checkpoint and returns how many;
  projecting again applies nothing twice. `lag()` is how many events the view has not seen.
* `list_category()` and `categories()` sort in plain string order (`sort(method =
  "radix")`), not the locale's collation, so every language agrees.

## Trade-offs

| Pros | Cons |
|---|---|
| Each side stays simple and can be stored and scaled separately | The read side is eventually consistent |
| New read models without touching the write side | More moving parts; a projection bug needs a rebuild |

## API

| Name | Purpose |
|---|---|
| `CatalogWriteModel$new()`: `create_product(sku, name, category, price_cents)`, `change_price(sku, price_cents)`, `adjust_stock(sku, delta)`, `events_after(position)`, `last_position()` | Write side |
| `ProductListView$new()`: `apply(event)`, `list_category(category)`, `categories()`, `checkpoint()` | Read side; rows are `list(sku, name, price_cents, in_stock)` |
| `CatalogProjector$new(write_model, view)`: `project()`, `lag()` | Moves events to the view |

## Usage

```r
write <- CatalogWriteModel$new()
view <- ProductListView$new()
projector <- CatalogProjector$new(write, view)
write$create_product("p1", "Mug", "kitchen", 1200)
length(view$list_category("kitchen")) # 0: not projected yet
projector$project()                    # 1
view$list_category("kitchen")[[1]]$name # "Mug"
```

## Common mistakes

* Querying the write model "just this once", so the two models drift back together.
* Projecting from the start every time instead of from a checkpoint.
* Recording the event before validating the command.
* Hiding the lag from users instead of designing for it.
* Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.

## How to run

`cqrs.R` ends with a demo that exercises this lesson and prints each step; it sits in an
`if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a script,
never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/cqrs/cqrs.R
```
