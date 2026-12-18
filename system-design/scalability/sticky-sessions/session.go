// Per-backend session state, replication to a secondary, and the rule a
// backend follows when a request arrives for a session it may not hold.
//
// The state is what makes affinity matter: a shopping cart (a list of items
// and a version that goes up on every write). A session has one owner at a
// time. Writes on the owner are copied to a secondary (sync: before the
// answer; async: a moment later; or not at all). When a session moves
// (rebalancing, a spill, a drain deadline) the new backend pulls it from the
// old owner, which hands it over and deletes its copy. When the old owner
// is gone, the new backend can only use a replica it holds; otherwise the
// user starts again with an empty cart.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"sort"
	"sync"
	"time"
)

// Session is one user's state.
type Session struct {
	ID      string    `json:"id"`
	Items   []string  `json:"items"`
	Version uint64    `json:"version"` // goes up by one on every write
	Updated time.Time `json:"updated"`
	Replica bool      `json:"replica,omitempty"` // a copy held for another owner
}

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
}

// Store holds the sessions of one backend. Safe for concurrent use.
type Store struct {
	mu sync.Mutex
	m  map[string]Session
}

// NewStore returns an empty store.
func NewStore() *Store { return &Store{m: map[string]Session{}} }

// Get returns a copy of a session (owned or replica).
func (s *Store) Get(id string) (Session, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.m[id]
	return v.clone(), ok
}

// Put stores a session as owned.
func (s *Store) Put(v Session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v = v.clone()
	v.Replica = false
	s.m[v.ID] = v
}

// ApplyReplica stores a replica unless the store already has the same or a
// newer version. That makes replication idempotent and safe against
// reordering: a late or duplicated copy of version 3 never overwrites 4.
// It returns whether the copy was applied.
func (s *Store) ApplyReplica(v Session) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if cur, ok := s.m[v.ID]; ok && cur.Version >= v.Version {
		return false
	}
	v = v.clone()
	v.Replica = true
	s.m[v.ID] = v
	return true
}

// Take removes and returns a session (owned or replica): the old owner's
// half of a migration.
func (s *Store) Take(id string) (Session, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.m[id]
	if ok {
		delete(s.m, id)
	}
	return v.clone(), ok
}

// Delete forgets a session.
func (s *Store) Delete(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.m, id)
}

// Counts returns how many sessions are owned and how many are replicas.
func (s *Store) Counts() (owned, replicas int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, v := range s.m {
		if v.Replica {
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
	SourcePulled  Source = "pulled"  // migrated from the previous owner
	SourceReplica Source = "replica" // the previous owner is gone; a replica here was promoted
	SourceNew     Source = "new"     // a new session
	SourceLost    Source = "lost"    // the session existed but its state is nowhere: the user starts again
)

// NeedsReplica reports whether the owner must copy the session to its
// secondary after a request: after every write, and after the session moved
// here (pulled or promoted from a replica), because the new owner's
// secondary may hold no copy at all. Without the second half a session that
// moved and was only read is single-copy, and the next crash loses it.
func NeedsReplica(write bool, src Source) bool {
	return write || src == SourcePulled || src == SourceReplica
}

// Lookup is what a backend needs to resolve a session.
type Lookup struct {
	ID string
	// Existing: the proxy has seen this session before (stick table), so
	// not finding it means it was lost, not that it is new.
	Existing bool
	// From is the node the proxy last sent this session to, if not this one.
	From string
	// FromReplica is the node that held From's replica: the place to pull
	// from when From is gone.
	FromReplica string
	// Migrate: pull the state from From when the session moved.
	Migrate bool
}

// Resolve finds the session for a request on a backend with store local.
// pull asks another node to hand a session over (Take on that node); it
// fails if that node is unreachable. The session returned is owned by this
// backend from now on.
func Resolve(local *Store, l Lookup, pull func(node, id string) (Session, bool, error)) (Session, Source) {
	if l.From != "" && l.Migrate && pull != nil {
		from := []string{l.From}
		if l.FromReplica != "" && l.FromReplica != l.From {
			from = append(from, l.FromReplica)
		}
		for _, node := range from {
			s, ok, err := pull(node, l.ID)
			if err != nil || !ok {
				continue
			}
			// Keep whichever copy is newer: a replica here can be newer than
			// a stale copy the old node kept from an earlier visit.
			if cur, have := local.Get(l.ID); have && cur.Version > s.Version {
				s = cur
			}
			local.Put(s)
			return s, SourcePulled
		}
	}
	if s, ok := local.Get(l.ID); ok {
		src := SourceLocal
		if s.Replica {
			src = SourceReplica
		}
		local.Put(s)
		return s, src
	}
	s := Session{ID: l.ID}
	local.Put(s)
	if l.Existing {
		return s, SourceLost
	}
	return s, SourceNew
}

// Replication says how writes reach the secondary.
type Replication string

const (
	ReplicateNone  Replication = "none"
	ReplicateAsync Replication = "async" // after the answer: the last writes can be lost on a crash
	ReplicateSync  Replication = "sync"  // before the answer: a crash loses nothing, every write pays a round trip
)

// sortSessions orders sessions by id (for snapshots).
func sortSessions(v []Session) {
	sort.Slice(v, func(i, j int) bool { return v[i].ID < v[j].ID })
}
