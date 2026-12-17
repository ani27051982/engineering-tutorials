// Package databaseperservice shows the Database per Service pattern.
//
// Each service owns its data and hides it behind an API. The order service
// must know whether a customer can afford an order. With one shared database
// it would simply read the customers table. Here it cannot: CustomerService
// keeps its rows in an unexported map, and the only way in is its exported
// methods (ReserveCredit, ReleaseCredit, AvailableCredit).
//
// Why bother? Whoever reads a table depends on its schema and has to copy the
// rules that keep it consistent. SharedDatabaseOrderService at the bottom
// shows such a copied rule going wrong.
//
// Both services run in one process here and are not safe for concurrent use;
// in production each would be its own deployable with its own database and
// the calls would cross the network.
//
// Author: Animesh Kumar Dubey
package databaseperservice

import (
	"errors"
	"fmt"
)

// Sentinel errors; callers check them with errors.Is.
var (
	ErrUnknownCustomer     = errors.New("databaseperservice: unknown customer")
	ErrCreditLimitExceeded = errors.New("databaseperservice: credit limit exceeded")
	ErrUnknownOrder        = errors.New("databaseperservice: unknown order")
	ErrInvalidArgument     = errors.New("databaseperservice: invalid argument")
	ErrInvalidState        = errors.New("databaseperservice: invalid state")
)

// OrderStatus is the life cycle of an order.
type OrderStatus string

// Order statuses.
const (
	Placed    OrderStatus = "PLACED"    // credit is reserved
	Cancelled OrderStatus = "CANCELLED" // credit was released
)

// Order is an order as the order service stores it (a value; copies are safe).
type Order struct {
	OrderID     string
	CustomerID  string
	AmountCents int
	Status      OrderStatus
}

// customerRow is a row of the customer service's private table. It never
// leaves the package.
type customerRow struct {
	creditLimitCents int
	// order id -> reserved amount. Keyed by order so a reservation can be
	// released exactly once, whoever retries the call.
	reservations map[string]int
}

// CustomerService owns customers and their credit. Other services use only
// its exported methods.
type CustomerService struct {
	customers map[string]*customerRow // the customer service's "database"
}

// NewCustomerService returns a service with an empty private store.
func NewCustomerService() *CustomerService {
	return &CustomerService{customers: make(map[string]*customerRow)}
}

// RegisterCustomer adds a customer with a credit limit (0 is allowed). It
// fails with ErrInvalidArgument if the id is taken or the limit is negative.
func (s *CustomerService) RegisterCustomer(customerID string, creditLimitCents int) error {
	if _, ok := s.customers[customerID]; ok {
		return fmt.Errorf("%w: customer %s already exists", ErrInvalidArgument, customerID)
	}
	if creditLimitCents < 0 {
		return fmt.Errorf("%w: credit limit must not be negative", ErrInvalidArgument)
	}
	s.customers[customerID] = &customerRow{creditLimitCents: creditLimitCents, reservations: make(map[string]int)}
	return nil
}

// AvailableCredit returns the credit limit minus everything reserved.
func (s *CustomerService) AvailableCredit(customerID string) (int, error) {
	row, err := s.row(customerID)
	if err != nil {
		return 0, err
	}
	return available(row), nil
}

func available(row *customerRow) int {
	reserved := 0
	for _, amount := range row.reservations {
		reserved += amount
	}
	return row.creditLimitCents - reserved
}

// ReserveCredit reserves amountCents of the customer's credit for orderID.
// Reserving exactly the available credit is allowed. Errors:
// ErrUnknownCustomer, ErrInvalidArgument (amount <= 0 or the order already
// holds a reservation), ErrCreditLimitExceeded.
func (s *CustomerService) ReserveCredit(customerID, orderID string, amountCents int) error {
	row, err := s.row(customerID)
	if err != nil {
		return err
	}
	if amountCents <= 0 {
		return fmt.Errorf("%w: amount must be positive", ErrInvalidArgument)
	}
	if _, ok := row.reservations[orderID]; ok {
		return fmt.Errorf("%w: order %s already holds a reservation", ErrInvalidArgument, orderID)
	}
	if avail := available(row); amountCents > avail {
		return fmt.Errorf("%w: customer %s: %d requested, %d available", ErrCreditLimitExceeded, customerID, amountCents, avail)
	}
	row.reservations[orderID] = amountCents
	return nil
}

// ReleaseCredit releases the reservation held by orderID and reports whether
// there was one. It is idempotent on purpose: a caller that retries after a
// timeout must not release credit twice. Fails with ErrUnknownCustomer.
func (s *CustomerService) ReleaseCredit(customerID, orderID string) (bool, error) {
	row, err := s.row(customerID)
	if err != nil {
		return false, err
	}
	_, ok := row.reservations[orderID]
	delete(row.reservations, orderID)
	return ok, nil
}

