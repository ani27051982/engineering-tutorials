// Placement: where new customers go. The cell with the most room gets the
// next one, a full cell gets nobody, and when all are full a new cell is
// started. A customer keeps its cell; only a move changes it.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"time"
)

// Placer signs up customers.
type Placer struct {
	clock Clock
	store caller
	cells signer
	net   http.RoundTripper
	// grow starts a new cell and makes it known to the map store.
	grow func(ctx context.Context) error
}

// Add gives a customer of the given size (requests per second) a cell and
// opens it there. After an error, call it again with the same customer: it
// goes on where it stopped.
func (p *Placer) Add(ctx context.Context, customer string, size float64) (Entry, error) {
	place := func() (Entry, error) {
		return controlCall[Entry](ctx, p.store, "place", storeCall{Customer: customer, Size: size})
	}
	e, err := place()
	if errors.Is(err, ErrFull) {
		if err := p.grow(ctx); err != nil {
			return Entry{}, fmt.Errorf("no new cell: %w", err)
		}
		e, err = place()
	}
	if err != nil {
		return Entry{}, err
	}
	if e.Epoch > 1 {
		return e, nil // an old customer that has moved since
	}
	cells, err := controlCall[[]CellStatus](ctx, p.store, "cells", storeCall{})
	if err != nil {
		return e, err
	}
	to := caller{signer: p.cells, to: e.Cell, transport: p.net, timeout: time.Second, urls: func() []string {
		for _, c := range cells {
			if c.Name == e.Cell {
				return c.URLs
			}
		}
		return nil
	}}
	_, err = controlCall[copied](ctx, to, "open", step{Customer: customer})
	return e, err
}
