# CQRS (Go)

**What it is.** Command Query Responsibility Segregation: writes and reads use
different models. `CatalogWriteModel` validates catalogue commands against its
own state and appends events; `ProductListView` is a denormalised read model
(rows grouped by category with price and an in-stock flag) changed only by
`CatalogProjector`.

```text
command --> CatalogWriteModel --events--> CatalogProjector.Project() --> ProductListView <-- query
```

Behaviour matches `fixtures/regression/cqrs.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## How it works

1. Commands return only an error; a broken rule returns an error wrapping
   `ErrCommandRejected` and records no event.
2. Events (`ProductCreated`, `PriceChanged`, `StockAdjusted`) carry positions
   1, 2, 3...; `StockAdjusted` carries the resulting quantity, so the view
   needs no stock arithmetic.
3. The view remembers its `Checkpoint()`; `Project()` applies only later
   events, so a second call applies nothing.
4. The read side is eventually consistent: it shows old data until
   `Project()` runs, and `Lag()` says how far behind it is. The step is
   explicit so tests can observe the stale read.

**When to use it.** Reads and writes have very different shapes or loads, or
several read views are needed from the same data.

## Trade-offs

* Pro: each side has a model shaped for its job; views scale separately and
  can be rebuilt from the events.
* Con: two models plus a projector to keep in step; reads are stale for a while.
* Con: overkill for simple CRUD.

## API

```go
func NewCatalogWriteModel() *CatalogWriteModel
func (w *CatalogWriteModel) CreateProduct(sku, name, category string, priceCents int) error
func (w *CatalogWriteModel) ChangePrice(sku string, priceCents int) error
func (w *CatalogWriteModel) AdjustStock(sku string, delta int) error
func (w *CatalogWriteModel) EventsAfter(position int) []CatalogEvent
func (w *CatalogWriteModel) LastPosition() int
func NewProductListView() *ProductListView
func (v *ProductListView) Apply(event CatalogEvent)
func (v *ProductListView) ListCategory(category string) []ProductRow // sorted by SKU
func (v *ProductListView) Categories() []string
func (v *ProductListView) Checkpoint() int
func NewCatalogProjector(w *CatalogWriteModel, v *ProductListView) *CatalogProjector
func (p *CatalogProjector) Project() int
func (p *CatalogProjector) Lag() int
```

## Usage

```go
w, v := cqrs.NewCatalogWriteModel(), cqrs.NewProductListView()
p := cqrs.NewCatalogProjector(w, v)
_ = w.CreateProduct("p1", "Mug", "kitchen", 1200)
_ = v.ListCategory("kitchen") // empty: stale until projected
p.Project()
_ = v.ListCategory("kitchen") // [{p1 Mug 1200 false}]
```

## Common mistakes

* Letting the read model query the write model's state "just this once".
* Projecting from the start every time without a checkpoint.
* Validating in the projector: an event that exists has already happened.
* Treating the stale read right after a command as a bug.
* Saving the view and its checkpoint in two steps when they live in a database.
  A crash in between applies events twice or skips them; write both in one
  transaction.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/cqrs/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
