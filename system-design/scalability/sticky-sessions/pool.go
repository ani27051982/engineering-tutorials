// The backend pool: members, their health, requests in flight, and the
// drain state machine used for deploys.
//
//	up --Drain--> draining --(no active sessions, or max drain time)--> drained
//	up <--MarkUp-- down <--MarkDown (failed health check or refused connection)
//
// A draining node that goes down and comes back is still draining: MarkUp
// does not end a drain, and its deadline holds while it is down.
//
// A draining node takes no new sessions but keeps serving the sessions it
// has. The drain ends when its last session goes idle (it is "empty") or at
// the max drain time (the "deadline"): then it leaves the members, its
// remaining sessions are routed elsewhere and pull their state from it,
// and its long-lived connections are closed so clients reconnect.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"fmt"
	"sort"
	"sync"
	"time"
)

// State of a node.
type State string

const (
	StateUp       State = "up"
	StateDown     State = "down"
	StateDraining State = "draining"
	StateDrained  State = "drained"
)

// AllStates lists the states in metric order.
var AllStates = []State{StateUp, StateDown, StateDraining, StateDrained}

type member struct {
	id, url       string
	state         State
	inflight      int
	drainStart    time.Time
	drainDeadline time.Time // zero: not draining
	run           uint64    // goes up whenever the node may have lost its memory
	instance      string    // what the node calls its current process
}

// DrainEvent reports a finished drain.
type DrainEvent struct {
	Node      string        `json:"node"`
	Reason    string        `json:"reason"` // "empty" or "deadline"
	After     time.Duration `json:"-"`
	AfterS    float64       `json:"after_s"`
	Remaining int           `json:"sessions_remaining"` // active sessions when it ended
}

// Pool is the set of backends. It implements View. Safe for concurrent use.
type Pool struct {
	mu     sync.Mutex
	clock  Clock
	order  []string
	byID   map[string]*member
	Sticks *StickTable
}

// NewPool returns an empty pool. sticks may be nil (then Has is always
// false and drains end only at their deadline).
func NewPool(clock Clock, sticks *StickTable) *Pool {
	return &Pool{clock: clockOrReal(clock), byID: map[string]*member{}, Sticks: sticks}
}

// Add adds a node (up), or brings a drained node back.
func (p *Pool) Add(id, url string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		m.url, m.state, m.drainDeadline = url, StateUp, time.Time{}
		m.run++
		return
	}
	p.byID[id] = &member{id: id, url: url, state: StateUp}
	p.order = append(p.order, id)
}

// URL returns a node's base URL.
func (p *Pool) URL(id string) string {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		return m.url
	}
	return ""
}

// Nodes returns the members (not drained) in join order.
func (p *Pool) Nodes() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := make([]string, 0, len(p.order))
	for _, id := range p.order {
		if p.byID[id].state != StateDrained {
			out = append(out, id)
		}
	}
	return out
}

// All returns every node ever added, drained ones included.
func (p *Pool) All() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]string(nil), p.order...)
}

// StateOf returns a node's state ("" if unknown).
func (p *Pool) StateOf(id string) State {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		return m.state
	}
	return ""
}

// Up reports whether a node may receive traffic (up or draining).
func (p *Pool) Up(id string) bool {
	s := p.StateOf(id)
	return s == StateUp || s == StateDraining
}

// Draining reports whether a node refuses new sessions.
func (p *Pool) Draining(id string) bool { return p.StateOf(id) == StateDraining }

// Run counts the times a node came back (after it was down, re-added, or
// seen as a new process). What it held in memory before may be gone, so the
// copies it confirmed under an earlier run count for nothing.
func (p *Pool) Run(id string) uint64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		return m.run
	}
	return 0
}

// SawInstance notes the process a node says it is. A crash and restart
// between two health checks shows only here.
func (p *Pool) SawInstance(id, instance string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	m, ok := p.byID[id]
	if !ok || instance == "" || m.instance == instance {
		return
	}
	if m.instance != "" {
		m.run++
	}
	m.instance = instance
}

