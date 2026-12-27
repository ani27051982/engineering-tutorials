// Package visitor shows the Visitor pattern with a shopping cart. The
// elements are Book, Electronics and Food; each has Accept(v), which calls
// the visitor method for its own kind (v.VisitBook(b), ...). That is double
// dispatch: the item's type picks the method, the visitor value picks the
// code.
//
// Operations are visitors: TaxVisitor, ShippingVisitor and WeightVisitor
// (the operation "added later", which needed no change to any item type).
// The cost is the other direction: a new item kind needs a new method on
// CartVisitor and on every visitor.
//
// Go alternative: a type switch over CartItem does the same dispatch without
// Accept, but the compiler does not tell you when a case is missing; with
// the interface, a visitor that lacks VisitFood does not compile.
//
// Money is int64 cents, weight int64 grams. Results match
// fixtures/regression/visitor.json.
//
// Author: Animesh Kumar Dubey
package visitor

import (
	"errors"
	"fmt"
)

// ErrInvalidItem reports an empty name, a negative price or weight, or an
// unknown kind.
var ErrInvalidItem = errors.New("visitor: invalid item")

// TaxPercent is the tax rate per kind.
var TaxPercent = map[string]int64{"book": 0, "electronics": 18, "food": 5}

// CartVisitor is one operation over the cart: one method per item kind.
// Visitors accumulate their own result, so the methods return nothing.
type CartVisitor interface {
	VisitBook(b Book)
	VisitElectronics(e Electronics)
	VisitFood(f Food)
}

// CartItem is an element of the cart.
type CartItem interface {
	Name() string
	PriceCents() int64
	WeightGrams() int64
	// Accept calls the visitor method for this item's kind.
	Accept(v CartVisitor)
}

// item holds the data shared by every kind; embedding it gives each kind
// the accessors.
type item struct {
	name        string
	priceCents  int64
	weightGrams int64
}

// Name returns the display name.
func (i item) Name() string { return i.name }

// PriceCents returns the price in cents.
func (i item) PriceCents() int64 { return i.priceCents }

// WeightGrams returns the weight in grams.
func (i item) WeightGrams() int64 { return i.weightGrams }

func newItem(name string, priceCents, weightGrams int64) (item, error) {
	if name == "" {
		return item{}, fmt.Errorf("%w: name must not be empty", ErrInvalidItem)
	}
	if priceCents < 0 || weightGrams < 0 {
		return item{}, fmt.Errorf("%w: %s: price and weight must not be negative", ErrInvalidItem, name)
	}
	return item{name, priceCents, weightGrams}, nil
}

// Book has no tax and cheap shipping.
type Book struct{ item }

// NewBook validates and returns a book.
func NewBook(name string, priceCents, weightGrams int64) (Book, error) {
	it, err := newItem(name, priceCents, weightGrams)
	return Book{it}, err
}

// Accept calls v.VisitBook.
func (b Book) Accept(v CartVisitor) { v.VisitBook(b) }

// Electronics pays full tax and ships by the started kilogram.
type Electronics struct{ item }

// NewElectronics validates and returns an electronics item.
func NewElectronics(name string, priceCents, weightGrams int64) (Electronics, error) {
	it, err := newItem(name, priceCents, weightGrams)
	return Electronics{it}, err
}

// Accept calls v.VisitElectronics.
func (e Electronics) Accept(v CartVisitor) { v.VisitElectronics(e) }

// Food pays reduced tax and ships by the started 100 g with a minimum.
type Food struct{ item }

// NewFood validates and returns a food item.
func NewFood(name string, priceCents, weightGrams int64) (Food, error) {
	it, err := newItem(name, priceCents, weightGrams)
	return Food{it}, err
}

// Accept calls v.VisitFood.
func (f Food) Accept(v CartVisitor) { v.VisitFood(f) }

// CreateItem builds an item by kind name: "book", "electronics" or "food".
// On error the item is nil, never a zero-value item hidden in the interface.
func CreateItem(kind, name string, priceCents, weightGrams int64) (CartItem, error) {
	var it CartItem
	var err error
	switch kind {
	case "book":
		it, err = NewBook(name, priceCents, weightGrams)
	case "electronics":
		it, err = NewElectronics(name, priceCents, weightGrams)
	case "food":
		it, err = NewFood(name, priceCents, weightGrams)
	default:
		err = fmt.Errorf("%w: unknown kind %q", ErrInvalidItem, kind)
	}
	if err != nil {
		return nil, err
	}
	return it, nil
}

