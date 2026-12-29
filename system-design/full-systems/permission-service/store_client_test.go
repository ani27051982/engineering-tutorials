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
	fast := func(context.Context) ([]Result, error) { return []Result{{Found: true}}, nil }
	never := func(ctx context.Context) ([]Result, error) { <-ctx.Done(); return nil, ctx.Err() }
	// The hour keeps a busy machine out of it: with a short delay the second
	// request could go out here and use up the budget that is needed below.
	h := NewHedge(RealClock(), time.Hour)
	if _, err := h.Do(ctx0, fast, never); err != nil || h.Sent() != 0 {
		t.Errorf("%v, %d second requests", err, h.Sent())
	}
	h = NewHedge(RealClock(), 5*time.Millisecond)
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

// Bug: a replica that hangs got every second read for ever. The budget for
// second requests was used up after a few of them, and the rest waited for
// the timeout; the breaker stayed closed, because every other read was fine.
func TestAReplicaThatHangsIsAskedLast(t *testing.T) {
	m := NewMain(MustSchema(DefaultSchema), RealClock(), time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	mustWrite(t, m, adds("doc:x#viewer@user:bob"))
	r.Pump()
	c := clientFor(r, RealClock(), NewHedge(RealClock(), 5*time.Millisecond))
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	r.Replicas[0].SetFault(FaultHang)
	failed := 0
	for i := 0; i < 100; i++ {
		if _, err := c.Read(ctx0, 1, q); err != nil {
			failed++
		}
	}
	if failed > 10 { // one or two; it was about 40
		t.Errorf("%d of 100 reads failed although one replica works", failed)
	}
}

func TestAReplicaIsTriedAgainByOneRead(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	r.Pump()
	c := clientFor(r, clock, nil)
	a, b := r.Replicas[0], r.Replicas[1]
	asked := func(n int) (to int64) {
		before := a.Calls()
		for i := 0; i < n; i++ {
			_, _ = c.Read(ctx0, 0, nil)
		}
		return a.Calls() - before
	}
	if got := asked(10); got != 5 {
		t.Errorf("%d of 10 reads: they take turns", got)
	}
	a.SetFault(FaultDown)
	if got := asked(10); got != 1 {
		t.Errorf("%d reads went to a replica that is down", got)
	}
	clock.Advance(skipReplica)
	if got := asked(10); got != 1 {
		t.Errorf("%d reads tried it again", got)
	}
	a.SetFault(FaultNone)
	clock.Advance(skipReplica)
	if got := asked(10); got != 5 {
		t.Errorf("%d of 10 reads after it is back", got)
	}
	// Being slower than the second request counts only three times in a row.
	for i, want := range []int64{1, 1, 1, 0} {
		order := c.inOrder([]*Replica{a, b})
		if order[0] != a {
			order = c.inOrder([]*Replica{a, b})
		}
		if got := map[bool]int64{true: 1}[order[0] == a]; got != want {
			t.Errorf("after %d misses it is asked first: %v", i, got == 1)
		}
		c.note(a, false, false)
	}
	// A caller that leaves says nothing about the replica.
	gone, cancel := context.WithCancel(ctx0)
	cancel()
	if _, err := c.readReplicas(gone, []*Replica{b}, 0, nil); !errors.Is(err, context.Canceled) || c.missed[b].row != 0 {
		t.Errorf("%v, %+v", err, c.missed[b])
	}
}
