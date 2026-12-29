// Hierarchical quotas (global, tenant, user, endpoint) and the global
// levels a gateway node can put on top of them: a static split of the
// fleet-wide limit, or weighted max-min fair sharing between tenants.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"math"
	"sort"
	"sync"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// Quotas are the per-key policies. Endpoint policies are per tenant and
// endpoint ("acme may call /search 50 times a second in total").
type Quotas struct {
	Tenant    ratelimit.GCRAPolicy
	User      ratelimit.GCRAPolicy
	Endpoints map[string]ratelimit.GCRAPolicy // missing endpoint: no endpoint limit
}

// Keys returns the store keys for one request. They all carry the hash tag
// {tenant}, so in a Redis Cluster they live in one slot and one atomic
// script can check them together.
func Keys(tenant, user, endpoint string) (tenantKey, userKey, endpointKey string) {
	tag := "rl:{" + tenant + "}"
	return tag + ":tenant", tag + ":user:" + user, tag + ":ep:" + endpoint
}

// GlobalLevel is the coarse, fleet-wide level. Reserve takes one request's
// worth of capacity before the store call, and done(false) gives it back when
// a lower level refuses, so a refused request spends no global capacity.
//
// The two obvious alternatives are both wrong. Looking first and counting
// after the store call lets every request that is waiting for the store pass
// the same look, however little is left. Counting first and never giving
// back lets a tenant that is over its own limit drain the global one.
type GlobalLevel interface {
	// Reserve answers for one request. If it is allowed, call done exactly
	// once with the final answer; if it is refused, done is nil.
	Reserve(tenant string, now time.Time) (d ratelimit.Decision, done func(passed bool))
}

// SplitGlobal enforces this node's share (1/nodes) of a fleet-wide limit
// locally: no store call, and it sheds load before the store sees it.
type SplitGlobal struct {
	policy  ratelimit.GCRAPolicy
	mu      sync.Mutex
	tat     time.Time // requests that passed
	pending int       // reserved, no final answer yet
}

// NewSplitGlobal splits a global policy over nodes.
func NewSplitGlobal(p ratelimit.GCRAPolicy, nodes int) *SplitGlobal {
	return &SplitGlobal{policy: ratelimit.GCRAPolicy{
		Period: p.Period * time.Duration(nodes), Burst: max(1, (p.Burst+nodes-1)/nodes),
	}}
}

// Reserve implements GlobalLevel. Requests on their way are counted next to
// the TAT, not in it: a charge that has partly been refilled in the meantime
// cannot be taken out of a TAT again without giving back too much.
func (g *SplitGlobal) Reserve(_ string, now time.Time) (ratelimit.Decision, func(bool)) {
	g.mu.Lock()
	defer g.mu.Unlock()
	_, d := g.policy.Step(g.tat, now, g.pending+1) // as if all of them passed
	if !d.Allowed {
		return d, nil
	}
	g.pending++
	return d, func(passed bool) {
		g.mu.Lock()
		defer g.mu.Unlock()
		g.pending--
		if passed {
			if g.tat.Before(now) {
				g.tat = now
			}
			g.tat = g.tat.Add(g.policy.Period)
		}
	}
}

// Hierarchy checks, for every request, global -> tenant -> user -> endpoint.
// The three per-key levels are one atomic GCRA script in the store (all or
// nothing), the global level is local to the node.
type Hierarchy struct {
	G      *Guard
	Q      Quotas
	Global GlobalLevel // nil: no global level
}

// Level names, as reported by Decide and used in metrics labels.
const (
	LevelGlobal   = "global"
	LevelTenant   = "tenant"
	LevelUser     = "user"
	LevelEndpoint = "endpoint"
	LevelNone     = ""
)

// Decide returns the result and, when rejected, the level that said no.
func (h *Hierarchy) Decide(tenant, user, endpoint string, now time.Time) (Result, string) {
	passed := false
	if h.Global != nil {
		d, done := h.Global.Reserve(tenant, now)
		if !d.Allowed {
			return Result{Decision: d, Outcome: LocalOnly}, LevelGlobal
		}
		defer func() { done(passed) }() // also if the store call panics
	}
	tk, uk, ek := Keys(tenant, user, endpoint)
	cells := []Cell{{Key: tk, Policy: h.Q.Tenant}, {Key: uk, Policy: h.Q.User}}
	levels := []string{LevelTenant, LevelUser}
	if p, ok := h.Q.Endpoints[endpoint]; ok {
		cells = append(cells, Cell{Key: ek, Policy: p})
		levels = append(levels, LevelEndpoint)
	}
	rejected := -1
	r := h.G.Do(now, tk, func(b Backend) (ratelimit.Decision, error) {
		d, idx, err := b.GCRA(cells, 1, nil)
		rejected = idx
		return d, err
	})
	level := LevelNone
	if !r.Decision.Allowed && r.Outcome == FromStore && rejected >= 0 {
		level = levels[rejected]
	}
	passed = r.Decision.Allowed
	return r, level
}

