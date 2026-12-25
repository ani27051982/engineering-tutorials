// The control side of a cell, as signed calls: what movers, the placement
// and the release controller may ask of it. Routers have another key and
// cannot call any of this.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"fmt"
	"net/http"
	"time"
)

// step is the body of every control call about a customer.
type step struct {
	Token    Token   `json:"token"`
	Customer string  `json:"customer"`
	Epoch    uint64  `json:"epoch,omitempty"`
	To       string  `json:"to,omitempty"`   // Leave: the new cell
	From     uint64  `json:"from,omitempty"` // positions in the source's log
	End      uint64  `json:"end,omitempty"`
	After    int64   `json:"after,omitempty"` // Snapshot: last row that the mover has
	Limit    int     `json:"limit,omitempty"`
	Rows     []Order `json:"rows,omitempty"`
}

// copied is the answer of the calls that read.
type copied struct {
	Owner  Owner   `json:"owner"`
	Digest Digest  `json:"digest"`
	Rows   []Order `json:"rows,omitempty"`
	End    uint64  `json:"end"`
	More   int     `json:"more"`
}

type deployment struct {
	Version string `json:"version"`
}

type healthQuery struct {
	Since time.Time `json:"since"`
}

type nothing struct{}

func (c *Cell) controlRoutes(mux *http.ServeMux) {
	do := func(op string, f func(q step) (copied, error)) {
		mux.HandleFunc("POST /control/"+op, controlHandler(c.control, c.cfg.Name, func(_ context.Context, q step) (copied, error) { return f(q) }))
	}
	do("open", func(q step) (copied, error) { return copied{}, c.DB.OpenNew(q.Customer) })
	do("status", func(q step) (out copied, _ error) {
		out.Owner, out.Digest = c.DB.Status(q.Customer)
		return out, nil
	})
	do("snapshot", func(q step) (out copied, err error) {
		out.Rows, out.End, err = c.DB.Snapshot(q.Customer, q.After, q.Limit)
		return out, err
	})
	do("changes", func(q step) (out copied, err error) {
		out.Rows, out.End, out.More, err = c.DB.Changes(q.Customer, q.From, q.Limit)
		return out, err
	})
	do("fence", func(q step) (out copied, err error) {
		out.End, err = c.DB.Fence(q.Token, q.Customer, q.Epoch)
		return out, err
	})
	do("unfence", func(q step) (copied, error) { return copied{}, c.DB.Unfence(q.Token, q.Customer, q.Epoch) })
	do("stage", func(q step) (copied, error) { return copied{}, c.DB.Stage(q.Token, q.Customer, q.From) })
	do("import", func(q step) (copied, error) {
		return copied{}, c.DB.Import(q.Token, q.Customer, q.From, q.End, q.Rows)
	})
	do("activate", func(q step) (copied, error) { return copied{}, c.DB.Activate(q.Token, q.Customer, q.Epoch, q.End) })
	do("leave", func(q step) (copied, error) { return copied{}, c.DB.Leave(q.Token, q.Customer, q.Epoch, q.To) })
	do("drop", func(q step) (copied, error) { return copied{}, c.DB.Drop(q.Token, q.Customer) })

	mux.HandleFunc("POST /control/deploy", controlHandler(c.control, c.cfg.Name, func(_ context.Context, q deployment) (nothing, error) {
		return nothing{}, c.deploy(q.Version)
	}))
	mux.HandleFunc("POST /control/health", controlHandler(c.control, c.cfg.Name, func(_ context.Context, q healthQuery) (Health, error) {
		h := c.Health.Since(q.Since)
		h.Version = c.Version()
		return h, nil
	}))
}

func (c *Cell) deploy(version string) error {
	if !name.MatchString(version) {
		return fmt.Errorf("%w: bad version", ErrBadRequest)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.version != version {
		c.version, c.deployed, c.orders = version, c.clock.Now(), 0
	}
	return nil
}
