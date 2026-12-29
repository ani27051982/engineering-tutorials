// Versioned cluster membership for changes under live traffic: a node that
// joins receives writes before it serves reads, a node that leaves keeps
// serving reads until its data has moved, and every change gets a new
// version number.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"sort"
	"sync"
)

// ErrBadTransition is returned for a membership change that does not fit
// the node's current state, such as finishing a join that never started.
var ErrBadTransition = errors.New("chash: membership change not allowed in the node's current state")

// State is where a node is in its life cycle.
type State string

const (
	// StateJoining: the node is on the future ring. It receives every
	// write for the ranges it will own (so nothing is missed while data is
	// streamed to it) but serves no reads yet: it does not have the data.
	StateJoining State = "joining"
	// StateActive: a full member, on both rings.
	StateActive State = "active"
	// StateLeaving: the node is on the read ring only. It still serves
	// reads for its ranges while they are streamed to the nodes that will
	// own them, and writes go both to it and to those nodes.
	StateLeaving State = "leaving"
)

// View is one immutable version of the membership. Clients cache a View
// and route with it; servers compare the client's Version with their own to
// detect a client that routed with an old one.
//
// Two rings make live changes safe, the approach Cassandra calls "pending
// ranges": the read ring holds active and leaving nodes (who has the data
// now), the future ring holds active and joining nodes (who will have it).
// Reads use the read ring; writes go to the owners on both, so after the
// change completes the new owners have every write.
type View struct {
	Version uint64
	states  map[string]State
	read    *Ring
	future  *Ring
}

// State returns the state of node and whether it is a member.
func (v *View) State(node string) (State, bool) {
	s, ok := v.states[node]
	return s, ok
}

// Members returns every member and its state, in name order.
func (v *View) Members() []string {
	out := make([]string, 0, len(v.states))
	for n := range v.states {
		out = append(out, n)
	}
	sort.Strings(out)
	return out
}

// ReadRing returns the ring used for reads (active and leaving nodes).
func (v *View) ReadRing() *Ring { return v.read }

// FutureRing returns the ring as it will be once pending changes finish
// (active and joining nodes).
func (v *View) FutureRing() *Ring { return v.future }

// ReadOwners returns the preference list for reads: up to rf distinct
// nodes of the read ring (fewer if the cluster is smaller than rf).
func (v *View) ReadOwners(key string, rf int) ([]string, error) {
	return clampedReplicas(v.read, key, rf)
}

// WriteOwners returns the read owners followed by any future owner that is
// not one of them. During a join that is the joining node; during a leave
// it is the node that takes over. Writing to all of them is what lets a
// change finish without a gap.
func (v *View) WriteOwners(key string, rf int) ([]string, error) {
	cur, err := clampedReplicas(v.read, key, rf)
	if err != nil {
		return nil, err
	}
	next, err := clampedReplicas(v.future, key, rf)
	if err != nil {
		return cur, nil // nothing pending (or the future ring is empty)
	}
	for _, n := range next {
		if !contains(cur, n) {
			cur = append(cur, n)
		}
	}
	return cur, nil
}

// Owns reports whether node is in key's read (write=false) or write
// (write=true) owner list under this view.
func (v *View) Owns(node, key string, rf int, write bool) bool {
	var owners []string
	if write {
		owners, _ = v.WriteOwners(key, rf)
	} else {
		owners, _ = v.ReadOwners(key, rf)
	}
	return contains(owners, node)
}

func clampedReplicas(r *Ring, key string, rf int) ([]string, error) {
	n := min(rf, r.Len())
	if n < 1 {
		return nil, ErrEmptyRing
	}
	return r.Replicas(key, n)
}

func contains(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

// Membership is the source of truth for who is in the cluster (in
// production: ZooKeeper, etcd, or a gossip protocol that converges). Every
// change produces a new View with a higher Version.
//
// Membership is safe for concurrent use.
type Membership struct {
	mu     sync.Mutex
	vnodes int
	specs  map[string]Node
	states map[string]State
	view   *View
}

// NewMembership creates a cluster whose nodes are all active, at version 1.
// Nodes with a bad name or weight are skipped, as in NewRing: a member that
// is on no ring would be counted but never used.
func NewMembership(vnodes int, nodes ...Node) *Membership {
	m := &Membership{vnodes: vnodes, specs: map[string]Node{}, states: map[string]State{}}
	for _, n := range nodes {
		if n.validate() == nil {
			m.specs[n.Name] = n
			m.states[n.Name] = StateActive
		}
	}
	m.rebuild(1)
	return m
}

// Nodes is a helper that turns names into Node values with default weight.
func Nodes(names ...string) []Node {
	out := make([]Node, len(names))
	for i, n := range names {
		out[i] = Node{Name: n}
	}
	return out
}

// View returns the current version.
func (m *Membership) View() *View {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.view
}

// rebuild builds a new View. Callers hold the lock.
func (m *Membership) rebuild(version uint64) {
	read, future := NewRing(m.vnodes), NewRing(m.vnodes)
	states := make(map[string]State, len(m.states))
	for name, st := range m.states {
		states[name] = st
		if st == StateActive || st == StateLeaving {
			_ = read.AddNode(m.specs[name])
		}
		if st == StateActive || st == StateJoining {
			_ = future.AddNode(m.specs[name])
		}
	}
	m.view = &View{Version: version, states: states, read: read, future: future}
}

func (m *Membership) change(name string, from []State, to State, remove bool) (*View, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	st, ok := m.states[name]
	if !ok {
		return nil, ErrNoSuchNode
	}
	allowed := len(from) == 0
	for _, f := range from {
		allowed = allowed || st == f
	}
	if !allowed {
		return nil, ErrBadTransition
	}
	if remove {
		delete(m.states, name)
		delete(m.specs, name)
	} else {
		m.states[name] = to
	}
	m.rebuild(m.view.Version + 1)
	return m.view, nil
}

// BeginJoin adds n as joining: it starts receiving writes for its future
// ranges. Stream the existing data to it, then call FinishJoin.
func (m *Membership) BeginJoin(n Node) (*View, error) {
	if err := n.validate(); err != nil {
		return nil, err
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if _, ok := m.states[n.Name]; ok {
		return nil, ErrDuplicateNode
	}
	m.specs[n.Name] = n
	m.states[n.Name] = StateJoining
	m.rebuild(m.view.Version + 1)
	return m.view, nil
}

// FinishJoin makes a joining node active: it now serves reads.
func (m *Membership) FinishJoin(name string) (*View, error) {
	return m.change(name, []State{StateJoining}, StateActive, false)
}

// BeginLeave marks an active node as leaving (a graceful decommission):
// it keeps serving reads while its data is streamed to the next owners.
func (m *Membership) BeginLeave(name string) (*View, error) {
	return m.change(name, []State{StateActive}, StateLeaving, false)
}

// FinishLeave removes a leaving node once its data has been streamed.
func (m *Membership) FinishLeave(name string) (*View, error) {
	return m.change(name, []State{StateLeaving}, "", true)
}

// Remove takes a node out at once, whatever its state: the failure
// detector's decision after a crash. There is no hand-over, so keys whose
// only copy was on it are gone, and keys with replicas are one copy short
// until they are re-replicated.
func (m *Membership) Remove(name string) (*View, error) {
	return m.change(name, nil, "", true)
}
