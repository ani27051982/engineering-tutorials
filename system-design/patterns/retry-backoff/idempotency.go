// What retries do to consistency.
//
// A client that retries gives at-least-once delivery: if the first try
// reached the server and only the answer was lost, the server sees the
// request twice. Two server-side tools turn that into an exactly-once
// effect:
//
//   - IdempotencyStore: the server remembers the result of each
//     Idempotency-Key and answers a retry with the stored result instead of
//     doing the work again (Stripe's API works this way).
//   - VersionedStore: a write says which version it expects (If-Match), so
//     a delayed retry of an old write cannot overwrite a newer one. An
//     idempotent PUT is safe to repeat on its own, but not after someone
//     else wrote in between.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"container/list"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"sync"
	"time"
)

// StoredResponse is what the server answered the first time.
type StoredResponse struct {
	Status int
	Body   string
	// Fingerprint of the request body: the same key with another body is a
	// client bug, answered with 422 instead of the stored result.
	Fingerprint string
}

// ErrKeyReused means an Idempotency-Key came back with a different body.
var ErrKeyReused = errors.New("idempotency key reused with a different request")

// ErrStoreFull means the store holds MaxKeys keys that are not expired yet.
var ErrStoreFull = errors.New("idempotency store is full")

// IdempotencyStore remembers one response per key. A real one lives in a
// database with a TTL (Stripe keeps keys for 24 hours) and is partitioned by
// key like any other table; this one is in memory, so a restart forgets
// every key, and it does not know who sent a key.
type IdempotencyStore struct {
	// TTL is how long a key is kept after its last use, MaxKeys how many are
	// kept at once and Now the clock. Set them before the first Do.
	TTL     time.Duration
	MaxKeys int
	Now     func() time.Time

	mu       sync.Mutex
	m        map[string]*list.Element // of *storedKey
	byUse    *list.List               // least recently used first, so expired keys are at the front
	inFlight map[string]chan struct{}
}

type storedKey struct {
	key  string
	resp StoredResponse
	used time.Time
}

// NewIdempotencyStore creates an empty store for 100,000 keys, kept for 24
// hours after their last use.
func NewIdempotencyStore() *IdempotencyStore {
	return &IdempotencyStore{TTL: 24 * time.Hour, MaxKeys: 100_000, Now: time.Now,
		m: map[string]*list.Element{}, byUse: list.New(), inFlight: map[string]chan struct{}{}}
}

// Fingerprint hashes a request body.
func Fingerprint(body []byte) string {
	sum := sha256.Sum256(body)
	return hex.EncodeToString(sum[:8])
}

// Do runs work once per key. A later call with the same key gets the
// stored response (replayed = true) without running work; a concurrent
// call waits for the first one to finish. A call with the same key and a
// different body gets ErrKeyReused. A new key gets ErrStoreFull while the
// store is full: dropping a key that is still valid instead would let a
// retry with that key do the work twice.
func (s *IdempotencyStore) Do(key string, body []byte, work func() StoredResponse) (resp StoredResponse, replayed bool, err error) {
	fp := Fingerprint(body)
	for {
		s.mu.Lock()
		now := s.Now()
		s.expire(now)
		if e, ok := s.m[key]; ok {
			k := e.Value.(*storedKey)
			r := k.resp
			if r.Fingerprint == fp {
				k.used = now
				s.byUse.MoveToBack(e)
			}
			s.mu.Unlock()
			if r.Fingerprint != fp {
				return StoredResponse{}, false, ErrKeyReused
			}
			return r, true, nil
		}
		if wait, busy := s.inFlight[key]; busy {
			s.mu.Unlock()
			<-wait
			continue
		}
		if len(s.m)+len(s.inFlight) >= s.MaxKeys {
			s.mu.Unlock()
			return StoredResponse{}, false, ErrStoreFull
		}
		done := make(chan struct{})
		s.inFlight[key] = done
		s.mu.Unlock()
		return s.run(key, fp, done, work), false, nil
	}
}

// run does the work and stores its response. If work panics, nothing is
// stored, but the key is released all the same: otherwise every retry with
// it would wait for ever.
func (s *IdempotencyStore) run(key, fp string, done chan struct{}, work func() StoredResponse) (r StoredResponse) {
	finished := false
	defer func() {
		s.mu.Lock()
		if finished {
			s.m[key] = s.byUse.PushBack(&storedKey{key: key, resp: r, used: s.Now()})
		}
		delete(s.inFlight, key)
		s.mu.Unlock()
		close(done)
	}()
	r = work()
	r.Fingerprint = fp
	finished = true
	return r
}

// expire drops the keys not used for TTL. The caller holds the lock.
func (s *IdempotencyStore) expire(now time.Time) {
	for e := s.byUse.Front(); e != nil && now.Sub(e.Value.(*storedKey).used) >= s.TTL; e = s.byUse.Front() {
		delete(s.m, e.Value.(*storedKey).key)
		s.byUse.Remove(e)
	}
}

// Len returns the number of stored keys.
func (s *IdempotencyStore) Len() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.m)
}

// ErrVersionMismatch means a conditional write expected another version.
var ErrVersionMismatch = errors.New("version mismatch")

// VersionedStore is a key-value store whose writes can be conditional on
// the current version (compare-and-set), like an HTTP PUT with If-Match.
type VersionedStore struct {
	mu sync.Mutex
	m  map[string]versioned
}

type versioned struct {
	value   string
	version int64
}

// NewVersionedStore creates an empty store.
func NewVersionedStore() *VersionedStore { return &VersionedStore{m: map[string]versioned{}} }

// Get returns the value and its version (0 if absent).
func (s *VersionedStore) Get(key string) (string, int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v := s.m[key]
	return v.value, v.version
}

// Put writes unconditionally (last writer wins) and returns the new version.
func (s *VersionedStore) Put(key, value string) int64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	v := s.m[key]
	v.value, v.version = value, v.version+1
	s.m[key] = v
	return v.version
}

// PutIf writes only if the current version is expected. A repeat of a
// write that already succeeded also fails, so the caller re-reads and finds
// its own value: retries of a conditional write are safe.
func (s *VersionedStore) PutIf(key, value string, expected int64) (int64, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v := s.m[key]
	if v.version != expected {
		return v.version, ErrVersionMismatch
	}
	v.value, v.version = value, v.version+1
	s.m[key] = v
	return v.version, nil
}
