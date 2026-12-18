// The due index answers the scheduler's one hot question, many times a
// second: which jobs are due now? Three implementations, measured against
// each other in the load test (internal/sim/index.go):
//
//   - ScanIndex looks at every job on every tick. Simple, and fine for a few
//     thousand jobs; with 100,000 jobs and a 1 s tick it reads 8.6 billion
//     rows a day to find about 400,000 due ones.
//   - HeapIndex keeps a min-heap by due time and walks only the part of the
//     heap that is due. Cheap per tick, but it is an in-memory structure:
//     it has to be rebuilt from the database whenever a node takes over a
//     partition.
//   - BucketIndex groups jobs by the minute they are due, which is exactly
//     what a table due_index(partition, minute, job_id) with that primary
//     key gives you in a database: "WHERE partition = ? AND minute <= ?" is
//     an index range scan, and moving a job is a delete plus an insert. A
//     tick reads the due buckets only (plus the not-yet-due rest of the
//     current minute).
//
// A hierarchical timing wheel (Kafka's purgatory, Netty's HashedWheelTimer)
// is the in-memory cousin of the bucket index with several bucket sizes; the
// README compares them.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"sort"
	"time"
)

// DueEntry is one job and the time it is due.
type DueEntry struct {
	JobID string
	Due   time.Time
}

// DueIndex finds due jobs. Due does not remove entries: the scheduler moves
// a job with Set after it commits the fire, so a crash between the read and
// the commit loses nothing.
type DueIndex interface {
	Set(jobID string, due time.Time)
	Remove(jobID string)
	Due(now time.Time, limit int) []DueEntry
	Len() int
	// Examined counts the entries (and buckets) every Due call looked at,
	// the cost model the load test compares.
	Examined() uint64
}

func sortEntries(out []DueEntry, limit int) []DueEntry {
	sort.Slice(out, func(i, j int) bool {
		if !out[i].Due.Equal(out[j].Due) {
			return out[i].Due.Before(out[j].Due)
		}
		return out[i].JobID < out[j].JobID
	})
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out
}

// ---------------------------------------------------------------------------
// ScanIndex: look at everything.
// ---------------------------------------------------------------------------

// ScanIndex is the naive index: a map scanned in full on every call.
type ScanIndex struct {
	due      map[string]time.Time
	examined uint64
}

// NewScanIndex returns an empty ScanIndex.
func NewScanIndex() *ScanIndex { return &ScanIndex{due: map[string]time.Time{}} }

func (x *ScanIndex) Set(id string, due time.Time) { x.due[id] = due }
func (x *ScanIndex) Remove(id string)             { delete(x.due, id) }
func (x *ScanIndex) Len() int                     { return len(x.due) }
func (x *ScanIndex) Examined() uint64             { return x.examined }

func (x *ScanIndex) Due(now time.Time, limit int) []DueEntry {
	var out []DueEntry
	for id, d := range x.due {
		x.examined++
		if !d.After(now) {
			out = append(out, DueEntry{id, d})
		}
	}
	return sortEntries(out, limit)
}

// ---------------------------------------------------------------------------
// HeapIndex: an indexed min-heap.
// ---------------------------------------------------------------------------

// HeapIndex is a min-heap by due time with a position map, so Set and
// Remove are O(log n) and Due visits only the due part of the heap.
type HeapIndex struct {
	items    []DueEntry
	pos      map[string]int
	examined uint64
}

// NewHeapIndex returns an empty HeapIndex.
func NewHeapIndex() *HeapIndex { return &HeapIndex{pos: map[string]int{}} }

func (x *HeapIndex) Len() int         { return len(x.items) }
func (x *HeapIndex) Examined() uint64 { return x.examined }

func (x *HeapIndex) lessAt(i, j int) bool {
	a, b := x.items[i], x.items[j]
	if !a.Due.Equal(b.Due) {
		return a.Due.Before(b.Due)
	}
	return a.JobID < b.JobID
}

func (x *HeapIndex) swap(i, j int) {
	x.items[i], x.items[j] = x.items[j], x.items[i]
	x.pos[x.items[i].JobID] = i
	x.pos[x.items[j].JobID] = j
}

func (x *HeapIndex) up(i int) {
	for i > 0 {
		p := (i - 1) / 2
		if !x.lessAt(i, p) {
			return
		}
		x.swap(i, p)
		i = p
	}
}

