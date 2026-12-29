// The group index: nested group membership, flattened, so that "is this user
// in this group, through any number of groups in between?" needs no walk.
//
// It holds two maps, as Zanzibar's Leopard index does:
//
//	direct   user  -> the groups that store this user directly
//	nested   group -> every group inside it, at any depth
//
// A user is in a group if the group itself, or one of its nested groups, is
// among those direct ones. Every entry carries version ranges, because a check
// at version v must get the membership of version v even when the index is
// already further. If the index is not that far yet, or has forgotten that
// version, it says so, and the caller walks the groups one by one.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"errors"
	"sync"
	"time"
)

// Index is one region's group index. It is safe for concurrent use.
type Index struct {
	schema *Schema
	clock  Clock

	// AnyVersion makes the index answer from its newest state whatever
	// version was asked for. It exists to show the bug; see the regression
	// tests.
	AnyVersion bool
	// Lag is how far the index follows behind the log.
	Lag time.Duration

	mu       sync.RWMutex
	ready    bool
	stopped  bool
	base     Version // the oldest version that can be answered
	applied  Version // the newest
	direct   map[Object]map[Subject]spans
	nested   map[Subject]map[Subject]spans
	children map[Subject]map[Subject]bool // the newest group-in-group tuples
	parents  map[Subject]map[Subject]bool // the same, upside down
	over     []entryEnd                   // entries that have ended, oldest first
	touched  int64
	rebuilds int
}

// entryEnd notes that one entry ended at a version: direct[user][group], or
// nested[outer][group] if there is no user. As in Tuples, cleaning works
// through these notes and not through the whole index.
type entryEnd struct {
	at    Version
	user  Object
	outer Subject
	group Subject
}

// NewIndex creates an index that is not ready before its first Pump.
func NewIndex(schema *Schema, clock Clock) *Index {
	x := &Index{schema: schema, clock: clock}
	x.reset()
	return x
}

func (x *Index) reset() {
	x.direct, x.nested = map[Object]map[Subject]spans{}, map[Subject]map[Subject]spans{}
	x.children, x.parents = map[Subject]map[Subject]bool{}, map[Subject]map[Subject]bool{}
	x.over = nil
}

// Stop makes the index stop following the log, as if its process were gone.
// What it knows stays readable.
func (x *Index) Stop() { x.setStopped(true) }

// Start lets it follow the log again.
func (x *Index) Start() { x.setStopped(false) }

func (x *Index) setStopped(s bool) {
	x.mu.Lock()
	x.stopped = s
	x.mu.Unlock()
}

// Pump follows the log. The first time, and whenever the log no longer
// reaches back to where the index is, it is rebuilt from a dump of the
// replica from. A replica that is no further than the index cannot help:
// then the index waits for one that is.
func (x *Index) Pump(main *Main, from *Replica) {
	x.mu.Lock()
	defer x.mu.Unlock()
	if x.stopped {
		return
	}
	if !x.ready {
		x.rebuild(from.tuples.Dump())
	}
	tail, err := main.Follow(x.applied, max(x.Lag, from.Lag))
	if errors.Is(err, ErrLogGone) && from.tuples.Head() > x.applied {
		x.rebuild(from.tuples.Dump())
		return
	}
	if err != nil {
		return
	}
	for _, rec := range tail.Records {
		x.apply(rec)
	}
	x.clean(tail.Horizon)
}

// rebuild starts again from a dump taken at version v. An answer for an
// older version is impossible from then on.
func (x *Index) rebuild(v Version, tuples []Tuple) {
	x.reset()
	for _, t := range tuples {
		x.change(v, Change{Add: true, Tuple: t})
	}
	x.base, x.applied, x.ready = v, v, true
	x.rebuilds++
}

func (x *Index) apply(rec Record) {
	for _, c := range rec.Changes {
		x.change(rec.Version, c)
	}
	x.applied = rec.Version
}

// change applies one tuple to the maps and counts the entries it touches.
func (x *Index) change(v Version, c Change) {
	group, sub := c.Tuple.Set(), c.Tuple.Subject
	if !x.schema.Nestable(group.Type, group.Relation) {
		return
	}
	if sub.Relation == "" {
		x.set(entry(x.direct, sub.Object), group, v, c.Add)
		if !c.Add {
			x.over = append(x.over, entryEnd{at: v, user: sub.Object, group: group})
		}
		return
	}
	above := reachable(x.parents, group) // group and everything that contains it
	if c.Add {
		inside := reachable(x.children, sub) // sub and everything in it
		entry(x.children, group)[sub] = true
		entry(x.parents, sub)[group] = true
		for a := range above {
			for d := range inside {
				x.set(entry(x.nested, a), d, v, true)
			}
		}
		return
	}
	// A nested group may still be inside through another path, so after a
	// removal the sets above are computed again instead of subtracted.
	unlink(x.children, group, sub)
	unlink(x.parents, sub, group)
	for a := range above {
		still := map[Subject]bool{}
		for child := range x.children[a] {
			for d := range reachable(x.children, child) {
				still[d] = true
			}
		}
		for d, s := range x.nested[a] {
			if s.open() && !still[d] {
				x.set(x.nested[a], d, v, false)
				x.over = append(x.over, entryEnd{at: v, outer: a, group: d})
			}
		}
	}
}

