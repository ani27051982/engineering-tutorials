// The lock table: many checks that need the same tuples at the same moment
// cause one store read. The first one starts the read, the others wait for
// its result. Results are kept, because tuples at a fixed version never
// change.
//
// Only store reads are shared this way, never whole checks. A check can
// depend on other checks, and two groups that contain each other would make
// two checks wait for each other for ever. A store read depends on nothing.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"sync"
	"sync/atomic"
)

// readKey is a query at a version.
type readKey struct {
	v Version
	q Query
}

// setAt is a set at a version, to count who is reading it right now.
type setAt struct {
	v   Version
	set Subject
}

// flight is one store read that others may wait for. res and err are
// written once, before done is closed.
type flight struct {
	key  readKey
	done chan struct{}
	res  Result
	err  error
}

// LockTable is the read path between the evaluator and the store client. It
// is safe for concurrent use.
type LockTable struct {
	next Backend
	// HotReads is how many users may be looked up one by one in the same set
	// at the same moment. One more, and the whole set is read once instead.
	HotReads int
	// Off lets every read go to the store. It exists for comparison.
	Off bool

	mu      sync.Mutex
	kept    *lru[readKey, Result]
	flights map[readKey]*flight
	singles map[setAt]int

	reads, trips, joined, hits, hot atomic.Int64
}

// NewLockTable creates a lock table in front of next that keeps up to max
// results.
func NewLockTable(next Backend, max, hotReads int) *LockTable {
	return &LockTable{next: next, HotReads: hotReads, kept: newLRU[readKey, Result](max),
		flights: map[readKey]*flight{}, singles: map[setAt]int{}}
}

// LockTableStats counts what the lock table did.
type LockTableStats struct {
	Reads  int64 // queries that went to the store
	Trips  int64 // round trips they took: one trip can carry many queries
	Joined int64 // queries that waited for a read somebody else had started
	Hits   int64 // queries answered from results kept here
	Hot    int64 // whole sets read because many users of one set were asked for at once
}

// Stats returns the counters.
func (t *LockTable) Stats() LockTableStats {
	return LockTableStats{t.reads.Load(), t.trips.Load(), t.joined.Load(), t.hits.Load(), t.hot.Load()}
}

func wholeSet(k readKey) readKey { return readKey{k.v, Query{Set: k.q.Set, Kind: KindAll}} }

// narrow answers q from the result of a query for q itself or for the whole
// set.
func narrow(q Query, from Kind, r Result) Result {
	if from != KindAll || q.Kind == KindAll {
		return r
	}
	if q.Kind == KindDirect {
		return Result{Found: r.Users[q.User]}
	}
	var out Result
	for _, s := range r.Subjects {
		if s.Relation != "" {
			out.Subjects = append(out.Subjects, s)
		}
	}
	return out
}

// Read answers the queries at version v from kept results, from reads that
// are already under way, and from the store, in this order.
func (t *LockTable) Read(ctx context.Context, v Version, qs []Query) ([]Result, error) {
	out := make([]Result, len(qs))
	waits := make([]*flight, len(qs))
	var mine []*flight
	t.mu.Lock()
	for i, q := range qs {
		k := readKey{v, q}
		if r, ok := t.kept.get(k); ok {
			t.hits.Add(1)
			out[i] = r
		} else if r, ok := t.kept.get(wholeSet(k)); ok {
			t.hits.Add(1)
			out[i] = narrow(q, KindAll, r)
		} else {
			f, started := t.join(k)
			waits[i] = f
			if started {
				mine = append(mine, f)
			}
		}
	}
	t.mu.Unlock()

	if len(mine) > 0 {
		// The read belongs to everybody who waits for it. It must not end
		// because the request that happened to start it was cancelled, so it
		// runs on its own, with a context that keeps the values and drops the
		// cancellation. The breaker's timeout still ends it.
		go t.fetch(context.WithoutCancel(ctx), v, mine)
	}
	for i, f := range waits {
		if f == nil {
			continue
		}
		select {
		case <-f.done:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
		if f.err != nil {
			return nil, f.err
		}
		out[i] = narrow(qs[i], f.key.q.Kind, f.res)
	}
	return out, nil
}

// join returns the flight that will answer k, and whether the caller has to
// start it. Callers hold mu.
func (t *LockTable) join(k readKey) (f *flight, started bool) {
	at := setAt{k.v, k.q.Set}
	if !t.Off {
		if f = t.flights[k]; f == nil {
			f = t.flights[wholeSet(k)]
		}
		if f != nil {
			t.joined.Add(1)
			return f, false
		}
		if k.q.Kind == KindDirect && t.singles[at] >= t.HotReads {
			t.hot.Add(1)
			k = wholeSet(k)
		}
	}
	f = &flight{key: k, done: make(chan struct{})}
	if !t.Off {
		t.flights[k] = f
	}
	if k.q.Kind == KindDirect {
		t.singles[at]++
	}
	return f, true
}

// fetch reads what the flights need in one trip and hands out the results.
// Keeping a result and removing its flight happen under one lock, so there
// is no moment at which a new request finds neither.
func (t *LockTable) fetch(ctx context.Context, v Version, flights []*flight) {
	qs := make([]Query, len(flights))
	for i, f := range flights {
		qs[i] = f.key.q
	}
	t.reads.Add(int64(len(qs)))
	t.trips.Add(1)
	res, err := t.next.Read(ctx, v, qs)
	t.mu.Lock()
	defer t.mu.Unlock()
	for i, f := range flights {
		if err != nil {
			f.err = err
		} else {
			f.res = res[i]
			t.kept.put(f.key, res[i])
		}
		delete(t.flights, f.key)
		if f.key.q.Kind == KindDirect {
			at := setAt{v, f.key.q.Set}
			if t.singles[at]--; t.singles[at] == 0 {
				delete(t.singles, at)
			}
		}
		close(f.done)
	}
}
