// A dynamic backend pool: slow start for newly added backends, connection
// draining for removed ones, and versioned configuration updates so that a
// reordered (stale) update can never bring back a removed backend.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math"
	"sync"
	"time"
)

// PoolConfig configures NewPool.
type PoolConfig struct {
	// SlowStart is how long a newly added backend takes to ramp up to its
	// full weight. 0 disables slow start.
	SlowStart time.Duration
	// SlowStartMinPercent is the share of its weight a brand new backend
	// starts at (Envoy's min_weight_percent, default 10).
	SlowStartMinPercent float64
	// SlowStartAggression shapes the ramp: 1 is linear, above 1 ramps
	// faster at the start (Envoy's aggression). Default 1.
	SlowStartAggression float64
	// DrainTimeout is the longest a removed backend may keep its in-flight
	// requests before it is dropped anyway (default 30 s).
	DrainTimeout time.Duration
}

type memberState int

const (
	memberActive memberState = iota
	memberDraining
)

type poolMember struct {
	b             *Backend
	addedAt       time.Time // zero for initial members: no slow start
	state         memberState
	drainDeadline time.Time
}

// Drained reports a backend that left the pool.
type Drained struct {
	Backend *Backend
	// Forced is the number of requests still in flight when the drain
	// timeout cut the backend off (0 for a clean drain).
	Forced int64
}

// Pool is the set of backends a strategy chooses from, and it can change
// while traffic flows.
//
// Two lifecycle rules make changes safe:
//   - slow start: a new backend has a cold cache, cold JIT and empty
//     connection pools. Giving it a full share at once is how a scale-out
//     makes latency worse. Its effective weight ramps from
//     SlowStartMinPercent to 100% over SlowStart.
//   - draining: a removed backend gets no new requests, but its in-flight
//     requests finish. It leaves the pool when its active count reaches
//     zero or DrainTimeout passes, whichever is first.
type Pool struct {
	mu      sync.Mutex
	cfg     PoolConfig
	now     Clock
	members []*poolMember
	version uint64
}

// NewPool creates a pool. Initial backends are at full weight at once (the
// pool is starting, there is no traffic to protect them from).
func NewPool(cfg PoolConfig, now Clock, initial ...*Backend) *Pool {
	if now == nil {
		now = time.Now
	}
	if cfg.SlowStartMinPercent <= 0 {
		cfg.SlowStartMinPercent = 10
	}
	if cfg.SlowStartAggression <= 0 {
		cfg.SlowStartAggression = 1
	}
	if cfg.DrainTimeout <= 0 {
		cfg.DrainTimeout = 30 * time.Second
	}
	p := &Pool{cfg: cfg, now: now}
	for _, b := range initial {
		p.members = append(p.members, &poolMember{b: b})
	}
	return p
}

func (p *Pool) find(b *Backend) *poolMember {
	for _, m := range p.members {
		if m.b == b {
			return m
		}
	}
	return nil
}

// Add puts b in the pool, in slow start. Adding a draining backend brings
// it back to active (a deploy was rolled back), again in slow start.
func (p *Pool) Add(b *Backend) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.addLocked(b)
}

func (p *Pool) addLocked(b *Backend) {
	if m := p.find(b); m != nil {
		if m.state == memberDraining {
			m.state, m.addedAt, m.drainDeadline = memberActive, p.now(), time.Time{}
		}
		return
	}
	p.members = append(p.members, &poolMember{b: b, addedAt: p.now()})
}

// Remove starts draining b. It returns false if b is not an active member.
func (p *Pool) Remove(b *Backend) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.removeLocked(b)
}

func (p *Pool) removeLocked(b *Backend) bool {
	m := p.find(b)
	if m == nil || m.state == memberDraining {
		return false
	}
	m.state = memberDraining
	m.drainDeadline = p.now().Add(p.cfg.DrainTimeout)
	return true
}

// Backends returns every member, draining ones included, so metrics can
// still report their in-flight requests.
func (p *Pool) Backends() []*Backend {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := make([]*Backend, len(p.members))
	for i, m := range p.members {
		out[i] = m.b
	}
	return out
}

// Admits reports whether b may receive new requests: it is a member and
// not draining. It can be combined with other alive predicates.
func (p *Pool) Admits(b *Backend) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	m := p.find(b)
	return m != nil && m.state == memberActive
}

// SlowStartFactor returns the share (0..1] of its weight b gets now:
// max(min, (elapsed / window) ^ (1 / aggression)), as in Envoy.
func (p *Pool) SlowStartFactor(b *Backend) float64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	m := p.find(b)
	if m == nil || m.addedAt.IsZero() || p.cfg.SlowStart <= 0 {
		return 1
	}
	elapsed := p.now().Sub(m.addedAt)
	if elapsed >= p.cfg.SlowStart {
		return 1
	}
	f := math.Pow(float64(elapsed)/float64(p.cfg.SlowStart), 1/p.cfg.SlowStartAggression)
	return math.Max(p.cfg.SlowStartMinPercent/100, f)
}

// EffectiveWeight is Weight scaled by the slow-start factor.
func (p *Pool) EffectiveWeight(b *Backend) float64 {
	return float64(b.Weight) * p.SlowStartFactor(b)
}

// Reap removes draining backends that have no requests in flight or whose
// drain timeout has passed, and reports them.
func (p *Pool) Reap() []Drained {
	p.mu.Lock()
	defer p.mu.Unlock()
	now := p.now()
	var out []Drained
	kept := p.members[:0]
	for _, m := range p.members {
		if m.state == memberDraining {
			active := m.b.Active()
			if active == 0 {
				out = append(out, Drained{Backend: m.b})
				continue
			}
			if !now.Before(m.drainDeadline) {
				out = append(out, Drained{Backend: m.b, Forced: active})
				continue
			}
		}
		kept = append(kept, m)
	}
	p.members = kept
	return out
}

// Version returns the version of the last applied configuration.
func (p *Pool) Version() uint64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.version
}

// Apply installs a full desired membership from a control plane (service
// discovery, xDS). Updates carry a monotonically increasing version: an
// update with a version at or below the current one is ignored and Apply
// returns false. Without that check a delayed, older update that still
// lists a removed backend would silently bring it back.
//
// New backends are added in slow start, missing ones start draining.
func (p *Pool) Apply(version uint64, desired []*Backend) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if version <= p.version {
		return false
	}
	p.version = version
	want := map[*Backend]bool{}
	for _, b := range desired {
		want[b] = true
		p.addLocked(b)
	}
	for _, m := range p.members {
		if !want[m.b] {
			p.removeLocked(m.b)
		}
	}
	return true
}
