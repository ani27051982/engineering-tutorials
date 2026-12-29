// Multi-version storage of tuples. Nothing is overwritten: each tuple keeps
// the list of version ranges in which it existed, so a reader that asks for
// version v gets the state of version v, however far the store has moved on
// since. The main region's store and every replica are one of these.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"sync"
)

// span is a range of versions [from, to); to is 0 while it is still open.
type span struct{ from, to Version }

type spans []span

func (s spans) at(v Version) bool {
	for _, x := range s {
		if x.from <= v && (x.to == 0 || v < x.to) {
			return true
		}
	}
	return false
}

func (s spans) open() bool { return len(s) > 0 && s[len(s)-1].to == 0 }

func (s spans) add(v Version) spans { return append(s, span{from: v}) }

// closed ends the open range at v.
func (s spans) closed(v Version) spans {
	s[len(s)-1].to = v
	return s
}

// since drops ranges that ended at or before h: no version from h on can
// see them.
func (s spans) since(h Version) spans {
	keep := s[:0]
	for _, x := range s {
		if x.to == 0 || x.to > h {
			keep = append(keep, x)
		}
	}
	return keep
}

// Kind is how much of a set a query wants.
type Kind string

// The kinds of queries.
const (
	KindDirect   Kind = "direct"   // is this user stored directly in the set?
	KindUsersets Kind = "usersets" // which usersets does the set point at?
	KindAll      Kind = "all"      // every subject of the set
)

// Query asks one question about the stored tuples of one set, such as the
// viewers of a document. It is the unit that store reads are counted in.
type Query struct {
	Set  Subject
	Kind Kind
	User Object // KindDirect only
}

// Result answers a Query. It is shared between requests and must not be
// changed.
type Result struct {
	Found    bool            // KindDirect
	Subjects []Subject       // KindUsersets, KindAll; sorted
	Users    map[Object]bool // KindAll: the plain objects among Subjects
}

// Backend answers queries as of exactly one version. All layers between a
// check and the store implement it, so each can be tested alone.
type Backend interface {
	Read(ctx context.Context, v Version, qs []Query) ([]Result, error)
}

// Change adds or removes one tuple.
type Change struct {
	Add   bool  `json:"add"`
	Tuple Tuple `json:"tuple"`
}

type tupleSet struct {
	users map[Object]spans
	sets  map[Subject]spans
}

// Tuples is the multi-version store. It is safe for concurrent use.
type Tuples struct {
	mu      sync.RWMutex
	sets    map[Subject]*tupleSet
	head    Version
	horizon Version // the oldest version that can still be read
	ranges  int
	over    []ended // tuples whose range has ended, oldest first
}

// ended notes that a tuple was removed at a version. Clean works through
// these notes: looking through the whole store for old ranges would stop
// every read for as long as that takes, each time a commit gets too old.
type ended struct {
	at    Version
	tuple Tuple
}

// NewTuples returns an empty store at version 0.
func NewTuples() *Tuples { return &Tuples{sets: map[Subject]*tupleSet{}} }

// Head returns the newest version applied.
func (t *Tuples) Head() Version {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.head
}

// Horizon returns the oldest version that can be read.
func (t *Tuples) Horizon() Version {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.horizon
}

// Ranges returns how many version ranges are stored, a measure of memory.
func (t *Tuples) Ranges() int {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.ranges
}

// Apply installs one commit. Adding a tuple that exists and removing one
// that does not change nothing.
func (t *Tuples) Apply(v Version, changes []Change) {
	t.mu.Lock()
	defer t.mu.Unlock()
	for _, c := range changes {
		t.apply(v, c)
	}
	t.head = v
}

func (t *Tuples) apply(v Version, c Change) {
	s := t.sets[c.Tuple.Set()]
	if s == nil {
		if !c.Add {
			return
		}
		s = &tupleSet{users: map[Object]spans{}, sets: map[Subject]spans{}}
		t.sets[c.Tuple.Set()] = s
	}
	old := s.get(c.Tuple.Subject)
	switch {
	case c.Add && !old.open():
		s.put(c.Tuple.Subject, old.add(v))
		t.ranges++
	case !c.Add && old.open():
		s.put(c.Tuple.Subject, old.closed(v))
		t.over = append(t.over, ended{v, c.Tuple})
	}
}

