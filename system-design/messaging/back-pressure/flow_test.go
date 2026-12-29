// Unit tests for credits.go, ratecontrol.go, limit.go, fair.go,
// partition.go and batch.go: the flow-control building blocks, each on
// fixed inputs or a manual clock.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"errors"
	"fmt"
	"math"
	"reflect"
	"strings"
	"testing"
	"time"
)

func TestCreditsAreGrantedUsedAndWaitedFor(t *testing.T) {
	c := NewCredits(2)
	if !c.TryAcquire() || !c.TryAcquire() || c.TryAcquire() {
		t.Fatal("two credits should allow exactly two sends")
	}
	c.Request(0)
	c.Request(-3) // request(n) with n <= 0 is a protocol error; it grants nothing
	if c.Available() != 0 {
		t.Fatal(c.Available())
	}
	got := make(chan error)
	go func() { got <- c.Acquire(context.Background()) }()
	time.Sleep(10 * time.Millisecond)
	c.Request(1)
	if err := <-got; err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Millisecond)
	defer cancel()
	if err := c.Acquire(ctx); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	if s := c.Stats(); s.Requested != 3 || s.Used != 3 || s.Waits != 3 {
		t.Fatalf("stats %+v", s)
	}
}

func TestWindowsSendUpdatesAtHalfAndBoundThroughput(t *testing.T) {
	s, r := NewSendWindow(10), NewRecvWindow(10)
	if !s.TrySend(10) || s.TrySend(1) {
		t.Fatal("a 10-byte window allows 10 bytes")
	}
	if inc := r.Consumed(4); inc != 0 {
		t.Fatal(inc)
	}
	inc := r.Consumed(1)
	if inc != 5 || r.Updates() != 1 {
		t.Fatalf("update %d after half the window", inc)
	}
	s.Apply(inc)
	if s.Available() != 5 {
		t.Fatal(s.Available())
	}
	// 64 KiB over 40 ms is 1.6 MiB/s at most, whatever the link.
	if got := MaxThroughput(64, 0.04); got != 1600 {
		t.Fatal(got)
	}
	if got := WindowFor(1000, 0.04); got != 40 {
		t.Fatal(got)
	}
}

func TestAIMDAddsAndHalves(t *testing.T) {
	a := NewAIMD(100, 10, 300, 50, 0.5)
	if a.Update(false) != 150 || a.Update(false) != 200 || a.Update(true) != 100 {
		t.Fatal(a.Rate)
	}
	for i := 0; i < 10; i++ {
		a.Update(false)
	}
	if a.Rate != 300 {
		t.Fatal("capped at Max", a.Rate)
	}
	for i := 0; i < 10; i++ {
		a.Update(true)
	}
	if a.Rate != 10 || a.Decreases != 11 {
		t.Fatal("floored at Min", a.Rate, a.Decreases)
	}
}

func TestTokenBucketRefillsAndSaysWhenToRetry(t *testing.T) {
	b := NewTokenBucket(10, 5)
	now := Epoch
	if ok, _ := b.Allow(now, 5); !ok {
		t.Fatal("full bucket")
	}
	ok, wait := b.Allow(now, 2)
	if ok || wait != 200*time.Millisecond {
		t.Fatalf("empty bucket: %v %v", ok, wait)
	}
	if ok, _ := b.Allow(now.Add(200*time.Millisecond), 2); !ok {
		t.Fatal("refilled after 200 ms")
	}
	if ok, wait := b.Allow(now.Add(time.Hour), 6); ok || wait >= 0 {
		t.Fatal("more than the burst can never pass", wait)
	}
	if b.Tokens(now.Add(time.Hour)) != 5 {
		t.Fatal("tokens capped at the burst")
	}
}

func TestRetryAfterSecondsRoundsUpToAtLeastOne(t *testing.T) {
	for d, want := range map[time.Duration]int{0: 1, time.Millisecond: 1, time.Second: 1, 1001 * time.Millisecond: 2, 2500 * time.Millisecond: 3} {
		if got := RetryAfterSeconds(d); got != want {
			t.Fatalf("%v: %d, want %d", d, got, want)
		}
	}
}

