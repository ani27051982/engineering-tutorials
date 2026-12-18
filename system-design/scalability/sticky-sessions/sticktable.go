// The stick table: which backend each session was last sent to, and when.
//
// The proxy needs it for three things no hash can tell it: which sessions
// are still active on a node (to know when a drain is finished), whether a
// session that hashes to a draining node already lives there, and where a
// session lived before it moved (so the new backend can pull its state).
// HAProxy's stick tables keep the same kind of record.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"container/list"
	"sync"
	"time"
)

// StickTable maps session keys to nodes with an idle timeout and a size
// cap. Entries are kept in least-recently-seen order, so expiry and
// eviction are O(1) per entry. Safe for concurrent use.
type StickTable struct {
	mu      sync.Mutex
	idle    time.Duration
	max     int
	order   *list.List // of *stick, least recently seen first
	byKey   map[string]*list.Element
	perNode map[string]int
	evicted uint64
}

type stick struct {
	key, node, secondary string
	seen                 time.Time
}

// Stick is where a session lives: its owner and the node holding its
// replica, so a new owner can pull the replica when the owner is gone.
type Stick struct {
	Node      string `json:"node"`
	Secondary string `json:"secondary,omitempty"`
}

// NewStickTable returns a table whose entries expire after idle and which
// keeps at most max entries (the least recently seen are evicted first).
func NewStickTable(idle time.Duration, max int) *StickTable {
	if max <= 0 {
		max = 1_000_000
	}
	return &StickTable{idle: idle, max: max, order: list.New(), byKey: map[string]*list.Element{}, perNode: map[string]int{}}
}

func (t *StickTable) expireLocked(now time.Time) {
	for e := t.order.Front(); e != nil; e = t.order.Front() {
		s := e.Value.(*stick)
		if now.Sub(s.seen) < t.idle {
			return
		}
		t.removeLocked(e)
	}
}

func (t *StickTable) removeLocked(e *list.Element) {
	s := e.Value.(*stick)
	t.order.Remove(e)
	delete(t.byKey, s.key)
	t.perNode[s.node]--
	if t.perNode[s.node] == 0 {
		delete(t.perNode, s.node)
	}
}

// Touch records that key's state lives on node (replicated to secondary)
// at now. It returns where the key lived before (zero for a new or expired
// key).
func (t *StickTable) Touch(key, node, secondary string, now time.Time) (previous Stick) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.expireLocked(now)
	if e, ok := t.byKey[key]; ok {
		s := e.Value.(*stick)
		previous = Stick{Node: s.node, Secondary: s.secondary}
		s.secondary = secondary
		if s.node != node {
			t.perNode[s.node]--
			if t.perNode[s.node] == 0 {
				delete(t.perNode, s.node)
			}
			t.perNode[node]++
			s.node = node
		}
		s.seen = now
		t.order.MoveToBack(e)
		return previous
	}
	for t.order.Len() >= t.max {
		t.removeLocked(t.order.Front())
		t.evicted++
	}
	t.byKey[key] = t.order.PushBack(&stick{key: key, node: node, secondary: secondary, seen: now})
	t.perNode[node]++
	return Stick{}
}

// Node returns where key lives, if the entry is still active.
func (t *StickTable) Node(key string, now time.Time) (string, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	e, ok := t.byKey[key]
	if !ok {
		return "", false
	}
	s := e.Value.(*stick)
	if now.Sub(s.seen) >= t.idle {
		return "", false
	}
	return s.node, true
}

// Active returns the number of active sessions per node.
func (t *StickTable) Active(now time.Time) map[string]int {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.expireLocked(now)
	out := make(map[string]int, len(t.perNode))
	for n, c := range t.perNode {
		out[n] = c
	}
	return out
}

// Len returns the number of entries (expired ones included until the next
// Touch or Active).
func (t *StickTable) Len() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.order.Len()
}

// Evicted returns how many active entries were pushed out by the size cap.
func (t *StickTable) Evicted() uint64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.evicted
}
