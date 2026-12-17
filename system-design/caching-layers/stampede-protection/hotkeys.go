// Hot keys, refresh-ahead and warm-up.
//
//   - TopK finds the hottest keys in a stream with bounded memory (the
//     space-saving algorithm of Metwally, Agrawal and El Abbadi).
//   - RefreshDue lists the known hot keys whose soft TTL ends soon, so a
//     background job can recompute them before any request sees a miss.
//   - Warmer loads a list of keys into a cold cache at a limited rate and
//     concurrency (after a deploy of a new cache cluster, or a flush), and
//     Ramp moves traffic to the new cluster gradually.
//   - NearCache is a tiny per-instance cache for the hottest keys, which
//     takes their load off the one shard that owns each of them.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"sort"
	"sync"
	"time"
)

// KeyCount is a key and its estimated count.
type KeyCount struct {
	Key   string `json:"key"`
	Count uint64 `json:"count"`
	Error uint64 `json:"error,omitempty"` // count may be overestimated by at most this
}

// TopK keeps the k most frequent keys of a stream in O(k) memory. A key
// that is not tracked replaces the one with the smallest count and
// inherits that count as its error bound, so every key whose true count is
// above n/k is guaranteed to be in the table. It is safe for concurrent use.
type TopK struct {
	mu     sync.Mutex
	k      int
	counts map[string]*KeyCount
	n      uint64
}

// NewTopK creates a tracker for k keys.
func NewTopK(k int) *TopK {
	if k < 1 {
		k = 1
	}
	return &TopK{k: k, counts: make(map[string]*KeyCount, k)}
}

// Add counts one occurrence of key.
func (t *TopK) Add(key string) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.n++
	if c, ok := t.counts[key]; ok {
		c.Count++
		return
	}
	if len(t.counts) < t.k {
		t.counts[key] = &KeyCount{Key: key, Count: 1}
		return
	}
	var min *KeyCount
	for _, c := range t.counts { // O(k); fine for the few hundred keys a hot-key list needs
		if min == nil || c.Count < min.Count || (c.Count == min.Count && c.Key < min.Key) {
			min = c
		}
	}
	delete(t.counts, min.Key)
	t.counts[key] = &KeyCount{Key: key, Count: min.Count + 1, Error: min.Count}
}

// Top returns up to n keys by estimated count (ties by key).
func (t *TopK) Top(n int) []KeyCount {
	t.mu.Lock()
	defer t.mu.Unlock()
	out := make([]KeyCount, 0, len(t.counts))
	for _, c := range t.counts {
		out = append(out, *c)
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Count != out[j].Count {
			return out[i].Count > out[j].Count
		}
		return out[i].Key < out[j].Key
	})
	if n < len(out) {
		out = out[:n]
	}
	return out
}

// Total returns how many keys were added.
func (t *TopK) Total() uint64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.n
}

// RefreshDue returns the keys among hot whose entry is missing or whose
// soft TTL ends within lead of now, in the order given.
func RefreshDue(s *Store, hot []string, lead time.Duration, now time.Time) []string {
	var due []string
	for _, k := range hot {
		e, ok := s.Peek(k)
		if !ok || !now.Before(e.FreshUntil.Add(-lead)) {
			due = append(due, k)
		}
	}
	return due
}

// Warmer hands out keys to load into a cold cache, hottest first, at most
// Rate per second and MaxConcurrent at a time, so the warm-up itself does
// not become the stampede.
type Warmer struct {
	Keys          []string
	Rate          float64 // keys per second
	MaxConcurrent int

	mu       sync.Mutex
	start    time.Time
	issued   int
	inflight int
	done     int
}

// NewWarmer starts a warm-up of keys at now.
func NewWarmer(keys []string, rate float64, maxConcurrent int, now time.Time) *Warmer {
	return &Warmer{Keys: keys, Rate: rate, MaxConcurrent: maxConcurrent, start: now}
}

// Next returns the next key to load if the rate and concurrency limits
// allow one at now.
func (w *Warmer) Next(now time.Time) (string, bool) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.issued >= len(w.Keys) || (w.MaxConcurrent > 0 && w.inflight >= w.MaxConcurrent) {
		return "", false
	}
	if w.Rate > 0 && float64(w.issued) >= w.Rate*now.Sub(w.start).Seconds()+1e-9 {
		return "", false
	}
	k := w.Keys[w.issued]
	w.issued++
	w.inflight++
	return k, true
}

// NextAt returns when the rate limit allows the next key (zero if the list
// is exhausted).
func (w *Warmer) NextAt() time.Time {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.issued >= len(w.Keys) {
		return time.Time{}
	}
	if w.Rate <= 0 {
		return w.start
	}
	return w.start.Add(time.Duration(float64(w.issued) / w.Rate * float64(time.Second)))
}

// Done records that one loaded key was stored.
func (w *Warmer) Done() {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.inflight--
	w.done++
}

// Finished reports whether every key was loaded.
func (w *Warmer) Finished() bool {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.done >= len(w.Keys)
}

// Ramp moves a share of traffic from 0 to 1 linearly between Start and
// Start + Duration (a canary that grows into a full cut-over).
type Ramp struct {
	Start    time.Time
	Duration time.Duration
}

// Share returns the share of traffic routed to the new side at now.
func (r Ramp) Share(now time.Time) float64 {
	if now.Before(r.Start) {
		return 0
	}
	if r.Duration <= 0 || !now.Before(r.Start.Add(r.Duration)) {
		return 1
	}
	return float64(now.Sub(r.Start)) / float64(r.Duration)
}

// Routes reports whether a request whose stable hash, mapped to [0, 1), is
// u goes to the new side at now. Using a hash of the user or key (not a
// fresh random number) keeps each user on one side during the ramp.
func (r Ramp) Routes(now time.Time, u float64) bool { return u < r.Share(now) }

// NearCache is a small per-instance cache (L1) in front of the shared
// store, for a fixed set of hot keys only. Each instance asks the store
// for a hot key at most once per TTL, so a key that would send a large
// share of all traffic to its one shard sends almost none.
type NearCache struct {
	TTL  time.Duration
	hot  map[string]bool
	mu   sync.Mutex
	data map[string]Entry
	exp  map[string]time.Time
}

// NewNearCache keeps the given hot keys for ttl.
func NewNearCache(hot []string, ttl time.Duration) *NearCache {
	h := make(map[string]bool, len(hot))
	for _, k := range hot {
		h[k] = true
	}
	return &NearCache{TTL: ttl, hot: h, data: map[string]Entry{}, exp: map[string]time.Time{}}
}

// Get returns a near-cached value for key if it is hot and not expired.
func (n *NearCache) Get(key string, now time.Time) (Entry, bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.hot[key] || !now.Before(n.exp[key]) {
		return Entry{}, false
	}
	return n.data[key], true
}

// Put keeps e for a hot key; other keys are ignored.
func (n *NearCache) Put(key string, e Entry, now time.Time) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.hot[key] {
		return
	}
	n.data[key], n.exp[key] = e, now.Add(n.TTL)
}
