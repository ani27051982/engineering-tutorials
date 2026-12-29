// The core loop: replay generated requests through one strategy per node,
// next to an exact single-process reference, and measure the difference.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"math"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/metrics"
)

// LocalCost is the assumed (not measured) time of one in-process decision. Every
// decision pays it; a store call adds the network round trip on top.
const LocalCost = 2 * time.Microsecond

// Fleet is the shared state of one run: the virtual clock, the store and
// each node's view of it.
type Fleet struct {
	Clock  *ratelimit.FakeClock
	Store  distributed.Backend
	Guards []*distributed.Guard
	Skew   []time.Duration // per node clock offset (0 = in sync)
}

// NodeClock is a node's own clock: the virtual clock plus its skew.
type NodeClock struct {
	Base ratelimit.Clock
	Skew time.Duration
}

// Now implements ratelimit.Clock.
func (c NodeClock) Now() time.Time { return c.Base.Now().Add(c.Skew) }

// Setup describes one approach for Run.
type Setup struct {
	Name string
	// Build returns the strategy of node i.
	Build func(f *Fleet, i int) distributed.Strategy
	// Reference is the exact single-process limiter for the same policy.
	Reference func(clock ratelimit.Clock) ratelimit.Limiter
	// SyncEvery is the background tick for Syncer strategies (0: none).
	SyncEvery time.Duration
	// Bound is the most one key may get in any 1 s span under the
	// policy (limit for a window, rate + burst for a bucket); the worst
	// observed 1 s span is reported as a percentage of it.
	Bound int
	// Guard configures every node's guard (timeout, breaker, fail mode).
	Guard func(f *Fleet, i int) *distributed.Guard
	// Store builds the shared backend (nil: one Store).
	Store func(clock ratelimit.Clock) distributed.Backend
	// Skew gives node clock offsets (nil: none).
	Skew []time.Duration
	// WatchFrom and WatchTo mark a part of the run (an outage) whose allowed
	// requests are also counted on their own.
	WatchFrom, WatchTo time.Duration
}

// Outcome is what one run measured.
type Outcome struct {
	Name         string  `json:"name"`
	Requests     int     `json:"requests"`
	Allowed      int     `json:"allowed"`
	RefAllowed   int     `json:"reference_allowed"`
	AccuracyPct  float64 `json:"accuracy_pct"`    // allowed / reference * 100
	Worst1sPct   float64 `json:"worst_1s_pct"`    // worst 1 s span of one key / Bound * 100
	StoreOps     int64   `json:"store_ops"`       // commands the store ran
	StoreOpsPerS float64 `json:"store_ops_per_s"` // its load
	P50us        int64   `json:"p50_us"`          // added decision latency
	P95us        int64   `json:"p95_us"`
	P99us        int64   `json:"p99_us"`
	Degraded     int     `json:"degraded"`       // decided by the fail mode
	FailOpen     int64   `json:"fail_open"`      // admitted because the store failed
	StoreErrors  int64   `json:"store_errors"`   // failed or timed-out calls
	ShortCircuit int64   `json:"short_circuits"` // calls skipped by an open breaker

	// Only used by the outage scenario, which reports them itself.
	Timeouts     int64 `json:"-"` // store errors where the store was only slow
	WatchAllowed int   `json:"-"` // allowed between WatchFrom and WatchTo
	WatchRef     int   `json:"-"` // and what the reference allowed there
}

func round1(v float64) float64 { return math.Round(v*10) / 10 }