func TestTenantLimiterKeepsTenantsApart(t *testing.T) {
	clock := NewManualClock(Epoch)
	l := NewTenantLimiter(10, 10, clock)
	if ok, _ := l.Allow("noisy", 10); !ok {
		t.Fatal("first burst")
	}
	if ok, _ := l.Allow("noisy", 1); ok {
		t.Fatal("noisy is out of tokens")
	}
	if ok, _ := l.Allow("quiet", 10); !ok {
		t.Fatal("quiet has its own bucket")
	}
	want := []TenantCounts{{"noisy", 10, 1}, {"quiet", 10, 0}}
	if got := l.Counts(); !reflect.DeepEqual(got, want) {
		t.Fatalf("counts %+v", got)
	}
}

func TestTenantLimiterForgetsIdleTenantsAndSharesABucketWhenFull(t *testing.T) {
	clock := NewManualClock(Epoch)
	l := NewTenantLimiter(1, 10, clock)
	for i := 0; i < MaxTenants; i++ {
		l.Allow(fmt.Sprintf("invented-%d", i), 1)
	}
	// Every bucket is one short of full: nobody can be forgotten yet, and
	// the tenants past the bound share one bucket.
	if ok, _ := l.Allow("late-1", 10); !ok {
		t.Fatal("the shared bucket starts full")
	}
	if ok, _ := l.Allow("late-2", 1); ok {
		t.Fatal("late-2 should share the bucket that late-1 emptied")
	}
	if n := len(l.tenants); n != MaxTenants {
		t.Fatalf("%d buckets", n)
	}
	l.Refund("late-2", 1)
	// After 1 s all buckets are full again and none of them is needed.
	clock.Advance(time.Second)
	if ok, _ := l.Allow("late-3", 10); !ok || len(l.tenants) != 1 {
		t.Fatalf("allowed %v with %d buckets, want a bucket of its own", ok, len(l.tenants))
	}
	want := []TenantCounts{{"late-3", 10, 0}, {OtherTenants, MaxTenants + 10 - 1, 1}}
	if got := l.Counts(); !reflect.DeepEqual(got, want) {
		t.Fatalf("counts %+v, want %+v", got, want)
	}
}

func TestTenantLimiterRefund(t *testing.T) {
	l := NewTenantLimiter(1, 10, NewManualClock(Epoch))
	l.Allow("a", 10)
	l.Refund("a", 4)
	if ok, _ := l.Allow("a", 5); ok {
		t.Fatal("only 4 tokens came back")
	}
	if ok, _ := l.Allow("a", 4); !ok {
		t.Fatal("4 tokens came back")
	}
	l.Refund("a", 1000)
	if got := l.tenants["a"].bucket.Tokens(Epoch); got != 10 {
		t.Fatalf("%v tokens in a bucket of 10", got)
	}
}

func rtt(ms float64) time.Duration { return time.Duration(ms * float64(time.Millisecond)) }

func TestVegasGrowsWhenNoQueueAndShrinksWhenQueueing(t *testing.T) {
	v := NewVegasLimit(20, 200)
	v.Update(RTTSample{RTT: rtt(20), Inflight: 20})
	if v.Current() != 26 || v.MinRTT() != rtt(20) {
		t.Fatalf("no queue: limit %d", v.Current())
	}
	// RTT 40 ms at limit 26: queue estimate 13 > beta 6, shrink by 1.
	if q := v.QueueEstimate(rtt(40)); q != 13 {
		t.Fatal(q)
	}
	v.Update(RTTSample{RTT: rtt(40), Inflight: 26})
	if v.Current() != 25 {
		t.Fatalf("queueing: limit %d", v.Current())
	}
	v.Update(RTTSample{RTT: rtt(20), Inflight: 25, Dropped: true})
	if v.Current() != 24 {
		t.Fatalf("a dropped write shrinks the limit: %d", v.Current())
	}
}

func TestGradientShrinksWhenShortRTTRisesAboveLong(t *testing.T) {
	g := NewGradientLimit(60, 200)
	for i := 0; i < 600; i++ {
		g.Update(RTTSample{RTT: rtt(20), Inflight: 0}) // app-limited: learn RTT only
	}
	if g.Current() != 60 {
		t.Fatalf("app-limited samples moved the limit to %d", g.Current())
	}
	for i := 0; i < 20; i++ {
		g.Update(RTTSample{RTT: rtt(60), Inflight: g.Current()})
	}
	if g.Current() >= 45 {
		t.Fatalf("limit %d after RTT tripled", g.Current())
	}
	short, long := g.RTTs()
	if short < 2*long {
		t.Fatalf("short %.3f long %.3f", short, long)
	}
}

