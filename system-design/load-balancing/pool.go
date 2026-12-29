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
	index   map[*Backend]*poolMember // the same members, for O(1) lookups on every pick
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
	p := &Pool{cfg: cfg, now: now, index: map[*Backend]*poolMember{}}
	for _, b := range initial {
		p.insert(&poolMember{b: b})
	}
	return p
}

func (p *Pool) insert(m *poolMember) {
	if p.index[m.b] == nil {
		p.members = append(p.members, m)
		p.index[m.b] = m
	}
}

// Add puts b in the pool, in slow start. Adding a draining backend brings
// it back to active (a deploy was rolled back), again in slow start.
func (p *Pool) Add(b *Backend) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.addLocked(b)
}

func (p *Pool) addLocked(b *Backend) {
	if m := p.index[b]; m != nil {
		if m.state == memberDraining {
			m.state, m.addedAt, m.drainDeadline = memberActive, p.now(), time.Time{}
		}
		return
	}
	p.insert(&poolMember{b: b, addedAt: p.now()})
}

// Remove starts draining b. It returns false if b is not an active member.
func (p *Pool) Remove(b *Backend) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.removeLocked(b)
}

func (p *Pool) removeLocked(b *Backend) bool {
	m := p.index[b]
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
	m := p.index[b]
	return m != nil && m.state == memberActive
}

// size is the number of members, draining ones included.
func (p *Pool) size() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return len(p.members)
}

// memberAt returns member i and its effective weight. ok is false when it is
// draining, or gone because the pool shrank since the caller asked for size.
func (p *Pool) memberAt(i int) (b *Backend, weight float64, ok bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if i >= len(p.members) || p.members[i].state != memberActive {
		return nil, 0, false
	}
	m := p.members[i]
	return m.b, float64(m.b.Weight) * p.slowStart(m), true
}

// SlowStartFactor returns the share (0..1] of its weight b gets now:
// max(min, (elapsed / window) ^ (1 / aggression)), as in Envoy.
func (p *Pool) SlowStartFactor(b *Backend) float64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.slowStart(p.index[b])
}

// slowStart is SlowStartFactor for a member. Caller holds the lock.
func (p *Pool) slowStart(m *poolMember) float64 {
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
// drain timeout has passed, and reports them. Behind a Proxy, pass each of
// them to Proxy.RemoveBackend, or the proxy keeps them for ever.
func (p *Pool) Reap() []Drained {
	p.mu.Lock()
	defer p.mu.Unlock()
	now := p.now()
	var out []Drained
	kept := p.members[:0]
	for _, m := range p.members {
		if m.state == memberDraining {
			active := m.b.Active()
			if active == 0 || !now.Before(m.drainDeadline) {
				out = append(out, Drained{Backend: m.b, Forced: active})
				delete(p.index, m.b)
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
// New backends are added in slow start, missing ones start draining. A
// backend is recognised by its pointer, not by its name: a client that
// decodes updates must keep the *Backend it made for each address and pass
// the same one again. A fresh value for an address already in the pool is a
// new backend, so the old one drains and the new one starts cold.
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