func (s *tupleSet) get(sub Subject) spans {
	if sub.Relation == "" {
		return s.users[sub.Object]
	}
	return s.sets[sub]
}

func (s *tupleSet) put(sub Subject, r spans) {
	if sub.Relation == "" {
		s.users[sub.Object] = r
	} else {
		s.sets[sub] = r
	}
}

// Has reports whether the tuple exists at the newest version.
func (t *Tuples) Has(x Tuple) bool {
	t.mu.RLock()
	defer t.mu.RUnlock()
	s := t.sets[x.Set()]
	return s != nil && s.get(x.Subject).open()
}

// Read answers the queries, all at version v. It refuses versions that have
// not been applied yet or have been cleaned up; it never answers from a
// different version instead.
func (t *Tuples) Read(_ context.Context, v Version, qs []Query) ([]Result, error) {
	t.mu.RLock()
	defer t.mu.RUnlock()
	if v > t.head {
		return nil, ErrFutureToken
	}
	if v < t.horizon {
		return nil, ErrVersionGone
	}
	out := make([]Result, len(qs))
	for i, q := range qs {
		if s := t.sets[q.Set]; s != nil {
			out[i] = s.read(v, q)
		}
	}
	return out, nil
}

func (s *tupleSet) read(v Version, q Query) Result {
	if q.Kind == KindDirect {
		return Result{Found: s.users[q.User].at(v)}
	}
	var r Result
	for sub, x := range s.sets {
		if x.at(v) {
			r.Subjects = append(r.Subjects, sub)
		}
	}
	if q.Kind == KindAll {
		r.Users = map[Object]bool{}
		for o, x := range s.users {
			if x.at(v) {
				r.Users[o] = true
				r.Subjects = append(r.Subjects, Subject{Object: o})
			}
		}
	}
	sortSubjects(r.Subjects)
	return r
}

// Dump returns every tuple that exists at the newest version, and that
// version. A replica or an index that lost its place in the log starts from
// a dump.
func (t *Tuples) Dump() (Version, []Tuple) {
	t.mu.RLock()
	defer t.mu.RUnlock()
	var out []Tuple
	for set, s := range t.sets {
		for o, x := range s.users {
			if x.open() {
				out = append(out, Tuple{set.Object, set.Relation, Subject{Object: o}})
			}
		}
		for sub, x := range s.sets {
			if x.open() {
				out = append(out, Tuple{set.Object, set.Relation, sub})
			}
		}
	}
	return t.head, out
}

// Restore replaces everything with a dump taken at version v. Older
// versions cannot be read afterwards.
func (t *Tuples) Restore(v Version, tuples []Tuple) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.sets, t.ranges, t.over = map[Subject]*tupleSet{}, 0, nil
	for _, x := range tuples {
		t.apply(v, Change{Add: true, Tuple: x})
	}
	t.head, t.horizon = v, v
}

// Clean forgets what only versions before h could see.
func (t *Tuples) Clean(h Version) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if h = min(h, t.head); h <= t.horizon {
		return
	}
	t.horizon = h
	n := 0
	for ; n < len(t.over) && t.over[n].at <= h; n++ {
		t.forget(t.over[n].tuple, h)
	}
	clear(t.over[:n]) // the names in them can be freed at once
	t.over = t.over[n:]
}

// forget drops the ranges of one tuple that ended at or before h.
func (t *Tuples) forget(x Tuple, h Version) {
	s := t.sets[x.Set()]
	if s == nil {
		return // the same tuple was removed twice, and the first note did it all
	}
	old := s.get(x.Subject)
	left := old.since(h)
	t.ranges -= len(old) - len(left)
	if len(left) > 0 {
		s.put(x.Subject, left)
		return
	}
	if x.Subject.Relation == "" {
		delete(s.users, x.Subject.Object)
	} else {
		delete(s.sets, x.Subject)
	}
	if len(s.users)+len(s.sets) == 0 {
		delete(t.sets, x.Set())
	}
}
