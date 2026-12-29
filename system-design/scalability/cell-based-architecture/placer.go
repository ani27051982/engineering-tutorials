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
	// count counts the cells. grow starts a new one and makes it known to the
	// map store, unless there are more than known by now.
	count func() int
	grow  func(known int) error
}

// growTries bounds how often a sign-up asks for one more cell. Many sign-ups
// at once may fill the new one before this one gets into it.
const growTries = 10

// Add gives a customer of the given size (requests per second) a cell and
// opens it there. After an error, call it again with the same customer: it
// goes on where it stopped.
func (p *Placer) Add(ctx context.Context, customer string, size float64) (Entry, error) {
	place := func() (Entry, error) {
		return controlCall[Entry](ctx, p.store, "place", storeCall{Customer: customer, Size: size})
	}
	known := p.count() // before the question: a cell that starts meanwhile is worth another try
	e, err := place()
	for try := 0; errors.Is(err, ErrFull) && try < growTries; try++ {
		if err := p.grow(known); err != nil {
			return Entry{}, fmt.Errorf("no new cell: %w", err)
		}
		known = p.count()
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