// set opens or closes one entry at version v.
func (x *Index) set(m map[Subject]spans, key Subject, v Version, on bool) {
	s := m[key]
	if s.open() == on {
		return
	}
	if on {
		m[key] = s.add(v)
	} else {
		m[key] = s.closed(v)
	}
	x.touched++
}

// entry returns m[k], creating it if needed.
func entry[K, S comparable, V any](m map[K]map[S]V, k K) map[S]V {
	if m[k] == nil {
		m[k] = map[S]V{}
	}
	return m[k]
}

// unlink removes m[k][s], and m[k] with it if that was the last one.
func unlink(m map[Subject]map[Subject]bool, k, s Subject) {
	if delete(m[k], s); len(m[k]) == 0 {
		delete(m, k)
	}
}

// reachable returns start and all it leads to. Groups that contain each
// other are no problem: every group is visited once.
func reachable(edges map[Subject]map[Subject]bool, start Subject) map[Subject]bool {
	seen := map[Subject]bool{start: true}
	for todo := []Subject{start}; len(todo) > 0; {
		next := todo[len(todo)-1]
		todo = todo[:len(todo)-1]
		for s := range edges[next] {
			if !seen[s] {
				seen[s] = true
				todo = append(todo, s)
			}
		}
	}
	return seen
}

func (x *Index) clean(h Version) {
	if h = min(h, x.applied); h <= x.base {
		return
	}
	x.base = h
	n := 0
	for ; n < len(x.over) && x.over[n].at <= h; n++ {
		if e := x.over[n]; e.user.Type != "" {
			forgetEntry(x.direct, e.user, e.group, h)
		} else {
			forgetEntry(x.nested, e.outer, e.group, h)
		}
	}
	clear(x.over[:n])
	x.over = x.over[n:]
}

// forgetEntry drops the ranges of m[k][s] that ended at or before h.
func forgetEntry[K comparable](m map[K]map[Subject]spans, k K, s Subject, h Version) {
	if left := m[k][s].since(h); len(left) > 0 {
		m[k][s] = left
	} else if delete(m[k], s); len(m[k]) == 0 {
		delete(m, k)
	}
}

// Contains reports whether user is in one of the groups at version v, and
// through which direct group. known is false if the index cannot
// answer for that version: it is behind it, or was rebuilt after it. Then
// hit means nothing.
func (x *Index) Contains(v Version, user Object, groups []Subject) (hit bool, group, via Subject, known bool) {
	x.mu.RLock()
	defer x.mu.RUnlock()
	if x.AnyVersion {
		v = x.applied
	}
	if !x.ready || v < x.base || v > x.applied {
		return false, Subject{}, Subject{}, false
	}
	mine := x.direct[user]
	for _, g := range groups {
		if mine[g].at(v) {
			return true, g, g, true
		}
		inside := x.nested[g]
		// Look through the smaller of the two sets and ask the other.
		if len(mine) <= len(inside) {
			for m, s := range mine {
				if s.at(v) && inside[m].at(v) && (!hit || m.less(via)) {
					hit, group, via = true, g, m
				}
			}
		} else {
			for m, s := range inside {
				if s.at(v) && mine[m].at(v) && (!hit || m.less(via)) {
					hit, group, via = true, g, m
				}
			}
		}
		if hit {
			break
		}
	}
	return hit, group, via, true
}

// IndexStats describes the index for metrics and examples.
type IndexStats struct {
	Applied  Version // newest version it can answer
	Direct   int     // user-in-group entries
	Nested   int     // group-in-group entries, flattened
	Touched  int64   // entries opened or closed since the start
	Rebuilds int
}

// Stats counts the entries.
func (x *Index) Stats() IndexStats {
	x.mu.RLock()
	defer x.mu.RUnlock()
	st := IndexStats{Applied: x.applied, Touched: x.touched, Rebuilds: x.rebuilds}
	for _, m := range x.direct {
		st.Direct += openEntries(m)
	}
	for _, m := range x.nested {
		st.Nested += openEntries(m)
	}
	return st
}

func openEntries(m map[Subject]spans) (n int) {
	for _, s := range m {
		if s.open() {
			n++
		}
	}
	return n
}