func TestWindowedLimitUpdatesOncePerWindow(t *testing.T) {
	v := NewVegasLimit(20, 200)
	w := NewWindowedLimit(v, 4)
	for i := 0; i < 3; i++ {
		w.Update(RTTSample{RTT: rtt(20), Inflight: 20})
	}
	if w.Current() != 20 {
		t.Fatal("updated before the window was full")
	}
	w.Update(RTTSample{RTT: rtt(20), Inflight: 20})
	if w.Current() != 26 || w.Name() != "vegas" {
		t.Fatalf("limit %d", w.Current())
	}
}

func TestNewLimitByName(t *testing.T) {
	for _, k := range []string{"static", "vegas", "gradient"} {
		l, err := NewLimit(k, 7, 100)
		if err != nil || !strings.HasPrefix(l.Name(), k) || l.Current() != 7 {
			t.Fatalf("%s: %v %v", k, l, err)
		}
	}
	if _, err := NewLimit("aimd", 1, 2); err == nil {
		t.Fatal("want an error")
	}
}

func TestLimiterAdmitsUpToTheLimit(t *testing.T) {
	l := NewLimiter(&StaticLimit{N: 2})
	a, ok1 := l.TryAcquire()
	_, ok2 := l.TryAcquire()
	_, ok3 := l.TryAcquire()
	if !ok1 || !ok2 || ok3 || a != 1 {
		t.Fatal(ok1, ok2, ok3, a)
	}
	wake := l.Wait()
	l.Release(a, rtt(20), false)
	select {
	case <-wake:
	default:
		t.Fatal("Release must wake waiters")
	}
	l.Abort()
	if s := l.Stats(); s.Inflight != 0 || s.PeakInflight != 2 || s.Acquired != 1 || s.Refused != 1 {
		t.Fatalf("stats %+v", s)
	}
}

func TestLimiterLetsATimedOutWriteGoFirst(t *testing.T) {
	v := NewVegasLimit(2, 10)
	l := NewLimiter(v)
	a, _ := l.TryAcquire()
	b, _ := l.TryAcquire()
	if _, kept := l.Retry(b, rtt(20)); kept { // the limit is 1 now, 2 are in flight
		t.Fatal("kept a slot over the limit")
	}
	l.Release(a, rtt(20), false)
	if _, ok := l.TryAcquire(); ok {
		t.Fatal("new work took the slot a timed-out write waits for")
	}
	if s := l.Stats(); s.RetryWaiting != 1 || s.Inflight != 0 {
		t.Fatalf("stats %+v", s)
	}
	n, ok := l.TryReacquire()
	if !ok || n != 1 {
		t.Fatal(n, ok)
	}
	if n, kept := l.Retry(n, rtt(20)); !kept || n != 1 {
		t.Fatal("a write that fits under the limit keeps its slot")
	}
	l.Release(1, rtt(20), false)
	if _, ok := l.TryAcquire(); !ok {
		t.Fatal("no retry waits: new work may go on")
	}
}

func TestFairQueueSharesByWeight(t *testing.T) {
	f := NewFairQueue[int](100, map[string]float64{"gold": 2})
	for i := 0; i < 10; i++ {
		f.Offer("gold", i)
		f.Offer("free", i)
	}
	counts := map[string]int{}
	for i := 0; i < 9; i++ {
		_, t, _ := f.Poll()
		counts[t]++
	}
	if counts["gold"] != 6 || counts["free"] != 3 {
		t.Fatalf("served %v, want 2:1", counts)
	}
}