func (s *CustomerService) row(customerID string) (*customerRow, error) {
	row, ok := s.customers[customerID]
	if !ok {
		return nil, fmt.Errorf("%w: %s", ErrUnknownCustomer, customerID)
	}
	return row, nil
}

// OrderService owns orders. It asks the customer service for credit through
// its exported API and never sees customer data.
type OrderService struct {
	customers *CustomerService
	orders    map[string]Order // the order service's own private store
}

// NewOrderService returns an order service; customers is the only way to
// reach customer data.
func NewOrderService(customers *CustomerService) *OrderService {
	return &OrderService{customers: customers, orders: make(map[string]Order)}
}

// PlaceOrder reserves credit for the order and stores it as Placed. It
// fails with ErrInvalidArgument (amount <= 0 or order id already used) or
// with the customer service's error; on failure nothing is stored.
func (s *OrderService) PlaceOrder(orderID, customerID string, amountCents int) (Order, error) {
	if amountCents <= 0 {
		return Order{}, fmt.Errorf("%w: amount must be positive", ErrInvalidArgument)
	}
	if _, ok := s.orders[orderID]; ok {
		return Order{}, fmt.Errorf("%w: order %s already exists", ErrInvalidArgument, orderID)
	}
	// The credit rule lives in the customer service; we only ask. If this
	// fails, nothing has been written on our side.
	if err := s.customers.ReserveCredit(customerID, orderID, amountCents); err != nil {
		return Order{}, err
	}
	order := Order{OrderID: orderID, CustomerID: customerID, AmountCents: amountCents, Status: Placed}
	s.orders[orderID] = order
	return order, nil
}

// CancelOrder releases the order's credit and marks it Cancelled. It fails
// with ErrUnknownOrder, or ErrInvalidState if the order is not Placed.
func (s *OrderService) CancelOrder(orderID string) error {
	order, ok := s.orders[orderID]
	if !ok {
		return fmt.Errorf("%w: %s", ErrUnknownOrder, orderID)
	}
	if order.Status != Placed {
		return fmt.Errorf("%w: order %s is %s", ErrInvalidState, orderID, order.Status)
	}
	if _, err := s.customers.ReleaseCredit(order.CustomerID, orderID); err != nil {
		return err
	}
	order.Status = Cancelled
	s.orders[orderID] = order
	return nil
}

// OrderStatus returns the status of an order, or ErrUnknownOrder.
func (s *OrderService) OrderStatus(orderID string) (OrderStatus, error) {
	order, ok := s.orders[orderID]
	if !ok {
		return "", fmt.Errorf("%w: %s", ErrUnknownOrder, orderID)
	}
	return order.Status, nil
}

// GetOrder returns the order and whether it exists.
func (s *OrderService) GetOrder(orderID string) (Order, bool) {
	order, ok := s.orders[orderID]
	return order, ok
}

// ---------------------------------------------------------------------------
// Anti-pattern, kept for comparison: two services sharing one database.
// ---------------------------------------------------------------------------

// SharedCustomerRow is a customer row in the shared database, readable and
// writable by anyone.
type SharedCustomerRow struct {
	CreditLimitCents int
	ReservedCents    int
}

// SharedDatabase is one store for every service: the thing Database per
// Service avoids. Its tables are exported on purpose.
type SharedDatabase struct {
	Customers map[string]*SharedCustomerRow
	Orders    map[string]int // order id -> amount
}

// NewSharedDatabase returns empty public tables.
func NewSharedDatabase() *SharedDatabase {
	return &SharedDatabase{Customers: make(map[string]*SharedCustomerRow), Orders: make(map[string]int)}
}

// OverCommitted reports whether more credit is reserved than the limit
// allows (a broken invariant).
func (db *SharedDatabase) OverCommitted(customerID string) bool {
	row := db.Customers[customerID]
	return row.ReservedCents > row.CreditLimitCents
}

// SharedDatabaseOrderService is an order service that reads the customer
// table directly. DO NOT COPY: it re-implements the credit rule from memory
// as "amount <= limit" and forgets reservations that already exist, so two
// orders that each fit the limit are both accepted.
type SharedDatabaseOrderService struct {
	db *SharedDatabase
}

// NewSharedDatabaseOrderService uses the shared database db.
func NewSharedDatabaseOrderService(db *SharedDatabase) *SharedDatabaseOrderService {
	return &SharedDatabaseOrderService{db: db}
}

// PlaceOrder reads and writes the customer row directly. It fails with
// ErrCreditLimitExceeded only if this single order exceeds the limit.
func (s *SharedDatabaseOrderService) PlaceOrder(orderID, customerID string, amountCents int) error {
	row := s.db.Customers[customerID]
	if amountCents > row.CreditLimitCents { // the copied, outdated rule
		return fmt.Errorf("%w: %d exceeds the limit", ErrCreditLimitExceeded, amountCents)
	}
	row.ReservedCents += amountCents // a second writer to the customer's column
	s.db.Orders[orderID] = amountCents
	return nil
}