// Load returns the requests in flight on a node.
func (p *Pool) Load(id string) int {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		return m.inflight
	}
	return 0
}

// Has reports whether the stick table has an active session key on node.
func (p *Pool) Has(key, node string) bool {
	if p.Sticks == nil || key == "" {
		return false
	}
	n, ok := p.Sticks.Node(key, p.clock.Now())
	return ok && n == node
}

// Acquire counts a request in flight on a node; Release undoes it.
func (p *Pool) Acquire(id string) { p.addInflight(id, 1) }

// Release ends a request in flight on a node.
func (p *Pool) Release(id string) { p.addInflight(id, -1) }

func (p *Pool) addInflight(id string, d int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if m, ok := p.byID[id]; ok {
		m.inflight += d
	}
}

// MarkDown takes a node out of rotation. It returns false if it was
// already down (or drained), so callers count each failure once.
func (p *Pool) MarkDown(id string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	m, ok := p.byID[id]
	if !ok || m.state == StateDown || m.state == StateDrained {
		return false
	}
	m.state = StateDown
	return true
}

// MarkUp puts a down node back (a drained node stays drained, and one that
// was draining goes on draining).
func (p *Pool) MarkUp(id string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	m, ok := p.byID[id]
	if !ok || m.state != StateDown {
		return false
	}
	m.state = StateUp
	if !m.drainDeadline.IsZero() {
		m.state = StateDraining
	}
	m.run++
	return true
}

// Drain starts draining a node: no new sessions, and at most maxDrain
// before it leaves the pool.
func (p *Pool) Drain(id string, maxDrain time.Duration) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	m, ok := p.byID[id]
	if !ok {
		return fmt.Errorf("unknown node %q", id)
	}
	if m.state != StateUp {
		return fmt.Errorf("node %s is %s, only an up node can drain", id, m.state)
	}
	now := p.clock.Now()
	m.state, m.drainStart, m.drainDeadline = StateDraining, now, now.Add(maxDrain)
	return nil
}

// Tick finishes drains whose node has no active session left, or whose
// deadline passed (also of a node that went down while it drained). Call it
// periodically (the proxy's health loop does).
func (p *Pool) Tick() []DrainEvent {
	now := p.clock.Now()
	var active map[string]int
	if p.Sticks != nil {
		active = p.Sticks.Active(now)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	var out []DrainEvent
	for _, id := range p.order {
		m := p.byID[id]
		if m.drainDeadline.IsZero() || (m.state != StateDraining && m.state != StateDown) {
			continue
		}
		reason := ""
		switch {
		case m.state == StateDraining && p.Sticks != nil && active[id] == 0 && m.inflight == 0:
			reason = "empty"
		case !now.Before(m.drainDeadline):
			reason = "deadline"
		}
		if reason == "" {
			continue
		}
		m.state, m.drainDeadline = StateDrained, time.Time{}
		after := now.Sub(m.drainStart)
		out = append(out, DrainEvent{Node: id, Reason: reason, After: after, AfterS: Round(after.Seconds(), 3), Remaining: active[id]})
	}
	return out
}

// NodeInfo is a snapshot of one node.
type NodeInfo struct {
	ID             string `json:"id"`
	URL            string `json:"url"`
	State          State  `json:"state"`
	Inflight       int    `json:"inflight"`
	ActiveSessions int    `json:"active_sessions"`
}

// Snapshot returns every node, drained ones included, in join order.
func (p *Pool) Snapshot() []NodeInfo {
	var active map[string]int
	if p.Sticks != nil {
		active = p.Sticks.Active(p.clock.Now())
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	out := make([]NodeInfo, 0, len(p.order))
	for _, id := range p.order {
		m := p.byID[id]
		out = append(out, NodeInfo{ID: id, URL: m.url, State: m.state, Inflight: m.inflight, ActiveSessions: active[id]})
	}
	return out
}

// sortedKeys returns the keys of a map in order.
func sortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
