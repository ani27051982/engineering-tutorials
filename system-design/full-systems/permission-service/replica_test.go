// Tests for replicas and regions: lag, cuts, dumps, positions.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"sync"
	"testing"
	"time"
)

func TestReplicaFollowsWithItsLag(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, time.Second, 80*time.Millisecond)
	if _, err := r.Position(); err != ErrStoreDown {
		t.Errorf("a replica that has heard nothing has position %v", err)
	}
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	r.Pump()
	if p, _ := r.Position(); p.Version != 0 || !p.AsOf.Equal(Epoch.Add(-time.Second)) {
		t.Errorf("at once: %+v", p)
	}
	clock.Advance(time.Second)
	r.Pump()
	if p, _ := r.Position(); p.Version != 1 || len(r.serving(1)) != 1 || len(r.serving(2)) != 0 {
		t.Errorf("a second later: %+v", p)
	}
}

func TestCutRegionStaysWhereItIs(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	r.Pump()
	r.Link.SetCut(true)
	wantErr(t, r.Link.Cross(ctx0), ErrMainCut)
	mustWrite(t, m, removes("doc:x#viewer@user:bob"))
	clock.Advance(time.Minute)
	r.Pump()
	if p, _ := r.Position(); p.Version != 1 || !p.AsOf.Equal(Epoch) || r.Index.Stats().Applied != 1 {
		t.Errorf("position %+v", p)
	}
	r.Link.SetCut(false)
	r.Pump()
	if p, _ := r.Position(); p.Version != 2 {
		t.Errorf("position %+v after the repair", p)
	}
}

func TestReplicaThatWasAwayTooLongStartsFromADump(t *testing.T) {
	m, _ := newMain(time.Hour)
	r := NewRegion("eu", m, 1, 0, 0)
	r.Pump()
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	mustWrite(t, m, adds("doc:x#viewer@user:ann"))
	m.TrimLog(2)
	r.Pump()
	x := r.Replicas[0]
	if x.restores != 1 || x.tuples.Head() != 2 || !x.tuples.Has(MustTuple("doc:x#viewer@user:ann")) {
		t.Errorf("%d restores, version %d", x.restores, x.tuples.Head())
	}
	// Versions from before the dump are gone here, and the read says so.
	_, err := x.Read(ctx0, 1, nil)
	wantErr(t, err, ErrVersionGone)
}

func TestOneStuckReplicaDoesNotHoldTheRegionBack(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	r.Pump()
	r.Replicas[0].SetFault(FaultDown)
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	clock.Advance(time.Second)
	r.Pump()
	if p, _ := r.Position(); p.Version != 1 {
		t.Errorf("position %+v", p)
	}
	m.SetFault(FaultDown) // nothing arrives from a main store that is down
	clock.Advance(time.Second)
	r.Pump()
	if p, _ := r.Position(); !p.AsOf.Equal(Epoch.Add(time.Second)) {
		t.Errorf("as of %v", p.AsOf)
	}
}

// A position promises "every commit up to this moment is applied". If the
// moment were read outside the store's lock, a commit that is just being
// written could be missing from it.
func TestPositionNeverPromisesACommitThatIsMissing(t *testing.T) {
	m := NewMain(MustSchema(DefaultSchema), RealClock(), time.Hour)
	r := NewRegion("eu", m, 1, 0, 0)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; i < 2000; i++ {
			mustWrite(t, m, adds(fmt.Sprintf("doc:%d#viewer@user:bob", i)))
		}
	}()
	var seen []Snapshot
	for i := 0; i < 2000; i++ {
		r.Pump()
		p, _ := r.Position()
		seen = append(seen, p)
	}
	wg.Wait()
	tail, _ := m.Follow(0, 0)
	for _, p := range seen {
		if int(p.Version) < len(tail.Records) {
			if next := tail.Records[p.Version]; next.At.Before(p.AsOf) {
				t.Fatalf("version %d is said to be complete up to %v, but version %d is from %v", p.Version, p.AsOf, next.Version, next.At)
			}
		}
	}
}