func TestFairQueueDropsOnlyTheFullTenant(t *testing.T) {
	f := NewFairQueue[int](2, nil)
	f.Offer("noisy", 1)
	f.Offer("noisy", 2)
	if r := f.Offer("noisy", 3); r != DroppedNewest {
		t.Fatal(r)
	}
	if r := f.Offer("quiet", 1); r != Accepted {
		t.Fatal(r)
	}
	// The quiet tenant is served second, not behind the noisy backlog.
	var order []string
	for {
		_, t, ok := f.Poll()
		if !ok {
			break
		}
		order = append(order, t)
	}
	if !reflect.DeepEqual(order, []string{"noisy", "quiet", "noisy"}) {
		t.Fatalf("order %v", order)
	}
	if s := f.Stats(); s[0].Dropped != 1 || s[1].Dropped != 0 || f.Peak() != 3 {
		t.Fatalf("stats %+v peak %d", s, f.Peak())
	}
}

func TestPartitionBuffersPauseAndResumeAtWatermarks(t *testing.T) {
	b := NewPartitionBuffers[int](4, 2, false)
	b.Add(3, 1, 2, 3, 4)
	if !b.Paused(3) || b.Paused(0) {
		t.Fatal("only the full partition pauses")
	}
	b.Pop(3)
	if !b.Paused(3) {
		t.Fatal("resumes at the low watermark, not one below high")
	}
	b.Pop(3)
	if b.Paused(3) || b.Pauses != 1 || b.Resumes != 1 {
		t.Fatalf("pauses %d resumes %d", b.Pauses, b.Resumes)
	}
	s := NewPartitionBuffers[int](4, 2, true)
	s.Add(3, 1, 2, 3, 4)
	if !s.Paused(0) || !reflect.DeepEqual(s.PausedPartitions([]int{0, 3}), []int{0, 3}) {
		t.Fatal("a shared buffer pauses every partition")
	}
}

func TestAssignorsAndMoves(t *testing.T) {
	two := AssignRange(8, []string{"c2", "c1"})
	if !reflect.DeepEqual(two["c1"], []int{0, 1, 2, 3}) {
		t.Fatal(two)
	}
	three := AssignRange(8, []string{"c1", "c2", "c3"})
	sticky := AssignSticky(two, 8, []string{"c1", "c2", "c3"})
	if Moved(two, three) != 3 || Moved(two, sticky) != 2 {
		t.Fatalf("range moved %d, sticky moved %d", Moved(two, three), Moved(two, sticky))
	}
	n := 0
	for _, ps := range sticky {
		n += len(ps)
	}
	if n != 8 {
		t.Fatal("every partition assigned once", sticky)
	}
	if Lag(100, 40) != 60 || Lag(10, 20) != 0 {
		t.Fatal("lag")
	}
}

func TestBatcherFlushesOnSizeOrLinger(t *testing.T) {
	b := NewBatcher[int](3, 20*time.Millisecond)
	if b.Add(Epoch, 1) != nil || b.Add(Epoch, 2) != nil {
		t.Fatal("flushed early")
	}
	if got := b.Add(Epoch, 3); !reflect.DeepEqual(got, []int{1, 2, 3}) {
		t.Fatal(got)
	}
	b.Add(Epoch, 4)
	if b.Deadline() != Epoch.Add(20*time.Millisecond) || b.Due(Epoch.Add(19*time.Millisecond)) != nil {
		t.Fatal("linger")
	}
	if got := b.Due(Epoch.Add(20 * time.Millisecond)); !reflect.DeepEqual(got, []int{4}) || b.Len() != 0 {
		t.Fatal(got)
	}
}

func TestQueueingFormulas(t *testing.T) {
	if BatchCapacity(1, 5*time.Millisecond, 200*time.Microsecond) < 192 || BatchCapacity(1, 5*time.Millisecond, 200*time.Microsecond) > 193 {
		t.Fatal(BatchCapacity(1, 5*time.Millisecond, 200*time.Microsecond))
	}
	if LittlesLaw(1000, 2*time.Second) != 2000 || QueueWait(5000, 1000) != 5*time.Second {
		t.Fatal("Little's law")
	}
	if BurstBacklog(3000, 1000, 5*time.Second) != 10000 || BurstBacklog(500, 1000, time.Second) != 0 {
		t.Fatal("burst backlog")
	}
	if DrainTime(10000, 1000, 500) != 20*time.Second || DrainTime(1, 1000, 1000) != time.Duration(math.MaxInt64) {
		t.Fatal("drain time")
	}
	if BufferForLatency(1000, 2*time.Second) != 2000 {
		t.Fatal("buffer for latency")
	}
}
