// Package cqrs shows Command Query Responsibility Segregation for a product
// catalogue.
//
// Writes and reads have different needs. The write side must enforce rules
// ("price must be positive", "stock cannot go below zero"); the read side
// wants a list that is cheap to show ("all kitchen products with price and an
// in-stock flag"). So there are two models:
//
//   - CatalogWriteModel validates commands against its own state and records
//     what happened as events in an append-only log.
//   - ProductListView is a denormalised read model. It is changed only by
//     CatalogProjector, which applies the events it has not seen yet.
//
// The read side is eventually consistent: after a command the view shows the
// old data until Project runs. The step is explicit so tests can observe the
// stale read; in production a background worker runs it continuously.
// Nothing here is safe for concurrent use.
//
// Author: Animesh Kumar Dubey
package cqrs

import (
	"errors"
	"fmt"
	"sort"
)

// ErrCommandRejected means the write model refused a command; no event was
// recorded.
var ErrCommandRejected = errors.New("cqrs: command rejected")

// CatalogEvent is an event recorded by the write model: ProductCreated,
// PriceChanged or StockAdjusted.
type CatalogEvent interface {
	// EventPosition is the 1-based position in the write model's log.
	EventPosition() int
	catalogEvent() // seals the interface to this package's events
}

// ProductCreated: a product was added (stock starts at 0).
type ProductCreated struct {
	Position   int
	SKU        string
	Name       string
	Category   string
	PriceCents int
}

// PriceChanged: a product's price was set.
type PriceChanged struct {
	Position   int
	SKU        string
	PriceCents int
}

// StockAdjusted: stock changed by Delta; Quantity is the level afterwards.
type StockAdjusted struct {
	Position int
	SKU      string
	Delta    int
	Quantity int
}

// EventPosition implements CatalogEvent.
func (e ProductCreated) EventPosition() int { return e.Position }

// EventPosition implements CatalogEvent.
func (e PriceChanged) EventPosition() int { return e.Position }

// EventPosition implements CatalogEvent.
func (e StockAdjusted) EventPosition() int { return e.Position }

func (ProductCreated) catalogEvent() {}
func (PriceChanged) catalogEvent()   {}
func (StockAdjusted) catalogEvent()  {}

// product is write-side state: only what validation needs.
type product struct {
	priceCents int
	stock      int
}

// CatalogWriteModel validates commands and appends the resulting events.
type CatalogWriteModel struct {
	products map[string]*product
	events   []CatalogEvent // position n is index n-1
}

// NewCatalogWriteModel returns a write model with no products.
func NewCatalogWriteModel() *CatalogWriteModel {
	return &CatalogWriteModel{products: make(map[string]*product)}
}

func rejected(format string, args ...any) error {
	return fmt.Errorf("%w: %s", ErrCommandRejected, fmt.Sprintf(format, args...))
}

// CreateProduct adds a product with stock 0. It is rejected for an empty
// sku, name or category, a price <= 0 or a known sku.
func (w *CatalogWriteModel) CreateProduct(sku, name, category string, priceCents int) error {
	if sku == "" || name == "" || category == "" {
		return rejected("sku, name and category are required")
	}
	if priceCents <= 0 {
		return rejected("price must be positive")
	}
	if _, ok := w.products[sku]; ok {
		return rejected("product %s already exists", sku)
	}
	w.products[sku] = &product{priceCents: priceCents}
	w.events = append(w.events, ProductCreated{w.nextPosition(), sku, name, category, priceCents})
	return nil
}

// ChangePrice sets a new price (the same price is accepted and recorded). It
// is rejected for an unknown sku or a price <= 0.
func (w *CatalogWriteModel) ChangePrice(sku string, priceCents int) error {
	p, ok := w.products[sku]
	if !ok {
		return rejected("unknown product %s", sku)
	}
	if priceCents <= 0 {
		return rejected("price must be positive")
	}
	p.priceCents = priceCents
	w.events = append(w.events, PriceChanged{w.nextPosition(), sku, priceCents})
	return nil
}

