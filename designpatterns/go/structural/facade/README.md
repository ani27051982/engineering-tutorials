# Facade (Go)

**What it is.** One simple entry point over several subsystems.
`OrderFacade.PlaceOrder` reserves stock (`Inventory`), charges the customer
(`Payment`) and books shipping (`Shipping`), undoing earlier steps if a later
one fails.

**When to use it.** When clients repeat the same multi-step choreography over
a set of services, or when you want to shield clients from subsystem changes.

## Trade-offs

* Pro: callers make one call and handle one error.
* Pro: the clean-up order is written once, correctly.
* Con: a facade that grows every feature becomes a "god object". Keep it thin;
  the subsystems stay public for callers who need more control (the saga
  integration test uses them directly).
* Note: the rollback inside `PlaceOrder` is an in-process saga. Across real
  services you would use the saga pattern in `microservices/saga`.

## API

```go
func NewInventory() *Inventory   // AddProduct, Price, Available, Reserve, Release
func NewPayment() *Payment       // Deposit, Balance, Charge -> "tx-N", Refund
func NewShipping() *Shipping     // Ship -> "ship-N", Cancel, ActiveShipments
func NewOrderFacade(inv *Inventory, pay *Payment, ship *Shipping) *OrderFacade
func (f *OrderFacade) PlaceOrder(customer, sku string, qty int, address string) (Receipt, error)
// errors: ErrUnknownSKU, ErrInvalidQuantity, ErrOutOfStock, ErrInvalidAmount,
//         ErrInsufficientFunds, ErrInvalidAddress, ErrUnknownTransaction, ErrAlreadyRefunded, ErrUnknownShipment
```

## Usage

```go
f := facade.NewOrderFacade(inv, pay, ship)
r, err := f.PlaceOrder("ada", "book", 2, "1 Main St")
if errors.Is(err, facade.ErrInsufficientFunds) { /* stock already released */ }
```

## Common mistakes

* Forgetting compensation on a late failure (stock stays reserved forever).
* Hiding the subsystem error: wrap it with `%w` so `errors.Is` still works.
* Creating the subsystems inside the facade, which makes it untestable.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/facade/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
