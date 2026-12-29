// The stick table: which backend each session was last sent to, and when.
//
// The proxy needs it for four things no hash can tell it: which sessions
// are still active on a node (to know when a drain is finished), whether a
// session that hashes to a draining node already lives there, where a
// session lived before it moved (so the new backend can pull its state), and
// whether another request of the same session is under way, because a session
// must not move while one is. HAProxy's stick tables keep the first three.
//
// A session counts as active until it has been idle for a short time, but
// its place is remembered much longer, as long as the backends keep the
// session itself: a user who comes back after a pause still has a cart.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"container/list"
	"context"
	"errors"
	"slices"
	"sync"
	"time"
)

// StickTable maps session keys to nodes with an idle timeout and a size
// cap. Entries are kept in least-recently-seen order, so expiry and
// eviction are O(1) per entry. Safe for concurrent use.
type StickTable struct {
	mu      sync.Mutex
	idle    time.Duration
	keep    time.Duration
	max     int
	order   *list.List    // of *stick, least recently seen first
	active  *list.Element // the first entry still counted in perNode
	byKey   map[string]*list.Element
	perNode map[string]int
	evicted uint64
}

type stick struct {
	key, node, secondary string
	seen                 time.Time
	counted              bool // in perNode: seen within the idle timeout

	// Kept by Enter and Leave.
	run     uint64        // which run of node: it goes up when the node restarts
	want    Stamp         // the newest state answered to the user
	epoch   uint64        // the last epoch granted
	also    []string      // more nodes that may hold a copy
	users   int           // requests under way at node
	moving  bool          // one request is moving the session
	waiting int           // requests waiting to move it
	free    chan struct{} // closed when users, moving or waiting changes
}

func (s *stick) busy() bool { return s.users > 0 || s.moving || s.waiting > 0 }

// Stick is where a session lives: its owner and the node holding its
// replica, so a new owner can pull the replica when the owner is gone.
type Stick struct {
	Node      string `json:"node"`
	Secondary string `json:"secondary,omitempty"`
}

// NewStickTable returns a table whose entries count as active until they
// have been idle for idle, are forgotten after SessionTTL (see KeepFor), and
// which keeps at most max entries (the least recently seen are evicted
// first).
func NewStickTable(idle time.Duration, max int) *StickTable {
	if max <= 0 {
		max = 1_000_000
	}
	t := &StickTable{idle: idle, max: max, order: list.New(), byKey: map[string]*list.Element{}, perNode: map[string]int{}}
	return t.KeepFor(SessionTTL)
}

// KeepFor sets how long the place of an idle session is remembered. It must
// be at least as long as the backends keep a session: a shorter time loses
// carts that still exist. It returns the table.
func (t *StickTable) KeepFor(d time.Duration) *StickTable {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.keep = max(d, t.idle)
	return t
}

func (t *StickTable) uncountLocked(s *stick) {
	if !s.counted {
		return
	}
	s.counted = false
	t.perNode[s.node]--
	if t.perNode[s.node] == 0 {
		delete(t.perNode, s.node)
	}
}

func (t *StickTable) expireLocked(now time.Time) {
	for t.active != nil && now.Sub(t.active.Value.(*stick).seen) >= t.idle {
		t.uncountLocked(t.active.Value.(*stick))
		t.active = t.active.Next()
	}
	for e := t.order.Front(); e != nil && now.Sub(e.Value.(*stick).seen) >= t.keep; {
		next := e.Next()
		if !e.Value.(*stick).busy() {
			t.removeLocked(e)
		}
		e = next
	}
}

func (t *StickTable) removeLocked(e *list.Element) {
	s := e.Value.(*stick)
	t.uncountLocked(s)
	if t.active == e {
		t.active = e.Next()
	}
	t.order.Remove(e)
	delete(t.byKey, s.key)
}

// seenLocked notes a request of the session now and counts it on its node.
func (t *StickTable) seenLocked(e *list.Element, now time.Time) {
	if t.active == e {
		t.active = e.Next()
	}
	t.order.MoveToBack(e)
	if t.active == nil {
		t.active = e
	}
	s := e.Value.(*stick)
	s.seen = now
	if !s.counted && s.node != "" {
		s.counted = true
		t.perNode[s.node]++
	}
}