// Run replays reqs (generated with names for tenants) through setup.
func Run(setup Setup, tenants []Tenant, nodes int, reqs []Request, duration time.Duration, seed int64) Outcome {
	clock := ratelimit.NewFakeClock(Start)
	var store distributed.Backend
	if setup.Store != nil {
		store = setup.Store(clock)
	} else {
		store = distributed.NewStore(clock)
	}
	f := &Fleet{Clock: clock, Store: store, Skew: make([]time.Duration, nodes)}
	copy(f.Skew, setup.Skew)
	for i := 0; i < nodes; i++ {
		var g *distributed.Guard
		if setup.Guard != nil {
			g = setup.Guard(f, i)
		} else {
			g = &distributed.Guard{Backend: store, Net: distributed.NewSimNetwork(seed + int64(i)), Timeout: 50 * time.Millisecond}
		}
		f.Guards = append(f.Guards, g)
	}
	strategies := make([]distributed.Strategy, nodes)
	for i := range strategies {
		strategies[i] = setup.Build(f, i)
	}
	ref := setup.Reference(clock)

	// Background syncs, staggered so nodes do not all hit the store at once.
	nextSync := make([]time.Duration, nodes)
	for i := range nextSync {
		if setup.SyncEvery > 0 {
			nextSync[i] = setup.SyncEvery * time.Duration(i+1) / time.Duration(nodes)
		}
	}
	runSyncs := func(upTo time.Duration) {
		if setup.SyncEvery <= 0 {
			return
		}
		for {
			n, at := -1, upTo
			for i, t := range nextSync {
				if t <= at {
					n, at = i, t
				}
			}
			if n < 0 {
				return
			}
			clock.Advance(Start.Add(at).Sub(clock.Now()))
			if s, ok := strategies[n].(distributed.Syncer); ok {
				s.Sync(clock.Now().Add(f.Skew[n]))
			}
			nextSync[n] += setup.SyncEvery
		}
	}

	out := Outcome{Name: setup.Name, Requests: len(reqs)}
	lat := make([]time.Duration, 0, len(reqs))
	admitted := map[int][]time.Duration{} // tenant -> times of allowed requests
	for _, r := range reqs {
		runSyncs(r.At)
		clock.Advance(Start.Add(r.At).Sub(clock.Now()))
		key := Key(tenants[r.Tenant].Name)
		res := strategies[r.Node].Decide(key, clock.Now().Add(f.Skew[r.Node]))
		watched := r.At >= setup.WatchFrom && r.At < setup.WatchTo
		if ref.Allow(key).Allowed {
			out.RefAllowed++
			if watched {
				out.WatchRef++
			}
		}
		lat = append(lat, res.Latency+LocalCost)
		if res.Degraded {
			out.Degraded++
		}
		if res.Decision.Allowed {
			out.Allowed++
			if watched {
				out.WatchAllowed++
			}
			admitted[r.Tenant] = append(admitted[r.Tenant], r.At)
		}
	}
	runSyncs(duration)

	out.AccuracyPct = round1(100 * float64(out.Allowed) / float64(max(1, out.RefAllowed)))
	worst := 0
	for _, ts := range admitted {
		worst = max(worst, maxInSpan(ts, time.Second))
	}
	out.Worst1sPct = round1(100 * float64(worst) / float64(max(1, setup.Bound)))
	out.StoreOps = storeOps(store)
	out.StoreOpsPerS = round1(float64(out.StoreOps) / duration.Seconds())
	p50, p95, p99 := metrics.Percentiles(lat)
	out.P50us, out.P95us, out.P99us = p50.Microseconds(), p95.Microseconds(), p99.Microseconds()
	for _, g := range f.Guards {
		out.FailOpen += g.Stats.FailOpens.Load()
		out.StoreErrors += g.Stats.Errors.Load() + g.Stats.Timeouts.Load()
		out.Timeouts += g.Stats.Timeouts.Load()
		out.ShortCircuit += g.Stats.ShortCircuits.Load()
	}
	return out
}

// maxInSpan is the largest number of sorted times within any span-long
// half-open interval (two pointers).
func maxInSpan(ts []time.Duration, span time.Duration) int {
	best, j := 0, 0
	for i := range ts {
		for ts[i]-ts[j] >= span {
			j++
		}
		best = max(best, i-j+1)
	}
	return best
}

func storeOps(b distributed.Backend) int64 {
	if o, ok := b.(interface{ Ops() int64 }); ok {
		return o.Ops()
	}
	return 0
}
