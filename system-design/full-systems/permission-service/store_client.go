// The store client of one check server: it decides which copy of the store
// answers a read at version v, and protects itself from copies that are
// slow or gone.
//
//  1. a replica of this region that has applied v, with a second request to
//     another one if the first is slow (a hedge) or fails;
//  2. if none has v yet, wait briefly for it, but only if it can make it in
//     time;
//  3. in the main region, the main store itself, which has every version.
//
// Another region does not have step 3. Reading from the main store piece by
// piece would cost it one long round trip per piece, so there the whole
// check is handed over instead (see CheckServer.Check).
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"sort"
	"sync"
	"sync/atomic"
	"time"
)

// StoreClient reads tuples for one check server. It is safe for concurrent
// use.
type StoreClient struct {
	region *Region
	clock  Clock
	wait   time.Duration // longest wait for a replica that is almost there
	Local  *Breaker      // for the replicas of the region
	Main   *Breaker      // for the main store, used in the main region only
	Hedge  *Hedge        // nil: never send a second request
	turn   atomic.Uint64
}

// NewStoreClient creates a client for region.
func NewStoreClient(region *Region, clock Clock, wait time.Duration, local, main *Breaker, hedge *Hedge) *StoreClient {
	return &StoreClient{region: region, clock: clock, wait: wait, Local: local, Main: main, Hedge: hedge}
}

// waitStep is how often a waiting read looks at the replicas again.
const waitStep = 5 * time.Millisecond

// awaitVersion returns the replicas that have v. If none has it yet but the
// region is known to be less than wait behind, it waits for them that long.
func (c *StoreClient) awaitVersion(ctx context.Context, v Version) []*Replica {
	ready := c.region.serving(v)
	if len(ready) > 0 {
		return ready
	}
	p, err := c.region.Position()
	if err != nil || c.clock.Now().Sub(p.AsOf) > c.wait {
		return nil
	}
	for spent := time.Duration(0); len(ready) == 0 && spent < c.wait; spent += waitStep {
		if c.clock.Sleep(ctx, waitStep) != nil {
			return nil
		}
		ready = c.region.serving(v)
	}
	return ready
}

// Has reports whether a replica of the region has version v, after a short
// wait if that can help.
func (c *StoreClient) Has(ctx context.Context, v Version) bool {
	return len(c.awaitVersion(ctx, v)) > 0
}

// Read answers the queries at version v or fails. It never answers from an
// older version: a copy that does not have v is not asked.
func (c *StoreClient) Read(ctx context.Context, v Version, qs []Query) (out []Result, err error) {
	err = ErrStoreDown
	if ready := c.awaitVersion(ctx, v); len(ready) > 0 {
		err = c.Local.Do(ctx, func(ctx context.Context) (err error) {
			out, err = c.readReplicas(ctx, ready, v, qs)
			return err
		})
	}
	if err != nil && c.region.Home {
		err = c.Main.Do(ctx, func(ctx context.Context) (err error) {
			out, err = c.region.main.Read(ctx, v, qs)
			return err
		})
	}
	return out, err
}

func (c *StoreClient) readReplicas(ctx context.Context, ready []*Replica, v Version, qs []Query) ([]Result, error) {
	turn := int(c.turn.Add(1))
	ask := func(i int) func(context.Context) ([]Result, error) {
		r := ready[(turn+i)%len(ready)]
		return func(ctx context.Context) ([]Result, error) { return r.Read(ctx, v, qs) }
	}
	if c.Hedge == nil || len(ready) < 2 {
		return ask(0)(ctx)
	}
	return c.Hedge.Do(ctx, ask(0), ask(1))
}

// Head returns the newest version of the main store.
func (c *StoreClient) Head(ctx context.Context) (s Snapshot, err error) {
	err = c.Main.Do(ctx, func(ctx context.Context) (err error) {
		s, err = c.region.main.Head(ctx)
		return err
	})
	return s, err
}

// Hedge sends a second request for a read when the first one takes longer
// than most reads do, and uses whichever answer comes first. The delay is a
// percentile of recent reads, so it follows the store's normal speed, and a
// budget keeps a store that is slow as a whole from getting double load.
type Hedge struct {
	Percentile float64       // of recent latencies, for the delay (95)
	First      time.Duration // the delay until there are enough samples
	Budget     float64       // second requests per first request, at most (0.1)
	clock      Clock

	mu      sync.Mutex
	samples []time.Duration // the most recent ones, a ring
	next    int
	delay   time.Duration
	reads   int
	sent    int
}

// hedgeWindow is how many recent latencies the percentile is taken from.
const hedgeWindow = 200

// NewHedge creates a hedge with the usual settings.
func NewHedge(clock Clock, first time.Duration) *Hedge {
	return &Hedge{Percentile: 95, First: first, Budget: 0.1, clock: clock}
}

// Observe records how long a read took. Every 20 reads the delay is worked
// out again.
func (h *Hedge) Observe(d time.Duration) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.reads++
	if len(h.samples) < hedgeWindow {
		h.samples = append(h.samples, d)
	} else {
		h.samples[h.next] = d
		h.next = (h.next + 1) % hedgeWindow
	}
	if h.reads%20 == 0 {
		s := append([]time.Duration(nil), h.samples...)
		sort.Slice(s, func(i, j int) bool { return s[i] < s[j] })
		h.delay = s[int(h.Percentile/100*float64(len(s)-1))]
	}
}

// Delay returns how long to wait before a second request.
func (h *Hedge) Delay() time.Duration {
	h.mu.Lock()
	defer h.mu.Unlock()
	return orDefault(h.delay, h.First)
}

// Take asks the budget for one second request.
func (h *Hedge) Take() bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	if float64(h.sent+1) > h.Budget*float64(h.reads+10) {
		return false
	}
	h.sent++
	return true
}

// Sent returns how many second requests were sent.
func (h *Hedge) Sent() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.sent
}

type hedged struct {
	out []Result
	err error
}

// Do runs first, and second too if first has not answered after Delay or
// has failed. The slower request is cancelled.
func (h *Hedge) Do(ctx context.Context, first, second func(context.Context) ([]Result, error)) ([]Result, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	start := h.clock.Now()
	answers := make(chan hedged, 2) // room for both, so the slower one never blocks
	run := func(f func(context.Context) ([]Result, error)) {
		out, err := f(ctx)
		answers <- hedged{out, err}
	}
	late := make(chan struct{})
	go run(first)
	go func() {
		if h.clock.Sleep(ctx, h.Delay()) == nil {
			close(late)
		}
	}()
	running, more := 1, true
	for {
		select {
		case <-late:
			late = nil
			if more && h.Take() {
				more = false
				running++
				go run(second)
			}
		case a := <-answers:
			running--
			switch {
			case a.err == nil:
				h.Observe(h.clock.Now().Sub(start))
				return a.out, nil
			case more: // the first failed: the second is a retry, not a hedge
				more = false
				running++
				go run(second)
			case running == 0:
				return nil, a.err
			}
		}
	}
}