// ShoppingCart is the object structure: it holds items and walks a visitor
// over them in insertion order. Not safe for concurrent use.
type ShoppingCart struct {
	items []CartItem
}

// Add appends an item and returns the cart for chaining.
func (c *ShoppingCart) Add(it CartItem) *ShoppingCart {
	c.items = append(c.items, it)
	return c
}

// Items returns a copy of the items, in insertion order.
func (c *ShoppingCart) Items() []CartItem { return append([]CartItem(nil), c.items...) }

// Accept lets v see every item, in insertion order.
func (c *ShoppingCart) Accept(v CartVisitor) {
	for _, it := range c.items {
		it.Accept(v)
	}
}

// percentHalfUp adds half the divisor before the integer division, which
// turns Go's truncation into "round half up" for non-negative amounts. Whole
// hundreds are handled apart, because amount*percent would overflow for the
// largest amounts.
func percentHalfUp(amount, percent int64) int64 {
	return amount/100*percent + (amount%100*percent+50)/100
}

// ceilDiv rounds a/b up; the usual (a+b-1)/b overflows for the largest a.
func ceilDiv(a, b int64) int64 {
	q := a / b
	if a%b != 0 {
		q++
	}
	return q
}

func sum(values []int64) int64 {
	var total int64
	for _, v := range values {
		total += v
	}
	return total
}

// TaxVisitor computes tax per item: book 0 %, electronics 18 %, food 5 %,
// rounded half up per item. Rounding each item (not the sum) is what a till
// does: two 10-cent food items pay 1 + 1 cents, not round(0.5 + 0.5) = 1.
// Use a pointer (&TaxVisitor{}) so the results accumulate.
type TaxVisitor struct {
	amounts []int64
}

// VisitBook records a book's tax.
func (t *TaxVisitor) VisitBook(b Book) {
	t.amounts = append(t.amounts, percentHalfUp(b.PriceCents(), TaxPercent["book"]))
}

// VisitElectronics records an electronics item's tax.
func (t *TaxVisitor) VisitElectronics(e Electronics) {
	t.amounts = append(t.amounts, percentHalfUp(e.PriceCents(), TaxPercent["electronics"]))
}

// VisitFood records a food item's tax.
func (t *TaxVisitor) VisitFood(f Food) {
	t.amounts = append(t.amounts, percentHalfUp(f.PriceCents(), TaxPercent["food"]))
}

// PerItemCents returns the tax of each visited item, in visit order.
func (t *TaxVisitor) PerItemCents() []int64 { return append([]int64{}, t.amounts...) }

// TotalCents returns the sum of the already rounded item taxes.
func (t *TaxVisitor) TotalCents() int64 { return sum(t.amounts) }

// ShippingVisitor computes shipping per item: book 199 up to 500 g, else
// 399; electronics 499 plus 100 per started kilogram; food 25 per started
// 100 g, at least 150.
type ShippingVisitor struct {
	amounts []int64
}

// VisitBook records a book's shipping.
func (s *ShippingVisitor) VisitBook(b Book) {
	fee := int64(399)
	if b.WeightGrams() <= 500 {
		fee = 199
	}
	s.amounts = append(s.amounts, fee)
}

// VisitElectronics records an electronics item's shipping.
func (s *ShippingVisitor) VisitElectronics(e Electronics) {
	s.amounts = append(s.amounts, 499+100*ceilDiv(e.WeightGrams(), 1000))
}

// VisitFood records a food item's shipping.
func (s *ShippingVisitor) VisitFood(f Food) {
	s.amounts = append(s.amounts, max(150, 25*ceilDiv(f.WeightGrams(), 100)))
}

// PerItemCents returns the shipping of each visited item, in visit order.
func (s *ShippingVisitor) PerItemCents() []int64 { return append([]int64{}, s.amounts...) }

// TotalCents returns the sum of the item shipping costs.
func (s *ShippingVisitor) TotalCents() int64 { return sum(s.amounts) }

// WeightVisitor totals the weight: an operation added without touching any
// item type.
type WeightVisitor struct {
	grams int64
}

// VisitBook adds a book's weight.
func (w *WeightVisitor) VisitBook(b Book) { w.grams += b.WeightGrams() }

// VisitElectronics adds an electronics item's weight.
func (w *WeightVisitor) VisitElectronics(e Electronics) { w.grams += e.WeightGrams() }

// VisitFood adds a food item's weight.
func (w *WeightVisitor) VisitFood(f Food) { w.grams += f.WeightGrams() }

// TotalGrams returns the weight of everything visited.
func (w *WeightVisitor) TotalGrams() int64 { return w.grams }
