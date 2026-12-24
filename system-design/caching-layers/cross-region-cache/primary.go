// The main database: the only place that accepts writes. Every write gets
// the next position in one commit log, and that position is also the row's
// version, so "how new is this copy" is one integer everywhere else in the
// lesson: in replicas, cache entries, remote markers and freshness tokens.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"sync"
	"time"
)

// Row is one database row. Version is the log position of its last write;
// 0 means that the row does not exist.
type Row struct {
	Key     string
	Value   string
	Version int64
}

// Change is one record of the commit log. The same record carries the row
// change and names the cache key to delete, which is what keeps the two in
// the same order in every region.
type Change struct {
	Pos   int64
	Key   string
	Value string
	At    time.Time // commit time in the main region
}

// Main is the main (write) region's database with its commit log. It is
// safe for concurrent use.
type Main struct {
	mu   sync.Mutex
	rows map[string]Row
	log  []Change // the records after base
	base int64    // position of the last record trimmed from log
	pos  int64    // position of the last commit
}

// NewMain creates an empty main database.
func NewMain() *Main { return &Main{rows: map[string]Row{}} }

// Write commits value for key at now and returns the log record.
func (m *Main) Write(key, value string, now time.Time) Change {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.pos++
	c := Change{Pos: m.pos, Key: key, Value: value, At: now}
	m.rows[key] = Row{Key: key, Value: value, Version: c.Pos}
	m.log = append(m.log, c)
	return c
}

// Read returns the row and the log position it was read at. A missing row
// has Version 0 and is still an answer "as of" that position.
func (m *Main) Read(key string) (Row, int64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.rows[key], m.pos
}

// Pos returns the position of the last commit.
func (m *Main) Pos() int64 {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.pos
}

// Next returns the first record after position after, if there is one.
func (m *Main) Next(after int64) (Change, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if after >= m.pos {
		return Change{}, false
	}
	return m.log[after-m.base], true
}

// Snapshot copies every row together with the position the copy is valid
// at. A new region starts from it and then follows the log.
func (m *Main) Snapshot() (map[string]Row, int64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	rows := make(map[string]Row, len(m.rows))
	for k, r := range m.rows {
		rows[k] = r
	}
	return rows, m.pos
}

// Trim forgets the log records up to and including pos. The caller passes
// the position of the slowest region, so no region ever misses a record.
func (m *Main) Trim(pos int64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if n := pos - m.base; n > 0 {
		m.log = append([]Change(nil), m.log[n:]...)
		m.base = pos
	}
}

// LogLen returns how many records the log still holds.
func (m *Main) LogLen() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.log)
}

// Replica is a region's read-only copy of the main database. It applies
// the log in order, so it equals the main database as of Pos. It has no
// lock of its own: Region guards it.
type Replica struct {
	rows map[string]Row
	pos  int64
}

// NewReplica starts a replica from a snapshot.
func NewReplica(rows map[string]Row, pos int64) *Replica { return &Replica{rows: rows, pos: pos} }

// Read returns the row and the position the replica has applied.
func (r *Replica) Read(key string) (Row, int64) { return r.rows[key], r.pos }

// Pos returns the position the replica has applied.
func (r *Replica) Pos() int64 { return r.pos }

// Apply applies one log record.
func (r *Replica) Apply(c Change) {
	r.rows[c.Key] = Row{Key: c.Key, Value: c.Value, Version: c.Pos}
	r.pos = c.Pos
}

// Copy is what a region reads locally: its replica, or the main database
// itself in the main region.
type Copy interface {
	Read(key string) (Row, int64)
	Pos() int64
}
