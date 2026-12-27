// Package facade shows the Facade pattern: placing an order touches three
// subsystems (Inventory, Payment, Shipping), each with its own API, errors
// and clean-up rules. OrderFacade.PlaceOrder hides that choreography behind
// one call. The subsystems stay public, so callers who need finer control
// (the saga integration test, for example) can still use them directly.
//
// Every subsystem is in-memory and deterministic (ids are counters), so tests
// can assert exact values. None of them is safe for concurrent use; a real
// service would put them behind a database transaction or a mutex.
//
// Author: Animesh Kumar Dubey
package facade

import (
	"errors"
	"fmt"
	"math"
	"strings"
)

// Sentinel errors from the subsystems. The facade wraps them, so callers can
// still use errors.Is to find out which subsystem failed.
var (
	ErrUnknownSKU         = errors.New("facade: unknown sku")
	ErrInvalidQuantity    = errors.New("facade: quantity must be positive")
	ErrOutOfStock         = errors.New("facade: out of stock")
	ErrInvalidAmount      = errors.New("facade: invalid amount")
	ErrInsufficientFunds  = errors.New("facade: insufficient funds")
	ErrUnknownTransaction = errors.New("facade: unknown transaction")
	ErrAlreadyRefunded    = errors.New("facade: transaction already refunded")
	ErrInvalidAddress     = errors.New("facade: invalid shipping address")
	ErrUnknownShipment    = errors.New("facade: unknown shipment")
)

// ---------------------------------------------------------------- Inventory

type product struct {
	priceCents int
	stock      int
}

// Inventory tracks price and stock per SKU.
type Inventory struct {
	products map[string]*product
}

// NewInventory returns an empty inventory.
func NewInventory() *Inventory {
	return &Inventory{products: make(map[string]*product)}
}

// AddProduct registers sku with a price and an initial stock level.
func (inv *Inventory) AddProduct(sku string, priceCents, stock int) {
	inv.products[sku] = &product{priceCents: priceCents, stock: stock}
}

// Price returns the unit price of sku in cents.
func (inv *Inventory) Price(sku string) (int, error) {
	p, ok := inv.products[sku]
	if !ok {
		return 0, fmt.Errorf("%w: %q", ErrUnknownSKU, sku)
	}
	return p.priceCents, nil
}

// Available returns the current stock of sku (0 if unknown).
func (inv *Inventory) Available(sku string) int {
	if p, ok := inv.products[sku]; ok {
		return p.stock
	}
	return 0
}

// Reserve removes qty units from stock, or fails without changing anything.
func (inv *Inventory) Reserve(sku string, qty int) error {
	p, ok := inv.products[sku]
	switch {
	case !ok:
		return fmt.Errorf("%w: %q", ErrUnknownSKU, sku)
	case qty <= 0:
		return fmt.Errorf("%w: %d", ErrInvalidQuantity, qty)
	case p.stock < qty:
		return fmt.Errorf("%w: %q has %d, want %d", ErrOutOfStock, sku, p.stock, qty)
	}
	p.stock -= qty
	return nil
}

// Release puts qty units back; it is the compensation for Reserve.
func (inv *Inventory) Release(sku string, qty int) error {
	p, ok := inv.products[sku]
	if !ok {
		return fmt.Errorf("%w: %q", ErrUnknownSKU, sku)
	}
	if qty <= 0 {
		return fmt.Errorf("%w: %d", ErrInvalidQuantity, qty)
	}
	p.stock += qty
	return nil
}

// ------------------------------------------------------------------ Payment

type transaction struct {
	customer string
	cents    int
	refunded bool
}

// Payment is a toy payment provider holding a balance per customer.
type Payment struct {
	balances map[string]int
	txs      map[string]*transaction
	nextID   int
}

// NewPayment returns a provider with no customers.
func NewPayment() *Payment {
	return &Payment{balances: make(map[string]int), txs: make(map[string]*transaction)}
}

// Deposit adds cents to customer's balance.
func (p *Payment) Deposit(customer string, cents int) { p.balances[customer] += cents }

// Balance returns customer's balance in cents.
func (p *Payment) Balance(customer string) int { return p.balances[customer] }

