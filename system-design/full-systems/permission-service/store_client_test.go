// Tests for which copy of the store answers, waiting and second requests.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"errors"
	"testing"
	"time"
)

func clientFor(r *Region, clock Clock, hedge *Hedge) *StoreClient {
	return NewStoreClient(r, clock, 50*time.Millisecond, NewBreaker(clock, 3, time.Second, 200*time.Millisecond),
		NewBreaker(clock, 3, time.Second, 200*time.Millisecond), hedge)
}

func TestReadWaitsForAReplicaThatIsAlmostThere(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, 20*time.Millisecond, 0)
	clock.OnMove(r.Pump)
	r.Pump()
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	c := clientFor(r, clock, nil)
	res, err := c.Read(ctx0, 1, []Query{direct(t, "doc:x#viewer@user:bob")})
	if err != nil || !res[0].Found || clock.Now() != Epoch.Add(20*time.Millisecond) {
		t.Errorf("%v %v after %v", res, err, clock.Now().Sub(Epoch))
	}
}

func TestReadDoesNotWaitWhenThatIsHopeless(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, time.Second, 0)
	clock.OnMove(r.Pump)
	r.Pump()
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	c := clientFor(r, clock, nil)
	if c.Has(ctx0, 1) || clock.Now() != Epoch {
		t.Error("the replica is a second behind; waiting 50 ms cannot help")
	}
	_, err := c.Read(ctx0, 1, nil)
	wantErr(t, err, ErrStoreDown) // another region never reads piece by piece from the main store
	r.Home = true
	if res, err := c.Read(ctx0, 1, []Query{direct(t, "doc:x#viewer@user:bob")}); err != nil || !res[0].Found {
		t.Errorf("in the main region the main store answers: %v %v", res, err)
	}
	if s, err := c.Head(ctx0); err != nil || s.Version != 1 {
		t.Errorf("head %v %v", s, err)
	}
}

func TestWaitEndsWithTheRequest(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, 20*time.Millisecond, 0)
	r.Pump()
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	c := clientFor(r, clock, nil)
	gone, cancel := context.WithCancel(ctx0)
	cancel()
	if c.Has(gone, 1) {
		t.Error("the version is not here")
	}
	if c.Has(ctx0, 1) { // nobody pumps: the wait is over after 50 ms
		t.Error("the version is still not here")
	}
	if waited := clock.Now().Sub(Epoch); waited != 50*time.Millisecond {
		t.Errorf("waited %v", waited)
	}
}

func TestHedgeAsksTwiceOnlyWhenTheFirstIsSlow(t *testing.T) {
	h := NewHedge(RealClock(), 5*time.Millisecond)
	fast := func(context.Context) ([]Result, error) { return []Result{{Found: true}}, nil }
	never := func(ctx context.Context) ([]Result, error) { <-ctx.Done(); return nil, ctx.Err() }
	if _, err := h.Do(ctx0, fast, never); err != nil || h.Sent() != 0 {
		t.Errorf("%v, %d second requests", err, h.Sent())
	}
	res, err := h.Do(ctx0, never, fast)
	if err != nil || !res[0].Found || h.Sent() != 1 {
		t.Errorf("%v %v, %d second requests", res, err, h.Sent())
	}
}

func TestHedgeRetriesAFailedFirstRequest(t *testing.T) {
	h := NewHedge(RealClock(), time.Hour)
	fails := func(context.Context) ([]Result, error) { return nil, ErrStoreDown }
	fast := func(context.Context) ([]Result, error) { return nil, nil }
	if _, err := h.Do(ctx0, fails, fast); err != nil {
		t.Error(err)
	}
	_, err := h.Do(ctx0, fails, fails)
	wantErr(t, err, ErrStoreDown)
}

func TestHedgeBudget(t *testing.T) {
	h := NewHedge(nil, 20*time.Millisecond)
	if h.Delay() != 20*time.Millisecond {
		t.Errorf("first delay %v", h.Delay())
	}
	for i := 1; i <= 300; i++ {
		h.Observe(time.Duration(i%100) * time.Millisecond)
	}
	if d := h.Delay(); d < 90*time.Millisecond || d > 96*time.Millisecond {
		t.Errorf("the 95th percentile of 0 to 99 ms is %v", d)
	}
	sent := 0
	for i := 0; i < 300; i++ {
		if h.Take() {
			sent++
		}
	}
	if sent != 31 { // a tenth of 300 reads and a small start
		t.Errorf("%d second requests for 300 reads", sent)
	}
}

func TestReplicasShareTheReadsAndCoverForEachOther(t *testing.T) {
	m := NewMain(MustSchema(DefaultSchema), RealClock(), time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	r.Pump()
	c := clientFor(r, RealClock(), NewHedge(RealClock(), 5*time.Millisecond))
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	for i := 0; i < 4; i++ {
		if _, err := c.Read(ctx0, 1, q); err != nil {
			t.Fatal(err)
		}
	}
	if a, b := r.Replicas[0].Calls(), r.Replicas[1].Calls(); a < 2 || b < 2 {
		t.Errorf("%d and %d reads", a, b)
	}
	r.Replicas[0].SetFault(FaultHang)
	for i := 0; i < 2; i++ {
		if res, err := c.Read(ctx0, 1, q); err != nil || !res[0].Found {
			t.Errorf("one replica hangs: %v %v", res, err)
		}
	}
	r.Replicas[1].SetFault(FaultDown)
	r.Replicas[0].SetFault(FaultDown)
	if _, err := c.Read(ctx0, 1, q); !errors.Is(err, ErrStoreDown) {
		t.Errorf("both are down: %v", err)
	}
}