// MaxMinFair splits capacity between tenants by weighted max-min fairness
// (water filling): no tenant gets more than it asks for, and capacity a
// small tenant does not need is shared among the others in proportion to
// their weights. A missing weight counts as 1.
//
// Example: capacity 1000, demands noisy 3000 (weight 1), premium 3000
// (weight 3), steady 200 and small 50 (weight 1 each). small asks for less
// than a sixth and gets its 50; steady's fair share of the remaining 950
// is a fifth, 190, less than it asks for; the remaining 760 is split 1:3,
// noisy 190 and premium 570.
func MaxMinFair(capacity float64, demand, weight map[string]float64) map[string]float64 {
	names := make([]string, 0, len(demand))
	for n := range demand {
		names = append(names, n)
	}
	w := func(n string) float64 {
		if v, ok := weight[n]; ok && v > 0 {
			return v
		}
		return 1
	}
	// Serve tenants in order of demand per unit of weight: the ones that
	// ask for least (relative to their weight) are satisfied first.
	sort.Slice(names, func(i, j int) bool {
		a, b := demand[names[i]]/w(names[i]), demand[names[j]]/w(names[j])
		if a != b {
			return a < b
		}
		return names[i] < names[j]
	})
	totalW := 0.0
	for _, n := range names {
		totalW += w(n)
	}
	out := map[string]float64{}
	left := capacity
	for _, n := range names {
		fair := left * w(n) / totalW
		give := math.Min(demand[n], fair)
		out[n] = give
		left -= give
		totalW -= w(n)
	}
	return out
}

// FairQuota is a GlobalLevel that shares Capacity requests per Interval
// between tenants with MaxMinFair, recomputed at every interval from the
// demand (requests offered, admitted or not) seen in the previous one. A
// noisy tenant can no longer take the whole global limit: it gets what the
// others leave. Allocations follow demand with one interval of lag, so
// capacity that nobody was given (the spare part) is open to every tenant
// that needs more than its allocation, or has none yet: first come, first
// served. Without that a tenant that sent one request in one second would
// get one in the next, although nobody else wants the rest.
type FairQuota struct {
	Capacity float64
	Interval time.Duration
	Weights  map[string]float64
	// FirstComeOnly turns fairness off: the capacity per interval goes to
	// whoever asks first (a plain global limiter), for comparison.
	FirstComeOnly bool

	mu        sync.Mutex
	start     time.Time
	count     map[string]float64 // admitted from the tenant's own allocation
	demand    map[string]float64
	alloc     map[string]float64 // nil during the first interval: first come, first served
	total     float64
	spare     float64 // capacity that no allocation claims
	spareUsed float64
}

func (f *FairQuota) roll(now time.Time) {
	if f.count == nil {
		f.count, f.demand, f.start = map[string]float64{}, map[string]float64{}, now.Truncate(f.Interval)
	}
	if now.Before(f.start.Add(f.Interval)) {
		return
	}
	if !f.FirstComeOnly && now.Before(f.start.Add(2*f.Interval)) {
		f.alloc = MaxMinFair(f.Capacity, f.demand, f.Weights)
		f.spare = f.Capacity
		for _, v := range f.alloc {
			f.spare -= v
		}
	} else {
		f.alloc = nil // idle for a whole interval: start again first come, first served
	}
	f.count, f.demand, f.total, f.spareUsed = map[string]float64{}, map[string]float64{}, 0, 0
	f.start = now.Truncate(f.Interval)
}

// Reserve implements GlobalLevel.
func (f *FairQuota) Reserve(tenant string, now time.Time) (ratelimit.Decision, func(bool)) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.roll(now)
	f.demand[tenant]++
	reset := f.start.Add(f.Interval).Sub(now)
	deny := ratelimit.Decision{Limit: int(f.Capacity), RetryAfter: reset, Reset: reset}
	if f.total >= f.Capacity {
		return deny, nil
	}
	own := f.alloc == nil || f.count[tenant] < f.alloc[tenant]
	if !own && f.spareUsed+1 > f.spare+1e-6 { // 1e-6: the allocations are sums of fractions
		return deny, nil
	}
	f.total++
	if own {
		f.count[tenant]++
	} else {
		f.spareUsed++
	}
	start := f.start
	d := ratelimit.Decision{Allowed: true, Limit: int(f.Capacity), Remaining: int(f.Capacity - f.total), Reset: reset}
	return d, func(passed bool) {
		f.mu.Lock()
		defer f.mu.Unlock()
		if passed || !f.start.Equal(start) {
			return // stays counted, or the interval it was counted in is over
		}
		f.total--
		if own {
			f.count[tenant]--
		} else {
			f.spareUsed--
		}
	}
}

// Allocation returns the current allocation (nil in the first interval).
func (f *FairQuota) Allocation() map[string]float64 {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := map[string]float64{}
	for k, v := range f.alloc {
		out[k] = v
	}
	return out
}
