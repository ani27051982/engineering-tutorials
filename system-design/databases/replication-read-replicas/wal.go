// The write-ahead log and the in-memory storage engine.
//
// Every change is a Record appended to the WAL before it is applied. A
// record's LSN (log sequence number) is the byte offset of its end, like a
// PostgreSQL LSN, so "how far behind is this replica" is a subtraction in
// bytes. Each record also carries the epoch of the primary that wrote it
// (the PostgreSQL timeline, the MySQL GTID source) and the value it
// replaced (a before image), so a node whose WAL forked from the new
// primary's can undo its divergent tail (rewind) instead of being cloned.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"sort"
	"time"
)

// RecordHeaderBytes is the fixed size of a record on disk and on the wire
// (LSN, epoch, lengths, commit time, checksum), on top of key and value.
const RecordHeaderBytes = 32

// ErrWALRecycled means the WAL no longer holds the records a replica asks
// for: they were removed by the retention limit, so the replica needs a
// snapshot (base backup) first.
var ErrWALRecycled = errors.New("repl: requested WAL was already recycled")

// Record is one change in the WAL.
type Record struct {
	Start     uint64    // byte offset of the first byte of the record
	LSN       uint64    // byte offset just past the record (its end)
	Epoch     uint64    // epoch (term, timeline) of the primary that wrote it
	Key       string    //
	Value     string    //
	Committed time.Time // when the primary flushed it (the commit time)
	// The before image: the version this record replaced, used to undo a
	// divergent tail on rewind.
	PrevValue string
	PrevLSN   uint64
	PrevEpoch uint64
	PrevFound bool
	// Acked is set on the primary's own copy when the client was told the
	// write committed. Only used to count acknowledged writes lost on rewind.
	Acked bool
}

// Size is the number of bytes the record takes in the WAL and on the wire.
func (r Record) Size() uint64 { return recordSize(r.Key, r.Value) }

func recordSize(key, value string) uint64 {
	return uint64(RecordHeaderBytes + len(key) + len(value))
}

// WAL is an append-only log with a retention limit in bytes.
type WAL struct {
	recs   []Record
	start  uint64 // LSN before the first retained record (records with Start >= start are here)
	before uint64 // epoch of the record that ended at start (it is gone; the handshake still needs its epoch)
	end    uint64 // LSN of the last record (the tip)
	retain uint64 // bytes to keep; 0 keeps everything
}

// NewWAL returns an empty WAL that keeps retain bytes (0: unlimited).
func NewWAL(retain uint64) *WAL { return &WAL{retain: retain} }

// Start returns the oldest LSN a reader can still start from.
func (w *WAL) Start() uint64 { return w.start }

// End returns the LSN of the newest record.
func (w *WAL) End() uint64 { return w.end }

// RetainedBytes returns end - start.
func (w *WAL) RetainedBytes() uint64 { return w.end - w.start }

// Len returns the number of retained records.
func (w *WAL) Len() int { return len(w.recs) }

// Append adds records; each must start where the WAL ends.
func (w *WAL) Append(rs ...Record) {
	for _, r := range rs {
		if r.Start != w.end {
			panic("repl: WAL append out of order")
		}
		w.recs = append(w.recs, r)
		w.end = r.LSN
	}
}

// From returns every record after lsn (records with LSN > lsn), at most max
// of them (0: all). It fails with ErrWALRecycled if lsn is older than the
// oldest retained byte. The slice is a view: copy it to keep it past the
// next change of the WAL.
func (w *WAL) From(lsn uint64, max int) ([]Record, error) {
	if lsn < w.start {
		return nil, ErrWALRecycled
	}
	i := sort.Search(len(w.recs), func(i int) bool { return w.recs[i].LSN > lsn })
	out := w.recs[i:]
	if max > 0 && len(out) > max {
		out = out[:max]
	}
	return out, nil
}

// At returns the record that ends at lsn.
func (w *WAL) At(lsn uint64) (Record, bool) {
	i := sort.Search(len(w.recs), func(i int) bool { return w.recs[i].LSN >= lsn })
	if i < len(w.recs) && w.recs[i].LSN == lsn {
		return w.recs[i], true
	}
	return Record{}, false
}

// LastEpoch returns the epoch of the newest record, also when that record
// was already removed or the WAL starts at a snapshot.
func (w *WAL) LastEpoch() uint64 {
	if n := len(w.recs); n > 0 {
		return w.recs[n-1].Epoch
	}
	return w.before
}

// CommitTimeAfter returns the commit time of the first record after lsn,
// which is how old the oldest change a reader at lsn has not seen is.
func (w *WAL) CommitTimeAfter(lsn uint64) (time.Time, bool) {
	i := sort.Search(len(w.recs), func(i int) bool { return w.recs[i].LSN > lsn })
	if i < len(w.recs) {
		return w.recs[i].Committed, true
	}
	return time.Time{}, false
}

