// Spill to disk: a small queue in memory and, when it is full, an
// append-only log on disk with a cap. Memory stays bounded, a burst larger
// than memory is absorbed without loss as long as it fits on disk, and only
// past the disk cap are messages dropped.
//
// Order is the subtle part. Once anything is on disk, every new message
// must go to disk too, even if memory has room again, or a new message
// overtakes older ones that are still waiting on disk
// (TestRegression_SpillQueueDoesNotLetNewMessagesOvertakeSpilledOnes).
// Memory is refilled from the head of the disk log, so the whole queue is
// one FIFO: memory part first, then the disk part.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sync"
)

// SpillStore is the disk part of a SpillQueue: an append-only FIFO log.
type SpillStore interface {
	Append(m Message) error
	Pop() (Message, error) // io.EOF when empty
	Len() int
	Bytes() int64 // bytes currently on disk
	Close() error
}

// MemStore models the disk in memory (for tests and the simulation): it
// counts the bytes a log would hold but keeps the messages in a slice.
type MemStore struct {
	d     deque[Message]
	bytes int64
}

// NewMemStore returns an empty modelled disk log.
func NewMemStore() *MemStore { return &MemStore{} }

func (s *MemStore) Append(m Message) error {
	s.d.pushBack(m)
	s.bytes += MessageBytes
	return nil
}

func (s *MemStore) Pop() (Message, error) {
	if s.d.len() == 0 {
		return Message{}, io.EOF
	}
	s.bytes -= MessageBytes
	return s.d.popFront(), nil
}

func (s *MemStore) Len() int     { return s.d.len() }
func (s *MemStore) Bytes() int64 { return s.bytes }
func (s *MemStore) Close() error { return nil }

// FileStore is a real append-only log in one file: each record is a 4-byte
// length followed by the message as JSON. Reads move a read offset; when
// the log is empty again the file is truncated, so a drained spill takes
// no disk space.
type FileStore struct {
	f        *os.File
	readOff  int64
	writeOff int64
	n        int
}

// NewFileStore creates (or truncates) the log file dir/name.
func NewFileStore(dir, name string) (*FileStore, error) {
	f, err := os.OpenFile(filepath.Join(dir, name), os.O_CREATE|os.O_RDWR|os.O_TRUNC, 0o644)
	if err != nil {
		return nil, err
	}
	return &FileStore{f: f}, nil
}

func (s *FileStore) Append(m Message) error {
	body, err := json.Marshal(m)
	if err != nil {
		return err
	}
	rec := make([]byte, 4+len(body))
	binary.BigEndian.PutUint32(rec, uint32(len(body)))
	copy(rec[4:], body)
	if _, err := s.f.WriteAt(rec, s.writeOff); err != nil {
		return err
	}
	s.writeOff += int64(len(rec))
	s.n++
	return nil
}

func (s *FileStore) Pop() (Message, error) {
	if s.n == 0 {
		return Message{}, io.EOF
	}
	var hdr [4]byte
	if _, err := s.f.ReadAt(hdr[:], s.readOff); err != nil {
		return Message{}, fmt.Errorf("spill log header at %d: %w", s.readOff, err)
	}
	body := make([]byte, binary.BigEndian.Uint32(hdr[:]))
	if _, err := s.f.ReadAt(body, s.readOff+4); err != nil {
		return Message{}, fmt.Errorf("spill log record at %d: %w", s.readOff, err)
	}
	var m Message
	if err := json.Unmarshal(body, &m); err != nil {
		return Message{}, err
	}
	s.readOff += 4 + int64(len(body))
	s.n--
	if s.n == 0 {
		s.readOff, s.writeOff = 0, 0
		if err := s.f.Truncate(0); err != nil {
			return m, err
		}
	}
	return m, nil
}

func (s *FileStore) Len() int     { return s.n }
func (s *FileStore) Bytes() int64 { return s.writeOff - s.readOff }
func (s *FileStore) Close() error { return s.f.Close() }