// Charge takes cents from customer and returns a transaction id ("tx-1", ...).
// A negative amount is refused: it would pay the customer.
func (p *Payment) Charge(customer string, cents int) (string, error) {
	if cents < 0 {
		return "", fmt.Errorf("%w: %d is negative", ErrInvalidAmount, cents)
	}
	if p.balances[customer] < cents {
		return "", fmt.Errorf("%w: %s has %d, needs %d", ErrInsufficientFunds, customer, p.balances[customer], cents)
	}
	p.balances[customer] -= cents
	p.nextID++
	id := fmt.Sprintf("tx-%d", p.nextID)
	p.txs[id] = &transaction{customer: customer, cents: cents}
	return id, nil
}

// Refund returns the money of a transaction. Refunding twice is an error,
// because a compensation that runs twice must not pay the customer twice.
func (p *Payment) Refund(txID string) error {
	tx, ok := p.txs[txID]
	if !ok {
		return fmt.Errorf("%w: %q", ErrUnknownTransaction, txID)
	}
	if tx.refunded {
		return fmt.Errorf("%w: %q", ErrAlreadyRefunded, txID)
	}
	tx.refunded = true
	p.balances[tx.customer] += tx.cents
	return nil
}

// ----------------------------------------------------------------- Shipping

// Shipping books shipments and hands out tracking ids ("ship-1", ...).
type Shipping struct {
	active map[string]string // tracking id -> address
	nextID int
}

// NewShipping returns a carrier with no shipments.
func NewShipping() *Shipping {
	return &Shipping{active: make(map[string]string)}
}

// Ship books a shipment to address and returns its tracking id.
func (s *Shipping) Ship(address string) (string, error) {
	if strings.TrimSpace(address) == "" {
		return "", ErrInvalidAddress
	}
	s.nextID++
	id := fmt.Sprintf("ship-%d", s.nextID)
	s.active[id] = address
	return id, nil
}

// Cancel cancels a booked shipment (the compensation for Ship).
func (s *Shipping) Cancel(trackingID string) error {
	if _, ok := s.active[trackingID]; !ok {
		return fmt.Errorf("%w: %q", ErrUnknownShipment, trackingID)
	}
	delete(s.active, trackingID)
	return nil
}

// ActiveShipments returns how many shipments are booked and not cancelled.
func (s *Shipping) ActiveShipments() int { return len(s.active) }

// ------------------------------------------------------------------- Facade

// Receipt describes a successfully placed order.
type Receipt struct {
	TotalCents    int
	TransactionID string
	TrackingID    string
}

// OrderFacade offers one simple operation over the three subsystems.
type OrderFacade struct {
	Inventory *Inventory
	Payment   *Payment
	Shipping  *Shipping
}

// NewOrderFacade wires the facade to existing subsystems. Taking them as
// parameters (instead of creating them) keeps the facade testable.
func NewOrderFacade(inv *Inventory, pay *Payment, ship *Shipping) *OrderFacade {
	return &OrderFacade{Inventory: inv, Payment: pay, Shipping: ship}
}

// PlaceOrder reserves stock, charges the customer and books shipping.
//
// Invariant: it either succeeds completely or leaves every subsystem as it
// found it. When a later step fails, earlier steps are undone in reverse
// order (release stock after a failed charge; refund and release after a
// failed shipment). The returned error wraps the subsystem's sentinel.
func (f *OrderFacade) PlaceOrder(customer, sku string, qty int, address string) (Receipt, error) {
	price, err := f.Inventory.Price(sku)
	if err != nil {
		return Receipt{}, fmt.Errorf("place order: %w", err)
	}
	// Go's int wraps around silently: 4 x 2^62 cents would be 0 and sell the goods for nothing.
	if qty > 0 && price > math.MaxInt/qty {
		return Receipt{}, fmt.Errorf("place order: %w: %d x %d does not fit in an int", ErrInvalidAmount, qty, price)
	}
	if err := f.Inventory.Reserve(sku, qty); err != nil {
		return Receipt{}, fmt.Errorf("place order: %w", err)
	}
	total := price * qty
	txID, err := f.Payment.Charge(customer, total)
	if err != nil {
		// Compensation errors are joined so neither failure is lost.
		return Receipt{}, errors.Join(fmt.Errorf("place order: %w", err), f.Inventory.Release(sku, qty))
	}
	tracking, err := f.Shipping.Ship(address)
	if err != nil {
		return Receipt{}, errors.Join(fmt.Errorf("place order: %w", err),
			f.Payment.Refund(txID), f.Inventory.Release(sku, qty))
	}
	return Receipt{TotalCents: total, TransactionID: txID, TrackingID: tracking}, nil
}
