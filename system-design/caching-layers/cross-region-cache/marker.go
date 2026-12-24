// Remote markers: a region's notes that say "a write to this key went to
// the main region and our replica may not have it yet". A read that misses
// the cache and finds a marker goes to the main region instead.
//
// A marker is not a cache entry. Losing a cache entry costs a database
// read; losing a marker costs a wrong answer. So markers are never evicted,
// and a marker is cleared only when the replica has applied the write it
// stands for, not when just any delete for the key comes past.
//
// Author: Animesh Kumar Dubey

package crossregion

import "time"

// mark is the state of one key's marker.
type mark struct {
	pending map[int64]time.Time // writes on their way to the main region -> when to give up on them
	want    int64               // the replica must have applied this position
}

// Markers is one region's marker pool. It has no lock of its own: Region
// guards it.
type Markers struct {
	pendingTTL time.Duration
	unsafe     bool
	ids        int64
	marks      map[string]*mark
}

// NewMarkers creates an empty pool. A write whose outcome is never reported
// (its server crashed) keeps the marker for pendingTTL. unsafe clears a
// marker on any replicated delete of its key, the simple scheme that two
// writers on one key break; it exists to show that bug.
func NewMarkers(pendingTTL time.Duration, unsafe bool) *Markers {
	return &Markers{pendingTTL: pendingTTL, unsafe: unsafe, marks: map[string]*mark{}}
}

// Begin sets the marker before the write leaves for the main region, so
// there is no moment at which the row has changed and the marker is missing.
func (m *Markers) Begin(key string, now time.Time) int64 {
	k := m.marks[key]
	if k == nil {
		k = &mark{pending: map[int64]time.Time{}}
		m.marks[key] = k
	}
	m.ids++
	k.pending[m.ids] = now.Add(m.pendingTTL)
	return m.ids
}

// Commit records that write id committed at pos. If the replica, now at
// replicaPos, does not have it yet, the marker waits until it does. (The
// stream can also be faster than the answer to the writer; then there is
// nothing to wait for.)
func (m *Markers) Commit(key string, id, pos, replicaPos int64) {
	k := m.marks[key]
	if k == nil {
		return // the pool was lost, or unsafe mode cleared the marker too early
	}
	delete(k.pending, id)
	if pos > replicaPos {
		k.want = max(k.want, pos)
	}
	m.dropIfDone(key, k)
}

// Abort drops write id, which is known never to have reached the database.
func (m *Markers) Abort(key string, id int64) {
	if k := m.marks[key]; k != nil {
		delete(k.pending, id)
		m.dropIfDone(key, k)
	}
}

// Applied is called after the replica has applied the write of key at pos.
func (m *Markers) Applied(key string, pos int64) {
	k := m.marks[key]
	if k == nil {
		return
	}
	if m.unsafe {
		delete(m.marks, key)
		return
	}
	if k.want <= pos {
		k.want = 0
	}
	m.dropIfDone(key, k)
}

// Has reports whether key has a marker: a write that the replica does not
// have, or one whose outcome is not known yet.
func (m *Markers) Has(key string, now time.Time) bool {
	k := m.marks[key]
	if k == nil {
		return false
	}
	for id, until := range k.pending {
		if !now.Before(until) {
			delete(k.pending, id)
		}
	}
	m.dropIfDone(key, k)
	return m.marks[key] != nil
}

// Want returns the position the replica must reach before key may be read
// from it, or 0. A value read below that position must not be cached either.
func (m *Markers) Want(key string) int64 {
	if k := m.marks[key]; k != nil {
		return k.want
	}
	return 0
}

// Lose empties the pool, as when its node dies, and returns how many
// markers were lost.
func (m *Markers) Lose() int {
	n := len(m.marks)
	clear(m.marks)
	return n
}

// Len returns the number of markers.
func (m *Markers) Len() int { return len(m.marks) }

func (m *Markers) dropIfDone(key string, k *mark) {
	if len(k.pending) == 0 && k.want == 0 {
		delete(m.marks, key)
	}
}
