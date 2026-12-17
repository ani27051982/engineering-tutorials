// Package sim is the deterministic load test: it generates bursty,
// multi-tenant traffic on a virtual clock and drives the real limiter code
// (the strategies in distributed/) with it, so every number it prints is
// reproducible and is also checked by a regression test.
//
// Nothing here sleeps or reads the wall clock. Time is a FakeClock moved
// forward event by event, network latency comes from a seeded model, and
// every random choice comes from a seeded math/rand source, so the same
// seed gives the same numbers on every machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"math"
	"math/rand"
	"sort"
	"strconv"
	"time"
)

// Start is the virtual start time of every run, aligned to a second.
var Start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// Tenant describes one tenant's traffic: a steady rate with on/off bursts.
type Tenant struct {
	Name      string
	Rate      float64       // requests per second while calm
	BurstRate float64       // requests per second during a burst (0: no bursts)
	CalmMean  time.Duration // mean length of a calm period
	BurstMean time.Duration // mean length of a burst
	Users     int           // distinct users (keys) inside the tenant
}

// Workload is what to generate.
type Workload struct {
	Tenants  []Tenant
	Duration time.Duration
	Nodes    int
	// Sticky, between 0 and 1, is the chance that a request of tenant i
	// goes to node i mod Nodes instead of a uniformly random node: a
	// load balancer with connection reuse concentrates a tenant on a few
	// nodes, which is what breaks a static per-node split.
	Sticky float64
	Seed   int64
}

// Request is one generated request.
type Request struct {
	At     time.Duration // offset from Start
	Tenant int
	User   int
	Node   int
}

// poisson draws from a Poisson distribution with a small mean (Knuth).
func poisson(rng *rand.Rand, mean float64) int {
	l := math.Exp(-mean)
	k, p := 0, 1.0
	for {
		p *= rng.Float64()
		if p <= l {
			return k
		}
		k++
	}
}

// Generate returns the requests in time order. Arrivals are a Poisson
// process per tenant whose rate switches between calm and burst (a
// Markov-modulated Poisson process), drawn in 1 ms slots.
func Generate(w Workload) []Request {
	rng := rand.New(rand.NewSource(w.Seed))
	const slot = time.Millisecond
	type phase struct {
		burst bool
		until time.Duration
	}
	phases := make([]phase, len(w.Tenants))
	draw := func(mean time.Duration) time.Duration {
		v := rng.ExpFloat64() * float64(mean)
		return time.Duration(v)
	}
	for i, t := range w.Tenants {
		phases[i] = phase{until: draw(t.CalmMean)}
	}
	var out []Request
	for at := time.Duration(0); at < w.Duration; at += slot {
		for i, t := range w.Tenants {
			ph := &phases[i]
			for at >= ph.until && t.BurstRate > 0 {
				ph.burst = !ph.burst
				mean := t.CalmMean
				if ph.burst {
					mean = t.BurstMean
				}
				ph.until += draw(mean)
			}
			rate := t.Rate
			if ph.burst {
				rate = t.BurstRate
			}
			n := poisson(rng, rate*slot.Seconds())
			for k := 0; k < n; k++ {
				node := rng.Intn(w.Nodes)
				if w.Sticky > 0 && rng.Float64() < w.Sticky {
					node = i % w.Nodes
				}
				out = append(out, Request{
					At: at + time.Duration(rng.Int63n(int64(slot))), Tenant: i,
					User: rng.Intn(max(1, t.Users)), Node: node,
				})
			}
		}
	}
	sort.SliceStable(out, func(a, b int) bool { return out[a].At < out[b].At })
	return out
}

// Key is the store key of a tenant-level limit; the hash tag keeps all of
// a tenant's keys in one slot.
func Key(tenant string) string { return "rl:{" + tenant + "}:tenant" }

// StandardTenants is the multi-tenant mix used by most scenarios (limit
// 1,000 req/s per tenant): one hot tenant that bursts far over its limit,
// three medium ones that burst around it, and a tail of quiet ones. Calm
// traffic is about 4,600 req/s in total, with bursts on top.
func StandardTenants() []Tenant {
	ts := []Tenant{
		{Name: "hot", Rate: 1500, BurstRate: 9000, CalmMean: 2 * time.Second, BurstMean: time.Second, Users: 50},
		{Name: "medium-1", Rate: 600, BurstRate: 2500, CalmMean: 3 * time.Second, BurstMean: 800 * time.Millisecond, Users: 20},
		{Name: "medium-2", Rate: 600, BurstRate: 2500, CalmMean: 3 * time.Second, BurstMean: 800 * time.Millisecond, Users: 20},
		{Name: "medium-3", Rate: 400, BurstRate: 2000, CalmMean: 4 * time.Second, BurstMean: 500 * time.Millisecond, Users: 20},
	}
	for i := 0; i < 16; i++ {
		ts = append(ts, Tenant{Name: "tail-" + strconv.Itoa(i), Rate: 80, BurstRate: 600, CalmMean: 5 * time.Second,
			BurstMean: 300 * time.Millisecond, Users: 5})
	}
	return ts
}
