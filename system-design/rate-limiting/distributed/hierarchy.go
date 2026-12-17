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

// GlobalLevel is the coarse, fleet-wide level. It is checked in two steps
// so that a request refused by a lower level does not spend global
// capacity: Peek (may it pass?) before the store call, Commit after.
type GlobalLevel interface {
	Peek(tenant string, now time.Time) ratelimit.Decision
	Commit(tenant string, now time.Time)
}

// SplitGlobal enforces this node's share (1/nodes) of a fleet-wide limit
// locally: no store call, and it sheds load before the store sees it.
type SplitGlobal struct {
	policy ratelimit.GCRAPolicy
	mu     sync.Mutex
	tat    time.Time
}

// NewSplitGlobal splits a global policy over nodes.
func NewSplitGlobal(p ratelimit.GCRAPolicy, nodes int) *SplitGlobal {
	return &SplitGlobal{policy: ratelimit.GCRAPolicy{
		Period: p.Period * time.Duration(nodes), Burst: max(1, (p.Burst+nodes-1)/nodes),
	}}
}

// Peek implements GlobalLevel.
func (g *SplitGlobal) Peek(_ string, now time.Time) ratelimit.Decision {
	g.mu.Lock()
	defer g.mu.Unlock()
	_, d := g.policy.Step(g.tat, now, 1)
	return d
}

// Commit implements GlobalLevel.
func (g *SplitGlobal) Commit(_ string, now time.Time) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.tat, _ = g.policy.Step(g.tat, now, 1)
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
	if h.Global != nil {
		if d := h.Global.Peek(tenant, now); !d.Allowed {
			return Result{Decision: d, Outcome: LocalOnly}, LevelGlobal
		}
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
	if r.Decision.Allowed && h.Global != nil {
		h.Global.Commit(tenant, now)
	}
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
// others leave. Allocations follow demand with one interval of lag; a
// tenant the allocation has not seen yet may use capacity nobody else was
// given.
type FairQuota struct {
	Capacity float64
	Interval time.Duration
	Weights  map[string]float64
	// FirstComeOnly turns fairness off: the capacity per interval goes to
	// whoever asks first (a plain global limiter), for comparison.
	FirstComeOnly bool

	mu     sync.Mutex
	start  time.Time
	count  map[string]float64
	demand map[string]float64
	alloc  map[string]float64 // nil during the first interval: first come, first served
	total  float64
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
	} else {
		f.alloc = nil // idle for a whole interval: start again first come, first served
	}
	f.count, f.demand, f.total, f.start = map[string]float64{}, map[string]float64{}, 0, now.Truncate(f.Interval)
}

// Peek implements GlobalLevel.
func (f *FairQuota) Peek(tenant string, now time.Time) ratelimit.Decision {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.roll(now)
	f.demand[tenant]++
	reset := f.start.Add(f.Interval).Sub(now)
	deny := ratelimit.Decision{Limit: int(f.Capacity), RetryAfter: reset, Reset: reset}
	if f.total >= f.Capacity {
		return deny
	}
	a, known := f.alloc[tenant]
	if f.alloc != nil && known && f.count[tenant] >= a {
		return deny
	}
	if f.alloc != nil && !known {
		spare := f.Capacity
		for _, v := range f.alloc {
			spare -= v
		}
		if f.count[tenant] >= spare {
			return deny
		}
	}
	return ratelimit.Decision{Allowed: true, Limit: int(f.Capacity), Remaining: int(f.Capacity - f.total - 1), Reset: reset}
}

// Commit implements GlobalLevel.
func (f *FairQuota) Commit(tenant string, now time.Time) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.roll(now)
	f.count[tenant]++
	f.total++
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