// AdjustStock adds (positive) or removes (negative) stock. It is rejected
// for an unknown sku, a zero delta or stock going below 0.
func (w *CatalogWriteModel) AdjustStock(sku string, delta int) error {
	p, ok := w.products[sku]
	if !ok {
		return rejected("unknown product %s", sku)
	}
	if delta == 0 {
		return rejected("delta must not be 0")
	}
	if p.stock+delta < 0 {
		return rejected("only %d of %s in stock", p.stock, sku)
	}
	p.stock += delta
	w.events = append(w.events, StockAdjusted{w.nextPosition(), sku, delta, p.stock})
	return nil
}

// EventsAfter returns the events with a position greater than position,
// oldest first (a copy).
func (w *CatalogWriteModel) EventsAfter(position int) []CatalogEvent {
	position = max(position, 0)
	if position >= len(w.events) {
		return nil
	}
	return append([]CatalogEvent(nil), w.events[position:]...)
}

// LastPosition is the position of the newest event (0 when there is none).
func (w *CatalogWriteModel) LastPosition() int { return len(w.events) }

func (w *CatalogWriteModel) nextPosition() int { return len(w.events) + 1 }

// ProductRow is one line of the product list, ready to display.
type ProductRow struct {
	SKU        string
	Name       string
	PriceCents int
	InStock    bool
}

// ProductListView is the read model: rows grouped by category, updated only
// by events.
type ProductListView struct {
	byCategory map[string]map[string]ProductRow // category -> sku -> row: shaped for the query
	categoryOf map[string]string
	checkpoint int
}

// NewProductListView returns an empty view that has applied no event.
func NewProductListView() *ProductListView {
	return &ProductListView{byCategory: make(map[string]map[string]ProductRow), categoryOf: make(map[string]string)}
}

// Apply folds one event into the view and moves the checkpoint to its position.
func (v *ProductListView) Apply(event CatalogEvent) {
	switch e := event.(type) {
	case ProductCreated:
		v.categoryOf[e.SKU] = e.Category
		if v.byCategory[e.Category] == nil {
			v.byCategory[e.Category] = make(map[string]ProductRow)
		}
		v.byCategory[e.Category][e.SKU] = ProductRow{SKU: e.SKU, Name: e.Name, PriceCents: e.PriceCents}
	case PriceChanged:
		rows := v.byCategory[v.categoryOf[e.SKU]]
		row := rows[e.SKU]
		row.PriceCents = e.PriceCents
		rows[e.SKU] = row
	case StockAdjusted:
		// The event carries the resulting level, so the view needs no stock arithmetic.
		rows := v.byCategory[v.categoryOf[e.SKU]]
		row := rows[e.SKU]
		row.InStock = e.Quantity > 0
		rows[e.SKU] = row
	}
	v.checkpoint = event.EventPosition()
}

// ListCategory returns the rows of category sorted by sku; empty for an
// unknown category.
func (v *ProductListView) ListCategory(category string) []ProductRow {
	rows := v.byCategory[category]
	skus := make([]string, 0, len(rows))
	for sku := range rows {
		skus = append(skus, sku)
	}
	sort.Strings(skus)
	out := make([]ProductRow, 0, len(skus))
	for _, sku := range skus {
		out = append(out, rows[sku])
	}
	return out
}

// Categories returns every category with at least one product, sorted.
func (v *ProductListView) Categories() []string {
	out := []string{}
	for c, rows := range v.byCategory {
		if len(rows) > 0 {
			out = append(out, c)
		}
	}
	sort.Strings(out)
	return out
}

// Checkpoint is the position of the last applied event.
func (v *ProductListView) Checkpoint() int { return v.checkpoint }

// CatalogProjector copies new events from the write model's log into the
// read model.
type CatalogProjector struct {
	writeModel *CatalogWriteModel
	view       *ProductListView
}

// NewCatalogProjector projects from writeModel into view.
func NewCatalogProjector(writeModel *CatalogWriteModel, view *ProductListView) *CatalogProjector {
	return &CatalogProjector{writeModel: writeModel, view: view}
}

// Project applies every event after the view's checkpoint and returns how
// many. Reading from the checkpoint, not from the start, is what makes a
// second call apply nothing.
func (p *CatalogProjector) Project() int {
	events := p.writeModel.EventsAfter(p.view.Checkpoint())
	for _, e := range events {
		p.view.Apply(e)
	}
	return len(events)
}

// Lag is how many events the view has not seen yet.
func (p *CatalogProjector) Lag() int {
	return p.writeModel.LastPosition() - p.view.Checkpoint()
}