func (x *HeapIndex) down(i int) {
	n := len(x.items)
	for {
		l, small := 2*i+1, i
		if l < n && x.lessAt(l, small) {
			small = l
		}
		if r := l + 1; r < n && x.lessAt(r, small) {
			small = r
		}
		if small == i {
			return
		}
		x.swap(i, small)
		i = small
	}
}

func (x *HeapIndex) Set(id string, due time.Time) {
	if i, ok := x.pos[id]; ok {
		x.items[i].Due = due
		x.up(i)
		x.down(x.pos[id])
		return
	}
	x.items = append(x.items, DueEntry{id, due})
	x.pos[id] = len(x.items) - 1
	x.up(len(x.items) - 1)
}

func (x *HeapIndex) Remove(id string) {
	i, ok := x.pos[id]
	if !ok {
		return
	}
	last := len(x.items) - 1
	x.swap(i, last)
	x.items = x.items[:last]
	delete(x.pos, id)
	if i < last {
		x.up(i)
		x.down(i)
	}
}

func (x *HeapIndex) Due(now time.Time, limit int) []DueEntry {
	var out []DueEntry
	stack := []int{0}
	for len(stack) > 0 {
		i := stack[len(stack)-1]
		stack = stack[:len(stack)-1]
		if i >= len(x.items) {
			continue
		}
		x.examined++
		if x.items[i].Due.After(now) {
			continue // the heap property: nothing below is due either
		}
		out = append(out, x.items[i])
		stack = append(stack, 2*i+1, 2*i+2)
	}
	return sortEntries(out, limit)
}

// ---------------------------------------------------------------------------
// BucketIndex: jobs grouped by due minute.
// ---------------------------------------------------------------------------

// BucketIndex groups jobs into buckets of Width (one minute by default),
// like a due_index(partition, bucket, job_id) table.
type BucketIndex struct {
	Width    time.Duration
	buckets  map[int64]map[string]time.Time
	keys     []int64 // sorted keys of non-empty buckets
	where    map[string]int64
	examined uint64
}

// NewBucketIndex returns an index with buckets of width (0 means 1 minute).
func NewBucketIndex(width time.Duration) *BucketIndex {
	if width <= 0 {
		width = time.Minute
	}
	return &BucketIndex{Width: width, buckets: map[int64]map[string]time.Time{}, where: map[string]int64{}}
}

func (x *BucketIndex) bucketOf(t time.Time) int64 {
	n := t.UnixNano()
	w := int64(x.Width)
	if n < 0 {
		return (n - w + 1) / w
	}
	return n / w
}

func (x *BucketIndex) Len() int         { return len(x.where) }
func (x *BucketIndex) Examined() uint64 { return x.examined }

// Buckets returns the number of non-empty buckets.
func (x *BucketIndex) Buckets() int { return len(x.keys) }

func (x *BucketIndex) Set(id string, due time.Time) {
	x.Remove(id)
	k := x.bucketOf(due)
	b := x.buckets[k]
	if b == nil {
		b = map[string]time.Time{}
		x.buckets[k] = b
		i := sort.Search(len(x.keys), func(i int) bool { return x.keys[i] >= k })
		x.keys = append(x.keys, 0)
		copy(x.keys[i+1:], x.keys[i:])
		x.keys[i] = k
	}
	b[id] = due
	x.where[id] = k
}

func (x *BucketIndex) Remove(id string) {
	k, ok := x.where[id]
	if !ok {
		return
	}
	delete(x.where, id)
	b := x.buckets[k]
	delete(b, id)
	if len(b) == 0 {
		delete(x.buckets, k)
		i := sort.Search(len(x.keys), func(i int) bool { return x.keys[i] >= k })
		x.keys = append(x.keys[:i], x.keys[i+1:]...)
	}
}

func (x *BucketIndex) Due(now time.Time, limit int) []DueEntry {
	var out []DueEntry
	nowKey := x.bucketOf(now)
	for _, k := range x.keys {
		if k > nowKey {
			break
		}
		x.examined++ // the bucket itself
		for id, d := range x.buckets[k] {
			x.examined++
			if !d.After(now) {
				out = append(out, DueEntry{id, d})
			}
		}
		if limit > 0 && k < nowKey && len(out) >= limit {
			break // older buckets are all due; enough for this tick
		}
	}
	return sortEntries(out, limit)
}
