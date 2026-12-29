// Per-backend session state, replication to a secondary, and the rule a
// backend follows when a request arrives for a session it may not hold.
//
// The state is what makes affinity matter: a shopping cart (a list of items
// and a version that goes up on every write). A session has one owner at a
// time. Writes on the owner are copied to a secondary (sync: before the
// answer; async: a moment later; or not at all). When a session moves
// (rebalancing, a failover, a drain deadline) the new backend pulls it from
// the old owner, which hands it over and keeps its copy only as a replica.
// When the old owner is gone, the new backend looks for a replica, first in
// its own store and then on the other nodes that may hold one; if there is
// none, the user starts again with an empty cart.
//
// Every change of owner also raises the session's epoch, so a write that an
// old owner finishes late can never win over the new owner's state.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"container/list"
	"errors"
	"strings"
	"sync"
	"time"
)

// SessionTTL is how long a session is kept after its last request, by the
// backends and by the proxy's stick table. It is longer than the cookie's
// lifetime (8 h), so a user who comes back with an expired cookie still
// finds the cart.
const SessionTTL = 24 * time.Hour

// Stamp orders the copies of one session. The epoch goes up with every
// change of owner, the version with every write, and the epoch counts first:
// what the last owner did beats anything an earlier owner did, however many
// writes the earlier one still finished after it was given up.
type Stamp struct {
	Epoch   uint64 `json:"epoch"`
	Version uint64 `json:"version"`
}

// Less reports whether a is older than b.
func (a Stamp) Less(b Stamp) bool {
	return a.Epoch < b.Epoch || (a.Epoch == b.Epoch && a.Version < b.Version)
}

// Session is one user's state.
type Session struct {
	ID      string    `json:"id"`
	Items   []string  `json:"items"`
	Epoch   uint64    `json:"epoch"`   // goes up with every change of owner
	Version uint64    `json:"version"` // goes up by one on every write
	Updated time.Time `json:"updated"`
	Replica bool      `json:"replica,omitempty"` // a copy held for another owner

	// The owner's own note, not part of the copies: which node confirmed a
	// copy of exactly this state ("" if none did), and when.
	CopyAt   string    `json:"-"`
	CopiedAt time.Time `json:"-"`
	CopyDue  bool      `json:"-"` // that copy is still on its way (async)
}

// Stamp returns the session's place in the order of copies.
func (s Session) Stamp() Stamp { return Stamp{s.Epoch, s.Version} }

func (s Session) clone() Session {
	s.Items = append([]string(nil), s.Items...)
	return s
}

// MaxItems caps the items a session keeps (the newest ones), so a session
// stays small enough to copy on every replication and migration.
const MaxItems = 20

// Add appends an item, bumps the version and keeps at most MaxItems.
func (s *Session) Add(item string, now time.Time) {
	s.Items = append(s.Items, item)
	if len(s.Items) > MaxItems {
		s.Items = append([]string(nil), s.Items[len(s.Items)-MaxItems:]...)
	}
	s.Version++
	s.Updated = now
	s.CopyAt = "" // no other node has this version yet
}

// Store holds the sessions of one backend. Safe for concurrent use.
type Store struct {
	mu    sync.Mutex
	m     map[string]*list.Element
	order *list.List // of *stored, least recently used first
	clock Clock
	ttl   time.Duration // 0: keep for ever (the simulation and the examples)
	max   int           // 0: no cap
}

type stored struct {
	s    Session
	used time.Time
}

// NewStore returns an empty store without a lifetime or a cap.
func NewStore() *Store { return NewBoundedStore(nil, 0, 0) }

// NewBoundedStore returns an empty store that forgets sessions nobody used
// for ttl and takes no new session beyond max. It never drops a session to
// make room for another one: that would lose a cart somebody still has.
func NewBoundedStore(clock Clock, ttl time.Duration, max int) *Store {
	return &Store{m: map[string]*list.Element{}, order: list.New(), clock: clockOrReal(clock), ttl: ttl, max: max}
}

// nowLocked returns the time, after dropping what has expired.
func (s *Store) nowLocked() time.Time {
	if s.ttl <= 0 {
		return time.Time{}
	}
	now := s.clock.Now()
	for e := s.order.Front(); e != nil && now.Sub(e.Value.(*stored).used) >= s.ttl; e = s.order.Front() {
		s.order.Remove(e)
		delete(s.m, e.Value.(*stored).s.ID)
	}
	return now
}

func (s *Store) getLocked(id string) (*stored, bool) {
	now := s.nowLocked()
	e, ok := s.m[id]
	if !ok {
		return nil, false
	}
	v := e.Value.(*stored)
	v.used = now
	s.order.MoveToBack(e)
	return v, true
}

func (s *Store) putLocked(v Session) {
	if cur, ok := s.getLocked(v.ID); ok {
		cur.s = v
		return
	}
	s.m[v.ID] = s.order.PushBack(&stored{s: v, used: s.nowLocked()})
}