// moveLocked changes the node of an entry.
func (t *StickTable) moveLocked(s *stick, node string) {
	if s.node == node {
		return
	}
	counted := s.counted
	t.uncountLocked(s)
	s.node = node
	if counted {
		s.counted = true
		t.perNode[node]++
	}
}

func (t *StickTable) addLocked(key string, now time.Time) *list.Element {
	for t.order.Len() >= t.max {
		e := t.order.Front()
		for e != nil && e.Value.(*stick).busy() {
			e = e.Next()
		}
		if e == nil {
			break // every entry has a request under way: go over the cap
		}
		t.removeLocked(e)
		t.evicted++
	}
	// The first epoch is later than any granted before this table forgot the
	// session (or before the proxy restarted).
	e := t.order.PushBack(&stick{key: key, seen: now, epoch: uint64(max(now.UnixNano(), 0))})
	t.byKey[key] = e
	return e
}

// Touch records that key's state lives on node (replicated to secondary)
// at now. It returns where the key lived before (zero for a new or forgotten
// key). It is for callers that handle one request at a time, such as the
// worked examples. The proxy uses Enter and Leave.
func (t *StickTable) Touch(key, node, secondary string, now time.Time) (previous Stick) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.expireLocked(now)
	e, ok := t.byKey[key]
	if !ok {
		e = t.addLocked(key, now)
	}
	s := e.Value.(*stick)
	previous = Stick{Node: s.node, Secondary: s.secondary}
	t.moveLocked(s, node)
	s.secondary = secondary
	t.seenLocked(e, now)
	return previous
}

// Seen notes a request that does not use the session's state, such as the
// opening of a long-lived connection: the session stays active where it is.
func (t *StickTable) Seen(key, node string, now time.Time) Stick {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.expireLocked(now)
	e, ok := t.byKey[key]
	if !ok {
		e = t.addLocked(key, now)
	}
	s := e.Value.(*stick)
	if s.node == "" && !s.moving {
		s.node = node
	}
	t.seenLocked(e, now)
	return Stick{Node: s.node, Secondary: s.secondary}
}

// ErrSessionBusy means that a request waited too long for its session, which
// is moving or has to wait for an earlier request before it can move.
var ErrSessionBusy = errors.New("sticky: the session is busy with an earlier request")

// Visit is one request of a session on its way to the session's owner.
type Visit struct {
	Prev   Stick // where the session lived before (zero if not known)
	Also   []string
	Known  bool   // the table knew the session
	Want   Stamp  // the newest state answered to the user
	Epoch  uint64 // the epoch granted to the owner
	moving bool
	owner  string
	run    uint64
	s      *stick
	t      *StickTable
}

// Lookup returns what the backend needs to find the session.
func (v *Visit) Lookup(migrate bool) Lookup {
	l := Lookup{ID: v.s.key, Known: v.Known, Existing: v.Want.Version > 0, Migrate: migrate, Want: v.Want, Epoch: v.Epoch}
	if v.Prev.Node != v.owner {
		l.From = v.Prev.Node
	}
	if v.Prev.Secondary != v.owner {
		l.FromReplica = v.Prev.Secondary
	}
	for _, n := range v.Also {
		if n != v.owner {
			l.Also = append(l.Also, n)
		}
	}
	return l
}