// SpillStats counts what a SpillQueue did.
type SpillStats struct {
	MemCapacity   int    `json:"mem_capacity"`
	DiskCapacity  int    `json:"disk_capacity"`
	MemDepth      int    `json:"mem_depth"`
	DiskDepth     int    `json:"disk_depth"`
	PeakMem       int    `json:"peak_mem"`
	PeakDisk      int    `json:"peak_disk"`
	Accepted      uint64 `json:"accepted"`
	Spilled       uint64 `json:"spilled"` // accepted onto disk
	DroppedNewest uint64 `json:"dropped_newest"`
	Taken         uint64 `json:"taken"`
	DiskErrors    uint64 `json:"disk_errors"`
}

// SpillQueue keeps up to memCap messages in memory and up to diskCap more
// in a SpillStore; past both it drops the newest. Safe for concurrent use.
type SpillQueue struct {
	mu      sync.Mutex
	mem     deque[Message]
	store   SpillStore
	memCap  int
	diskCap int
	stats   SpillStats
	changed chan struct{}
}

// NewSpillQueue builds a spill queue over store.
func NewSpillQueue(memCap, diskCap int, store SpillStore) *SpillQueue {
	if memCap <= 0 {
		panic("backpressure: spill queue needs a memory capacity")
	}
	return &SpillQueue{store: store, memCap: memCap, diskCap: diskCap, changed: make(chan struct{}),
		stats: SpillStats{MemCapacity: memCap, DiskCapacity: diskCap}}
}

func (q *SpillQueue) notify() {
	close(q.changed)
	q.changed = make(chan struct{})
}

// Offer adds m to memory, or to disk once memory is full or anything is
// already on disk, or drops it past the disk cap. It never waits.
func (q *SpillQueue) Offer(m Message) (OfferResult, Message) {
	q.mu.Lock()
	defer q.mu.Unlock()
	switch {
	case q.store.Len() == 0 && q.mem.len() < q.memCap:
		q.mem.pushBack(m)
		if n := q.mem.len(); n > q.stats.PeakMem {
			q.stats.PeakMem = n
		}
	case q.store.Len() < q.diskCap:
		if err := q.store.Append(m); err != nil {
			q.stats.DiskErrors++
			q.stats.DroppedNewest++
			return DroppedNewest, Message{}
		}
		q.stats.Spilled++
		if n := q.store.Len(); n > q.stats.PeakDisk {
			q.stats.PeakDisk = n
		}
	default:
		q.stats.DroppedNewest++
		return DroppedNewest, Message{}
	}
	q.stats.Accepted++
	q.notify()
	return Accepted, Message{}
}

// Poll removes the oldest message: from memory, refilling memory from the
// head of the disk log so the next message is always the oldest one.
func (q *SpillQueue) Poll() (Message, bool) {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.pollLocked()
}

func (q *SpillQueue) pollLocked() (Message, bool) {
	var m Message
	switch {
	case q.mem.len() > 0:
		m = q.mem.popFront()
	case q.store.Len() > 0:
		var err error
		if m, err = q.store.Pop(); err != nil {
			q.stats.DiskErrors++
			return Message{}, false
		}
	default:
		return Message{}, false
	}
	for q.mem.len() < q.memCap && q.store.Len() > 0 {
		next, err := q.store.Pop()
		if err != nil {
			q.stats.DiskErrors++
			break
		}
		q.mem.pushBack(next)
	}
	q.stats.Taken++
	q.notify()
	return m, true
}

// Take waits for a message or for ctx to end.
func (q *SpillQueue) Take(ctx context.Context) (Message, error) {
	for {
		q.mu.Lock()
		if m, ok := q.pollLocked(); ok {
			q.mu.Unlock()
			return m, nil
		}
		ch := q.changed
		q.mu.Unlock()
		select {
		case <-ch:
		case <-ctx.Done():
			return Message{}, ctx.Err()
		}
	}
}

// Len is every queued message, memory and disk.
func (q *SpillQueue) Len() int {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.mem.len() + q.store.Len()
}

// MemLen is the messages held in memory.
func (q *SpillQueue) MemLen() int {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.mem.len()
}

// Stats returns a copy of the counters.
func (q *SpillQueue) Stats() SpillStats {
	q.mu.Lock()
	defer q.mu.Unlock()
	s := q.stats
	s.MemDepth, s.DiskDepth = q.mem.len(), q.store.Len()
	return s
}

// DiskBytes is what the disk log holds now.
func (q *SpillQueue) DiskBytes() int64 {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.store.Bytes()
}

// Close closes the store.
func (q *SpillQueue) Close() error { return q.store.Close() }
