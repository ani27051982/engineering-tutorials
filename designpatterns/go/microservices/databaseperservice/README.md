# Database per Service (Go)

**What it is.** Each service owns its data; other services reach it only
through the owner's API, never by reading or writing its tables.
`OrderService` keeps orders in an unexported map and holds a pointer to the
customer *service*; `CustomerService` keeps customers and credit reservations
in an unexported map that no other package can touch.

```text
OrderService --ReserveCredit / ReleaseCredit--> CustomerService
     |                                                |
 orders (unexported)                      customers (unexported)
```

Behaviour matches `fixtures/regression/databaseperservice.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`.

## How it works

1. `PlaceOrder` checks its own data first (amount > 0, order id unused), then
   calls `CustomerService.ReserveCredit`. Only if that succeeds is the order
   stored, so a refused order leaves nothing behind.
2. Reserving exactly the available credit succeeds; one cent more returns
   `ErrCreditLimitExceeded`. An unknown customer returns `ErrUnknownCustomer`.
3. Reservations are keyed by order id and `ReleaseCredit` is idempotent (it
   returns `false` the second time), so a retried cancel cannot free credit twice.
4. `SharedDatabase` / `SharedDatabaseOrderService` show what breaks with one
   shared store: the order service copies the rule as `amount <= limit`,
   forgets credit already reserved, and two 60.00 orders on a 100.00 limit pass.

**When to use it.** Services are owned by different teams and must change
their storage independently, or need different kinds of database.

## Trade-offs

* Pro: loose coupling; schema changes, scaling and failures stay inside one service.
* Con: no joins and no ACID transaction across services (use a saga,
  `../saga`); cross-service queries need API composition or a CQRS read model
  (`../cqrs`).
* Con: some data is duplicated and other services see changes late.
* Here both "databases" are maps in one process and nothing is safe for
  concurrent use; in production they are separate databases.

## API

```go
func NewCustomerService() *CustomerService
func (s *CustomerService) RegisterCustomer(customerID string, creditLimitCents int) error
func (s *CustomerService) AvailableCredit(customerID string) (int, error)
func (s *CustomerService) ReserveCredit(customerID, orderID string, amountCents int) error
func (s *CustomerService) ReleaseCredit(customerID, orderID string) (bool, error)
func NewOrderService(customers *CustomerService) *OrderService
func (s *OrderService) PlaceOrder(orderID, customerID string, amountCents int) (Order, error)
func (s *OrderService) CancelOrder(orderID string) error
func (s *OrderService) OrderStatus(orderID string) (OrderStatus, error) // Placed, Cancelled
func (s *OrderService) GetOrder(orderID string) (Order, bool)
// Errors: ErrUnknownCustomer, ErrCreditLimitExceeded, ErrUnknownOrder, ErrInvalidArgument, ErrInvalidState
// Anti-pattern: NewSharedDatabase, (*SharedDatabase).OverCommitted, NewSharedDatabaseOrderService
```

## Usage

```go
customers := databaseperservice.NewCustomerService()
_ = customers.RegisterCustomer("c1", 10000)
orders := databaseperservice.NewOrderService(customers)
_, _ = orders.PlaceOrder("o1", "c1", 6000)
_, err := orders.PlaceOrder("o2", "c1", 6000) // errors.Is(err, ErrCreditLimitExceeded)
_ = orders.CancelOrder("o1")                    // credit is 10000 again
```

## Common mistakes

* Granting another service read access to "just one table": it becomes a hidden API.
* Storing the order before the credit check succeeds.
* A non-idempotent release: a retried compensation hands out extra credit.
* Calling another service inside a local database transaction and assuming both commit together.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/databaseperservice/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
