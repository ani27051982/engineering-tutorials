// Package sim runs the lesson's system for the examples and tests: World is
// the real code on a virtual clock and network, chaos.go the property test,
// queue.go and size.go the models of examples 2 and 3, fleet.go the releases
// and the load simulation, and httprun.go a short run over real ports.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/shopper"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

// check stops the program. The simulations have no input that could fail, so
// an error is a bug in them.
func check(err error) {
	if err != nil {
		panic(err)
	}
}

// World is a whole platform on virtual time, with a ledger that watches it.
type World struct {
	*cells.Platform
	Clock   *vclock.Clock
	Net     *vnet.Net
	Ledger  *ledger.Ledger
	Ctx     context.Context
	Routers []*cells.Router
	doors   []string
	stop    context.CancelFunc
}

// NewWorld starts a platform whose network needs latency in each direction.
// Request ids count up, so that everything it prints is always the same.
func NewWorld(cfg cells.Config, latency time.Duration) *World {
	clock := vclock.New()
	w := &World{Clock: clock, Net: vnet.New(clock, latency), Ledger: ledger.New()}
	w.Ctx, w.stop = context.WithCancel(context.Background())
	ids := 0
	cfg.Clock, cfg.Network = clock, w.Net
	cfg.NewID = func() string { ids++; return fmt.Sprintf("request-%d", ids) }
	p, err := cells.NewPlatform(cfg)
	check(err)
	w.Platform = p
	for _, name := range p.CellNames() {
		w.Ledger.Watch(name, p.Cell(name).DB)
	}
	return w
}

// Door starts a router and returns its address.
func (w *World) Door(name string) (r *cells.Router, url string) {
	r = w.NewRouter(name)
	url, _, err := w.Net.Listen("", w.Handler(r))
	check(err)
	w.Routers, w.doors = append(w.Routers, r), append(w.doors, url)
	return r, url
}

// Do runs f as a task and lets the world go on until it has ended.
func (w *World) Do(f func()) {
	done := false
	w.Clock.Go(func() { f(); done = true })
	for !done {
		w.Clock.RunFor(time.Millisecond)
	}
}

// SignUp places customers of the given size, each in the cell with the most
// room.
func (w *World) SignUp(size float64, customers ...string) {
	w.Do(func() {
		for _, c := range customers {
			_, err := w.Placer.Add(w.Ctx, c, size)
			check(err)
		}
	})
}

// Shopper returns a client of customer that uses the given door.
func (w *World) Shopper(customer, door string) *shopper.Shopper {
	return &shopper.Shopper{Customer: customer, Login: w.Logins.Issue(customer, 1000*time.Hour), Base: func() string { return door },
		Net: w.Net, Clock: w.Clock, Ledger: w.Ledger}
}

// Owner returns the database of the cell that the map names.
func (w *World) Owner(customer string) *cells.DB {
	e, _ := w.Store.Entry(customer)
	return w.Cell(e.Cell).DB
}

// Verdict lets the workers finish, stops the world and asks the ledger.
func (w *World) Verdict() ledger.Verdict {
	w.Clock.RunFor(30 * time.Second)
	w.End()
	return w.Ledger.Check(w.Owner)
}

// End stops everything and lets the last tasks run out.
func (w *World) End() {
	w.stop()
	w.Stop()
	w.Clock.Run()
}