// Enter starts a request of session key at node owner. Requests to the node
// the session lives on run side by side. A request to another node (or to
// the same one after a restart, which run tells) moves the session, and a
// session moves alone: Enter waits until the requests before it are done,
// and the ones after it wait until it is. Without that rule two parallel
// requests during a move could each find or start a cart of their own, and
// one of the two would be lost.
//
// Each move is granted a new epoch, so whatever an earlier owner still does
// with a late request can never replace what the new owner wrote. Call Leave
// once the backend has answered.
func (t *StickTable) Enter(ctx context.Context, key, owner string, run uint64, now time.Time) (*Visit, error) {
	queued := false
	for {
		t.mu.Lock()
		t.expireLocked(now)
		e, ok := t.byKey[key]
		if !ok {
			e = t.addLocked(key, now)
		}
		s := e.Value.(*stick)
		if queued {
			s.waiting--
			queued = false
		}
		stay := s.node == owner && s.run == run
		if !s.moving && ((stay && s.waiting == 0) || s.users == 0) {
			t.seenLocked(e, now)
			v := &Visit{Prev: Stick{Node: s.node, Secondary: s.secondary}, Also: slices.Clone(s.also), Known: s.node != "", Want: s.want,
				moving: !stay, owner: owner, run: run, s: s, t: t}
			if stay {
				s.users++
			} else {
				s.moving = true
				s.epoch++
			}
			v.Epoch = s.epoch
			t.mu.Unlock()
			return v, nil
		}
		if s.free == nil {
			s.free = make(chan struct{})
		}
		free := s.free
		if !stay {
			s.waiting++
			queued = true
		}
		t.mu.Unlock()
		select {
		case <-free:
		case <-ctx.Done():
			t.mu.Lock()
			if queued {
				s.waiting--
			}
			s.wake()
			t.dropUnusedLocked(s)
			t.mu.Unlock()
			return nil, ErrSessionBusy
		}
	}
}

func (s *stick) wake() {
	if s.free != nil {
		close(s.free)
		s.free = nil
	}
}

// Outcome is what the proxy learned from the backend about the session.
type Outcome int

const (
	// NotSent: the backend never saw the request, or did not use the session.
	NotSent Outcome = iota
	// Unsure: the request may have been carried out, but no answer says so.
	Unsure
	// Held: the owner answered that it holds the session.
	Held
)

// Leave ends the visit. With Held the session lives on the owner from now
// on, with state and with a copy on copyAt ("" if no node confirmed one, the
// owner itself if it wants none).
// With Unsure the session stays where it was, but the owner and secondary
// are remembered as places where a copy may be. Places are only forgotten
// once a copy of the newest state is confirmed elsewhere.
func (v *Visit) Leave(o Outcome, state Stamp, secondary, copyAt string, now time.Time) {
	t, s := v.t, v.s
	t.mu.Lock()
	defer t.mu.Unlock()
	add := func(nodes ...string) {
		for _, n := range nodes {
			if n != "" && n != s.node && n != s.secondary && !slices.Contains(s.also, n) {
				s.also = append(s.also, n)
			}
		}
	}
	switch o {
	case NotSent:
		s.epoch = max(s.epoch, state.Epoch) // the backend may have seen a higher one
	case Unsure:
		add(v.owner, secondary)
		if v.moving {
			s.epoch++ // the epoch granted may be in use there: nobody else gets it
		}
	case Held:
		if state.Less(s.want) {
			break // a parallel request has already reported something newer
		}
		s.want, s.epoch = state, max(s.epoch, state.Epoch)
		before, beforeSec := s.node, s.secondary
		t.moveLocked(s, v.owner)
		s.run = v.run
		if copyAt != "" {
			if copyAt == v.owner {
				copyAt = secondary // no copy is wanted, so none is missing
			}
			s.secondary, s.also = copyAt, nil
			break
		}
		s.secondary = secondary
		s.also = slices.DeleteFunc(s.also, func(n string) bool { return n == s.node || n == s.secondary })
		add(before, beforeSec)
	}
	if v.moving {
		s.moving = false
	} else {
		s.users--
	}
	s.wake()
	if !t.dropUnusedLocked(s) {
		t.seenLocked(t.byKey[s.key], now)
	}
}

// dropUnusedLocked removes an entry that says nothing about its session.
func (t *StickTable) dropUnusedLocked(s *stick) bool {
	e, ok := t.byKey[s.key]
	if !ok || e.Value.(*stick) != s || s.node != "" || len(s.also) > 0 || s.busy() {
		return false
	}
	t.removeLocked(e)
	return true
}

// Node returns where key lives, if the session is still active.
func (t *StickTable) Node(key string, now time.Time) (string, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	e, ok := t.byKey[key]
	if !ok {
		return "", false
	}
	s := e.Value.(*stick)
	if s.node == "" || now.Sub(s.seen) >= t.idle {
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

// Len returns the number of entries (forgotten ones included until the next
// request or Active).
func (t *StickTable) Len() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.order.Len()
}

// Evicted returns how many entries were pushed out by the size cap.
func (t *StickTable) Evicted() uint64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.evicted
}