// Get returns a copy of a session (owned or replica).
func (s *Store) Get(id string) (Session, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.getLocked(id)
	if !ok {
		return Session{}, false
	}
	return v.s.clone(), true
}

// Put stores a session as owned.
func (s *Store) Put(v Session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v = v.clone()
	v.Replica = false
	s.putLocked(v)
}

// Full reports whether the store takes no new session.
func (s *Store) Full() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.nowLocked()
	return s.max > 0 && len(s.m) >= s.max
}

// ApplyReplica stores a replica unless the store already has the same or a
// newer state. That makes replication idempotent and safe against
// reordering: a late or duplicated copy of version 3 never overwrites 4, and
// a late copy from an earlier owner (a lower epoch) never overwrites
// anything a later owner wrote. It returns whether the copy was applied.
func (s *Store) ApplyReplica(v Session) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if cur, ok := s.getLocked(v.ID); ok {
		if !cur.s.Stamp().Less(v.Stamp()) {
			return false
		}
	} else if s.max > 0 && len(s.m) >= s.max {
		return false
	}
	v = v.clone()
	v.Replica, v.CopyAt = true, ""
	s.putLocked(v)
	return true
}

// Holds reports whether the store has exactly this state of a session. A
// copy that was not applied because it is already here counts as made.
func (s *Store) Holds(id string, stamp Stamp) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.getLocked(id)
	return ok && v.s.Stamp() == stamp
}

// Take hands a session over to its new owner: the old owner's half of a
// migration. The copy stays here as a replica. If the answer gets lost on
// the way, the new owner can ask again, and nothing is gone.
func (s *Store) Take(id string) (Session, bool) { return s.TakeFor(id, 0) }

// TakeFor is Take for an owner that was granted epoch (0: not known). If this
// session has a higher epoch already, the request is an old one that comes
// late: the caller sees the session, but it stays owned here.
func (s *Store) TakeFor(id string, epoch uint64) (Session, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.getLocked(id)
	if !ok {
		return Session{}, false
	}
	if epoch == 0 || v.s.Epoch <= epoch {
		v.s.Replica, v.s.CopyAt = true, ""
	}
	return v.s.clone(), true
}

// Copied notes that node to holds a copy of the session as it was at stamp.
// If the session has changed since, the note is not made.
func (s *Store) Copied(id string, stamp Stamp, to string, now time.Time) {
	s.noteCopy(id, stamp, to, now, false)
}

// Copying notes that such a copy is on its way to node to.
func (s *Store) Copying(id string, stamp Stamp, to string, now time.Time) {
	s.noteCopy(id, stamp, to, now, true)
}

func (s *Store) noteCopy(id string, stamp Stamp, to string, now time.Time, due bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if v, ok := s.getLocked(id); ok && v.s.Stamp() == stamp && !v.s.Replica {
		v.s.CopyAt, v.s.CopiedAt, v.s.CopyDue = to, now, due
	}
}

// Delete forgets a session.
func (s *Store) Delete(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if e, ok := s.m[id]; ok {
		s.order.Remove(e)
		delete(s.m, id)
	}
}

// Counts returns how many sessions are owned and how many are replicas.
func (s *Store) Counts() (owned, replicas int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.nowLocked()
	for _, e := range s.m {
		if e.Value.(*stored).s.Replica {
			replicas++
		} else {
			owned++
		}
	}
	return owned, replicas
}

// IDs returns the ids of every session, sorted.
func (s *Store) IDs() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return sortedKeys(s.m)
}

// Source says where a backend found the session for a request.
type Source string

const (
	SourceLocal   Source = "local"   // this backend owns it
	SourcePulled  Source = "pulled"  // migrated from the previous owner or a replica holder
	SourceReplica Source = "replica" // the previous owner is gone; a replica here was promoted
	SourceNew     Source = "new"     // a new session
	SourceLost    Source = "lost"    // the session existed but its state is nowhere: the user starts again
	// SourceUnavailable: a node that may hold a newer state than any found
	// did not answer, or the session has been given to a later owner while
	// this request was on its way. The request must fail and be tried again:
	// starting with an empty cart would throw away one that still exists.
	SourceUnavailable Source = "unavailable"
)

// NeedsReplica reports whether the owner must copy the session to its
// secondary after a request: after every write, and after the session moved
// here (pulled or promoted from a replica), because the new owner's
// secondary may hold no copy at all. Without the second half a session that
// moved and was only read is single-copy, and the next crash loses it. For
// the same reason NeedsCopy asks for a copy when the secondary changed.
func NeedsReplica(write bool, src Source) bool {
	return write || src == SourcePulled || src == SourceReplica
}

// CopyHolder returns the node that is known to hold a copy of exactly this
// state ("" if none is, or if the copy is still on its way).
func (s Session) CopyHolder() string {
	if s.CopyDue {
		return ""
	}
	node, _, _ := strings.Cut(s.CopyAt, ".")
	return node
}