// MarkAcked flags the record ending at lsn as acknowledged to the client.
func (w *WAL) MarkAcked(lsn uint64) {
	i := sort.Search(len(w.recs), func(i int) bool { return w.recs[i].LSN >= lsn })
	if i < len(w.recs) && w.recs[i].LSN == lsn {
		w.recs[i].Acked = true
	}
}

// Trim removes the oldest records while more than the retention limit is
// kept, but never a record after keep (the node itself still needs it, for
// example to apply it). It returns the bytes removed.
func (w *WAL) Trim(keep uint64) uint64 {
	if w.retain == 0 {
		return 0
	}
	n := 0
	from := w.start
	for n < len(w.recs) && w.end-w.recs[n].Start > w.retain && w.recs[n].LSN <= keep {
		w.start, w.before = w.recs[n].LSN, w.recs[n].Epoch
		n++
	}
	// Drop the front without copying the rest: a full WAL is trimmed after
	// every flush. The next append that needs room copies what is left.
	clear(w.recs[:n])
	w.recs = w.recs[n:]
	return w.start - from
}

// TruncateAfter removes and returns every record after lsn (newest last).
// Used by rewind.
func (w *WAL) TruncateAfter(lsn uint64) []Record {
	i := sort.Search(len(w.recs), func(i int) bool { return w.recs[i].LSN > lsn })
	cut := append([]Record(nil), w.recs[i:]...)
	w.recs = w.recs[:i]
	if lsn < w.end {
		w.end = lsn
	}
	if w.start > w.end {
		w.start = w.end
	}
	return cut
}

// Reset empties the WAL so the next record starts at lsn (after a snapshot).
func (w *WAL) Reset(lsn uint64) {
	w.recs = nil
	w.start, w.end = lsn, lsn
}

// Version is the value of a key as of the record that wrote it.
type Version struct {
	Value string `json:"value"`
	LSN   uint64 `json:"lsn"`
	Epoch uint64 `json:"epoch"`
}

// Engine is the in-memory table a node serves reads from.
type Engine struct {
	data    map[string]Version
	applied uint64 // LSN of the last applied record
	bytes   uint64 // approximate data size (keys, values, 16 bytes per row)
}

// NewEngine returns an empty engine.
func NewEngine() *Engine { return &Engine{data: map[string]Version{}} }

// Applied returns the LSN of the last applied record.
func (e *Engine) Applied() uint64 { return e.applied }

// Rows returns the number of keys.
func (e *Engine) Rows() int { return len(e.data) }

// Bytes returns the approximate size of the data (what a snapshot ships).
func (e *Engine) Bytes() uint64 { return e.bytes }

// Get returns the current version of key.
func (e *Engine) Get(key string) (Version, bool) {
	v, ok := e.data[key]
	return v, ok
}

// Load sets a row without a WAL record (the initial data set every node
// starts with, at LSN 0).
func (e *Engine) Load(key, value string) {
	e.put(key, Version{Value: value})
}

func (e *Engine) put(key string, v Version) {
	if old, ok := e.data[key]; ok {
		e.bytes -= uint64(len(key) + len(old.Value) + 16)
	}
	e.data[key] = v
	e.bytes += uint64(len(key) + len(v.Value) + 16)
}

// Apply applies one record. Records must be applied in LSN order.
func (e *Engine) Apply(r Record) {
	e.put(r.Key, Version{Value: r.Value, LSN: r.LSN, Epoch: r.Epoch})
	e.applied = r.LSN
}

// Undo reverts one applied record using its before image (rewind).
func (e *Engine) Undo(r Record) {
	if cur, ok := e.data[r.Key]; ok && cur.LSN == r.LSN {
		if r.PrevFound {
			e.put(r.Key, Version{Value: r.PrevValue, LSN: r.PrevLSN, Epoch: r.PrevEpoch})
		} else {
			e.bytes -= uint64(len(r.Key) + len(cur.Value) + 16)
			delete(e.data, r.Key)
		}
	}
	if e.applied >= r.LSN {
		e.applied = r.Start
	}
}

// Snapshot is a consistent copy of an engine at one LSN (a base backup).
type Snapshot struct {
	LSN   uint64
	Data  map[string]Version
	Bytes uint64
}

// Snapshot copies the engine.
func (e *Engine) Snapshot() Snapshot {
	m := make(map[string]Version, len(e.data))
	for k, v := range e.data {
		m[k] = v
	}
	return Snapshot{LSN: e.applied, Data: m, Bytes: e.bytes}
}

// Restore replaces the engine's contents with a snapshot.
func (e *Engine) Restore(s Snapshot) {
	e.data = make(map[string]Version, len(s.Data))
	for k, v := range s.Data {
		e.data[k] = v
	}
	e.bytes = s.Bytes
	e.applied = s.LSN
}
