// Replicas and regions. A region has copies of the store that follow the
// main region's log with a lag, and a group index that follows the same log.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"errors"
	"sync"
	"time"
)

// Replica is a copy of the store in one region.
type Replica struct {
	Gate
	Lag    time.Duration
	main   *Main
	link   *Link
	tuples *Tuples

	mu       sync.Mutex
	asOf     time.Time
	restores int
}

// NewReplica creates an empty replica that follows main over link.
func NewReplica(main *Main, link *Link, lag time.Duration) *Replica {
	return &Replica{Gate: Gate{clock: main.clock}, Lag: lag, main: main, link: link, tuples: NewTuples()}
}

// Pump applies every commit that has arrived by now. While the link is cut
// nothing arrives and the replica stays where it is. A replica that was away
// for longer than the log reaches starts again from a dump.
func (r *Replica) Pump() {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.link.Cut() || Fault(r.fault.Load()) != FaultNone {
		return
	}
	tail, err := r.main.Follow(r.tuples.Head(), r.Lag)
	if errors.Is(err, ErrLogGone) {
		r.tuples.Restore(r.main.Dump())
		r.restores++
		tail, err = r.main.Follow(r.tuples.Head(), r.Lag)
	}
	if err != nil {
		return
	}
	for _, rec := range tail.Records {
		r.tuples.Apply(rec.Version, rec.Changes)
	}
	r.tuples.Clean(tail.Horizon)
	if tail.AsOf.After(r.asOf) {
		r.asOf = tail.AsOf
	}
}

// Position returns the newest version applied here and the moment up to
// which the replica knows all commits. The check servers learn it from the
// replica's heartbeats, so a replica that has just died still has its last
// one. A replica that has never heard from the main region has none.
func (r *Replica) Position() (Snapshot, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.asOf.IsZero() {
		return Snapshot{}, ErrStoreDown
	}
	return Snapshot{r.tuples.Head(), r.asOf}, nil
}

// Read answers queries at version v, which must have been applied. A
// replica that applies more commits meanwhile does not change the answer.
func (r *Replica) Read(ctx context.Context, v Version, qs []Query) ([]Result, error) {
	if err := r.enter(ctx); err != nil {
		return nil, err
	}
	return r.tuples.Read(ctx, v, qs)
}

// Region is everything one region has of the store: its replicas, its group
// index and its link to the main region.
type Region struct {
	Name     string
	Home     bool // the main region itself
	Link     *Link
	Replicas []*Replica
	Index    *Index
	main     *Main
}

// NewRegion creates a region with n replicas. The main region is a region
// like the others, with a link of length zero.
func NewRegion(name string, main *Main, n int, lag, rtt time.Duration) *Region {
	link := &Link{RTT: rtt, clock: main.clock}
	r := &Region{Name: name, Link: link, main: main}
	for i := 0; i < n; i++ {
		r.Replicas = append(r.Replicas, NewReplica(main, link, lag))
	}
	r.Index = NewIndex(main.schema, main.clock)
	return r
}

// Pump lets the replicas and then the index apply what has arrived. If the
// index has to start again, it does so from the replica that is furthest
// ahead: one that is stuck must not hold the index back.
func (r *Region) Pump() {
	for _, x := range r.Replicas {
		x.Pump()
	}
	if r.Link.Cut() {
		return
	}
	from := r.Replicas[0]
	for _, x := range r.Replicas[1:] {
		if x.tuples.Head() > from.tuples.Head() {
			from = x
		}
	}
	r.Index.Pump(r.main, from)
}

// Position returns the position of the replica that is furthest ahead. One
// that is stuck must not hold the whole region back.
func (r *Region) Position() (best Snapshot, err error) {
	err = ErrStoreDown
	for _, x := range r.Replicas {
		if p, e := x.Position(); e == nil && p.AsOf.After(best.AsOf) {
			best, err = p, nil
		}
	}
	return best, err
}

// serving returns the replicas that have applied version v.
func (r *Region) serving(v Version) []*Replica {
	var out []*Replica
	for _, x := range r.Replicas {
		if p, err := x.Position(); err == nil && p.Version >= v {
			out = append(out, x)
		}
	}
	return out
}
