// The main region's store: the only place that accepts writes. Every write
// that changes something becomes one record in the commit log, and its
// position there is the version. Replicas, the group index and watchers all
// follow that log.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"sync"
	"time"
)

// Record is one commit.
type Record struct {
	Version Version
	At      time.Time
	Changes []Change
}

// Precondition must hold when a write commits, or nothing is written.
// Exactly one of the three is set.
type Precondition struct {
	Exists    *Tuple   // the tuple is there
	Absent    *Tuple   // the tuple is not there
	Unchanged *Object  // no tuple of this object changed ...
	Since     Snapshot // ... after this version (optimistic concurrency)
}

// Main is the main region's store. It is safe for concurrent use.
type Main struct {
	Gate      // delay and faults of reads and writes
	schema    *Schema
	clock     Clock
	retention time.Duration // how long old versions and log records are kept
	tuples    *Tuples

	mu      sync.Mutex
	log     []Record // consecutive versions, the first is dropped+1
	dropped Version  // records up to here have been trimmed
	lastAt  time.Time
	changed map[Object]touched // every object that has tuples, or had some a short time ago
	emptied []emptied          // objects that lost their last tuple, oldest first
}

// touched is what the store remembers of an object for preconditions.
type touched struct {
	last   Version // the last commit that changed one of its tuples
	tuples int     // how many it has
}

type emptied struct {
	at     Version
	object Object
}

// NewMain creates an empty main store.
func NewMain(schema *Schema, clock Clock, retention time.Duration) *Main {
	return &Main{Gate: Gate{clock: clock}, schema: schema, clock: clock, retention: retention, tuples: NewTuples(), changed: map[Object]touched{}}
}

// Write commits the changes at one new version, all or nothing, and returns
// a snapshot that includes them. A write that changes nothing (removing a
// tuple that is already gone) commits no record; the current head is then a
// snapshot in which the caller's wish holds.
func (m *Main) Write(ctx context.Context, changes []Change, pre []Precondition) (Snapshot, error) {
	seen := map[Tuple]bool{}
	for _, c := range changes {
		if err := m.schema.CheckTuple(c.Tuple); err != nil {
			return Snapshot{}, err
		}
		if seen[c.Tuple] {
			return Snapshot{}, fmt.Errorf("%w: %s is listed twice", ErrBadRequest, c.Tuple)
		}
		seen[c.Tuple] = true
	}
	if err := m.enter(ctx); err != nil {
		return Snapshot{}, err
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, p := range pre {
		if err := m.holds(p); err != nil {
			return Snapshot{}, err
		}
	}
	var real []Change
	for _, c := range changes {
		if m.tuples.Has(c.Tuple) != c.Add {
			real = append(real, c)
		}
	}
	at := m.now()
	if len(real) == 0 {
		return Snapshot{m.tuples.Head(), at}, nil
	}
	v := m.tuples.Head() + 1
	m.tuples.Apply(v, real)
	m.log = append(m.log, Record{v, at, real})
	for _, c := range real {
		x := m.changed[c.Tuple.Object]
		if x.last = v; c.Add {
			x.tuples++
		} else {
			x.tuples--
		}
		m.changed[c.Tuple.Object] = x
	}
	for _, c := range real {
		if m.changed[c.Tuple.Object].tuples == 0 {
			m.emptied = append(m.emptied, emptied{v, c.Tuple.Object})
		}
	}
	return Snapshot{v, at}, nil
}

func (m *Main) holds(p Precondition) error {
	switch {
	case p.Exists != nil && !m.tuples.Has(*p.Exists):
		return fmt.Errorf("%w: %s does not exist", ErrConflict, *p.Exists)
	case p.Absent != nil && m.tuples.Has(*p.Absent):
		return fmt.Errorf("%w: %s exists", ErrConflict, *p.Absent)
	case p.Unchanged != nil:
		x, known := m.changed[*p.Unchanged]
		if x.last > p.Since.Version {
			return fmt.Errorf("%w: %s has changed since that token", ErrConflict, *p.Unchanged)
		}
		if !known && p.Since.Version < m.tuples.Horizon() {
			// It has no tuples now. Whether it had some after that token is
			// forgotten (see Clean), so the caller has to look again.
			return fmt.Errorf("%w: %s may have changed since that token, which is too old to tell", ErrConflict, *p.Unchanged)
		}
	}
	return nil
}

// now returns the commit clock, which never goes backwards. Callers hold mu:
// a commit time and "everything up to this time is in the log" are only
// comparable when both are taken under the same lock.
func (m *Main) now() time.Time {
	if t := m.clock.Now(); t.After(m.lastAt) {
		m.lastAt = t
	}
	return m.lastAt
}

// Head returns the newest version, as of now. A content check runs at it.
func (m *Main) Head(ctx context.Context) (Snapshot, error) {
	if err := m.enter(ctx); err != nil {
		return Snapshot{}, err
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	return Snapshot{m.tuples.Head(), m.now()}, nil
}

// Read answers queries at version v.
func (m *Main) Read(ctx context.Context, v Version, qs []Query) ([]Result, error) {
	if err := m.enter(ctx); err != nil {
		return nil, err
	}
	return m.tuples.Read(ctx, v, qs)
}

// Tail is what a follower of the log gets.
type Tail struct {
	Records []Record
	// AsOf: every commit up to this moment is in Records or was before them.
	AsOf    time.Time
	Horizon Version // versions before this may be cleaned up
}

// Follow returns the commits after version from that are at least lag old:
// lag stands for the time that replication needs. It fails with ErrLogGone
// if some of them have been trimmed.
func (m *Main) Follow(from Version, lag time.Duration) (Tail, error) {
	if Fault(m.fault.Load()) != FaultNone {
		return Tail{}, ErrStoreDown
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if from < m.dropped {
		return Tail{}, ErrLogGone
	}
	if from > m.tuples.Head() {
		return Tail{}, ErrFutureToken
	}
	t := Tail{AsOf: m.now().Add(-lag), Horizon: m.tuples.Horizon()}
	for _, r := range m.log[from-m.dropped:] {
		if r.At.After(t.AsOf) {
			break
		}
		t.Records = append(t.Records, r)
	}
	return t, nil
}

// Dump returns the newest version and its tuples.
func (m *Main) Dump() (Version, []Tuple) { return m.tuples.Dump() }

// Clean drops log records and old versions that are past the retention time,
// and objects that have had no tuples for that long.
func (m *Main) Clean() {
	m.mu.Lock()
	defer m.mu.Unlock()
	limit := m.now().Add(-m.retention)
	h := Version(0) // not m.dropped: losing the log early must not shorten what can be read
	for _, r := range m.log {
		if r.At.After(limit) {
			break
		}
		h = r.Version
	}
	m.trim(h)
	m.tuples.Clean(h)
	n := 0
	for ; n < len(m.emptied) && m.emptied[n].at <= h; n++ {
		if o := m.emptied[n].object; m.changed[o].tuples == 0 && m.changed[o].last <= h {
			delete(m.changed, o)
		}
	}
	clear(m.emptied[:n])
	m.emptied = m.emptied[n:]
}

// TrimLog drops the log records up to version v, as if the log had been lost
// or kept for too short a time. The tuples stay.
func (m *Main) TrimLog(v Version) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.trim(v)
}

func (m *Main) trim(v Version) {
	if v = min(v, m.tuples.Head()); v > m.dropped {
		m.log = append([]Record(nil), m.log[v-m.dropped:]...)
		m.dropped = v
	}
}

// LogLen returns how many records the log holds.
func (m *Main) LogLen() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.log)
}
