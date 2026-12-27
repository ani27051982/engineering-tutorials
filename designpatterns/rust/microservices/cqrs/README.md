# CQRS (Rust)

**Concept.** Command Query Responsibility Segregation: the model that accepts
changes is not the model that answers queries. `CatalogWriteModel` validates
commands and records each accepted change as a `CatalogEvent`;
`CatalogProjector` applies those events to `ProductListView`, a read model
shaped for one query (products of a category, with price and an in-stock
flag). The read side is updated only by `project`, so it can be stale.

```text
command --> CatalogWriteModel --events--> CatalogProjector --> ProductListView <-- query
```

Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

* Commands (`create_product`, `change_price`, `adjust_stock`) are checked
  first and record an event only if they succeed; a refused command is
  `CommandRejected` and records nothing. Stock may not go below zero.
* `project` applies the events after the view's checkpoint and returns how
  many; projecting again applies nothing twice. `lag` is how many events the
  view has not seen yet.
* `list_category` returns rows sorted by sku; `categories` is sorted too.

`CatalogProjector` is a unit struct: the write model and the view are passed
to each call, so the caller keeps ownership of both (no shared mutable state).

**When to use.** Reads and writes have very different shapes or loads, or a
query needs data denormalised in a way the write model should not be.

## Trade-offs

* Pro: each side is simple and can be scaled and stored separately; new read
  models can be added without touching the write side.
* Con: the read side is eventually consistent ("I saved it but the list
  doesn't show it"); more moving parts; a projection bug needs a rebuild.

## API

| Item | Meaning |
|---|---|
| `CatalogWriteModel::{new, create_product, change_price, adjust_stock, events_after, last_position}` | write side |
| `CatalogEvent::{ProductCreated, PriceChanged, StockAdjusted}` (`position()`) | recorded changes |
| `ProductListView::{new, apply, list_category, categories, checkpoint}`, `ProductRow { sku, name, price_cents, in_stock }` | read side |
| `CatalogProjector::{project, lag}` | moves events from the write side to the view |
| `CommandRejected(String)` | error for a refused command |

## Usage

```rust
use designpatterns::microservices::cqrs::*;

let (mut write, mut view) = (CatalogWriteModel::new(), ProductListView::new());
write.create_product("p1", "Mug", "kitchen", 1_200)?;
assert!(view.list_category("kitchen").is_empty()); // not projected yet
assert_eq!(CatalogProjector.project(&write, &mut view), 1);
assert_eq!(view.list_category("kitchen")[0].name, "Mug");
```

## Common mistakes

* Querying the write model "just this once", so the two models drift back
  together.
* Projecting from the start every time instead of from a checkpoint (events
  applied twice).
* Recording the event before validating the command.
* Hiding the lag from users instead of designing the UI for it.
* Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_cqrs
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