// NeedsCopy reports whether the owner must copy session s to secondary now:
// NeedsReplica says so, or the node that confirmed the last copy is not the
// secondary any more (it crashed, restarted or was drained). ttl is how long
// the secondary keeps a copy nobody uses: a copy is sent again at half of
// it, because reads on the owner do not refresh it (0: it never expires).
func NeedsCopy(s Session, write bool, src Source, secondary string, now time.Time, ttl time.Duration) bool {
	if s.Version == 0 || secondary == "" {
		return false // nothing was ever written, or there is nobody to copy to
	}
	return NeedsReplica(write, src) || s.CopyAt != secondary || (ttl > 0 && now.Sub(s.CopiedAt) >= ttl/2)
}

// Lookup is what a backend needs to resolve a session.
type Lookup struct {
	ID string
	// Existing: the proxy has seen this session with something in it, so
	// not finding it means it was lost, not that it is new.
	Existing bool
	// From is the node the session last lived on, if not this one.
	From string
	// FromReplica is the node that held From's replica: the place to pull
	// from when From is gone.
	FromReplica string
	// Migrate: pull the state from From when the session moved.
	Migrate bool

	// Also lists further nodes that may hold a copy: earlier places of a
	// session whose last copy or move was not confirmed.
	Also []string
	// Known: the proxy has seen this session, with or without items.
	Known bool
	// Want is the last state the proxy knows was answered to the user. An
	// older copy is good enough only when every other place is known to be
	// gone. The zero value means: not known.
	Want Stamp
	// Epoch is the epoch the proxy granted this owner. A request that finds
	// a higher one comes too late: the proxy has given the session to
	// somebody else since. 0: nobody grants epochs (the worked examples), so
	// take one more than the epoch of the copy found.
	Epoch uint64
}

// ErrPeerUnsure marks a pull that failed without telling whether the node
// still holds the session: it is slow, or it answered an error. Any other
// error means that the node is gone and its memory with it.
var ErrPeerUnsure = errors.New("the node may still hold the session")

// Resolve finds the session for a request on a backend with store local.
// pull asks another node to hand a session over (Take on that node); it
// fails if that node is unreachable. The session returned is owned by this
// backend from now on, unless the source is SourceUnavailable: then nothing
// was changed here, and the session returned carries only the highest epoch
// seen.
func Resolve(local *Store, l Lookup, pull func(node, id string) (Session, bool, error)) (Session, Source) {
	best, have := local.Get(l.ID)
	pulled, unsure := false, false
	empty := l.Want.Epoch > 0 && l.Want.Version == 0 // the user was last shown an empty session
	if empty && have && best.Stamp().Less(l.Want) {
		have = false // a leftover from before that
	}
	enough := func() bool {
		return empty || (have && l.Want != (Stamp{}) && !best.Stamp().Less(l.Want))
	}
	if l.Migrate && pull != nil {
		asked := map[string]bool{"": true}
		for i, node := range append([]string{l.From, l.FromReplica}, l.Also...) {
			// The previous owner is always asked, so that it stops being one.
			if asked[node] || (i > 0 && (enough() || (pulled && l.Want == (Stamp{})))) {
				continue
			}
			asked[node] = true
			s, ok, err := pull(node, l.ID)
			if err != nil {
				unsure = unsure || errors.Is(err, ErrPeerUnsure)
				continue
			}
			if !ok {
				continue
			}
			// Keep whichever copy is newer: a replica here can be newer than
			// a stale copy the old node kept from an earlier visit.
			if !have || !s.Stamp().Less(best.Stamp()) {
				best, have = s, true
			}
			pulled = true
		}
	}
	if unsure && !enough() && (!have || l.Want != (Stamp{})) {
		return Session{ID: l.ID, Epoch: best.Epoch}, SourceUnavailable
	}
	if l.Epoch > 0 && best.Epoch > l.Epoch {
		return Session{ID: l.ID, Epoch: best.Epoch}, SourceUnavailable
	}
	src := SourceLocal
	switch {
	case !have:
		// Nothing to store: an empty session is made again when it is needed,
		// so a crawler that never writes costs no memory here.
		best = Session{ID: l.ID, Epoch: max(l.Epoch, l.Want.Epoch)}
		switch {
		case l.Existing:
			return best, SourceLost
		case l.Known:
			return best, SourceLocal
		}
		return best, SourceNew
	case pulled:
		src = SourcePulled
	case best.Replica:
		src = SourceReplica
	}
	if src != SourceLocal || best.Epoch < l.Epoch {
		if best.Epoch++; l.Epoch > 0 {
			best.Epoch = l.Epoch
		}
		best.CopyAt = "" // the other copies carry the old epoch
		best.Replica = false
		local.Put(best)
	}
	return best, src
}

// Replication says how writes reach the secondary.
type Replication string

const (
	ReplicateNone  Replication = "none"
	ReplicateAsync Replication = "async" // after the answer: the last writes can be lost on a crash
	ReplicateSync  Replication = "sync"  // before the answer: a crash loses nothing, every write pays a round trip
)
