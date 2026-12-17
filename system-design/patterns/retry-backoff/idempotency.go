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
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"sync"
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

// IdempotencyStore remembers one response per key. A real one lives in a
// database with a TTL (Stripe keeps keys for 24 hours) and is partitioned by
// key like any other table; this one is in memory.
type IdempotencyStore struct {
	mu       sync.Mutex
	m        map[string]StoredResponse
	inFlight map[string]chan struct{}
}

// NewIdempotencyStore creates an empty store.
func NewIdempotencyStore() *IdempotencyStore {
	return &IdempotencyStore{m: map[string]StoredResponse{}, inFlight: map[string]chan struct{}{}}
}

// Fingerprint hashes a request body.
func Fingerprint(body []byte) string {
	sum := sha256.Sum256(body)
	return hex.EncodeToString(sum[:8])
}

// Do runs work once per key. A later call with the same key gets the
// stored response (replayed = true) without running work; a concurrent
// call waits for the first one to finish. A call with the same key and a
// different body gets ErrKeyReused.
func (s *IdempotencyStore) Do(key string, body []byte, work func() StoredResponse) (resp StoredResponse, replayed bool, err error) {
	fp := Fingerprint(body)
	for {
		s.mu.Lock()
		if r, ok := s.m[key]; ok {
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
		done := make(chan struct{})
		s.inFlight[key] = done
		s.mu.Unlock()

		r := work()
		r.Fingerprint = fp
		s.mu.Lock()
		s.m[key] = r
		delete(s.inFlight, key)
		s.mu.Unlock()
		close(done)
		return r, false, nil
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
