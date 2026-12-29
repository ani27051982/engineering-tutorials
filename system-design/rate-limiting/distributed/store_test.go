// Unit tests for the simulated store (store.go): the atomic scripts.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// The atomic check-and-increment admits exactly the limit however many
// goroutines (gateway nodes) race on it.
func TestIncrWindowIsAtomicUnderConcurrency(t *testing.T) {
	s := NewStore(ratelimit.NewFakeClock(t0))
	var ok atomic.Int32
	var wg sync.WaitGroup
	for n := 0; n < 16; n++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 50; i++ {
				if d, _ := s.IncrWindow("rl:{a}", 100, time.Second, nil); d.Allowed {
					ok.Add(1)
				}
			}
		}()
	}
	wg.Wait()
	if ok.Load() != 100 {
		t.Fatalf("allowed %d, want exactly 100", ok.Load())
	}
}

func TestIncrWindowStartsAgainNextWindowAndExpires(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	s := NewStore(clk)
	for i := 0; i < 3; i++ {
		s.IncrWindow("k", 3, time.Second, nil)
	}
	if d, _ := s.IncrWindow("k", 3, time.Second, nil); d.Allowed || d.Reset != time.Second {
		t.Fatalf("4th in window: %+v", d)
	}
	clk.Advance(time.Second)
	if d, _ := s.IncrWindow("k", 3, time.Second, nil); !d.Allowed {
		t.Fatal("next window rejected")
	}
	// Thousands of windows later the old counters have been swept.
	for i := 0; i < 5000; i++ {
		clk.Advance(time.Second)
		s.IncrWindow("k", 3, time.Second, nil)
	}
	if s.Keys() > 4100 {
		t.Fatalf("%d keys kept: expired windows are not swept", s.Keys())
	}
}

// All or nothing: the user cell rejects, so the tenant cell is untouched.
func TestGCRAMultiKeyIsAllOrNothing(t *testing.T) {
	s := NewStore(ratelimit.NewFakeClock(t0))
	tenant := Cell{Key: "rl:{a}:tenant", Policy: perSecond(5)}
	user := Cell{Key: "rl:{a}:user:1", Policy: perSecond(2)}
	for i := 0; i < 2; i++ {
		if d, idx, _ := s.GCRA([]Cell{tenant, user}, 1, nil); !d.Allowed || idx != -1 {
			t.Fatalf("request %d rejected", i)
		}
	}
	for i := 0; i < 10; i++ {
		d, idx, _ := s.GCRA([]Cell{tenant, user}, 1, nil)
		if d.Allowed || idx != 1 {
			t.Fatalf("user over its limit was not rejected by cell 1: %+v %d", d, idx)
		}
	}
	other := Cell{Key: "rl:{a}:user:2", Policy: perSecond(2)}
	allowed := 0
	for i := 0; i < 5; i++ {
		if d, _, _ := s.GCRA([]Cell{tenant, other}, 1, nil); d.Allowed {
			allowed++
		}
	}
	if allowed != 2 { // tenant had 3 left; user 2's own burst is 2
		t.Fatalf("user 2 got %d", allowed)
	}
	if d, idx, _ := s.GCRA([]Cell{tenant, {Key: "rl:{a}:user:3", Policy: perSecond(2)}}, 1, nil); !d.Allowed || idx != -1 {
		t.Fatalf("tenant quota was burned by rejected requests: %+v", d)
	}
}

func TestSyncBucketReturnsDebtWhenTheFleetOverspends(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	s := NewStore(clk)
	c := Cell{Key: "k", Policy: perSecond(10)} // burst 10, 100 ms per token
	level, _ := s.SyncBucket(c, 4, t0, nil)
	if level != 600*time.Millisecond { // 6 tokens left
		t.Fatalf("level %v", level)
	}
	level, _ = s.SyncBucket(c, 9, t0, nil) // another node spent 9: 3 too many
	if level != -300*time.Millisecond {
		t.Fatalf("level %v, want -3 tokens of debt", level)
	}
}

func TestClientTimestampIsUsedOnlyWhenSent(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0.Add(900 * time.Millisecond))
	s := NewStore(clk)
	ahead := t0.Add(1100 * time.Millisecond) // a node 200 ms ahead is already in the next window
	for i := 0; i < 2; i++ {
		s.IncrWindow("k", 2, time.Second, nil)
	}
	if d, _ := s.IncrWindow("k", 2, time.Second, nil); d.Allowed {
		t.Fatal("store time: window full but allowed")
	}
	if d, _ := s.IncrWindow("k", 2, time.Second, &ahead); !d.Allowed {
		t.Fatal("client time should have opened a new window (the skew anomaly)")
	}
}

// Every user or address ever seen used to stay in the store for good.
func TestIdleGCRAKeysExpire(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	s := NewStore(clk)
	ask := func(key string) ratelimit.Decision {
		d, _, _ := s.GCRA([]Cell{{Key: key, Policy: perSecond(2)}}, 1, nil)
		return d
	}
	for i := 0; i < 10000; i++ {
		ask("rl:{acme}:user:" + strconv.Itoa(i))
	}
	clk.Advance(time.Hour)
	for i := 0; i < 20000; i++ { // enough commands for the next sweep
		ask("rl:{acme}:busy")
	}
	if s.Keys() != 1 {
		t.Fatalf("%d keys kept an hour after their last use, want only the busy one", s.Keys())
	}
	// A key in debt survives a sweep, or it would get a fresh burst.
	debt := Cell{Key: "debt", Policy: perSecond(1)}
	s.SyncBucket(debt, 60, clk.Now(), nil) // a minute of debt
	clk.Advance(30 * time.Second)
	for i := 0; i < 20000; i++ {
		ask("rl:{acme}:busy")
	}
	if d, _, _ := s.GCRA([]Cell{debt}, 1, nil); d.Allowed {
		t.Fatal("the sweep dropped a key that was still in debt")
	}
}

// The headers must describe the limit that said no. The tenant has one
// request left here, so its remaining 0 after this one tied with the user's 0.
func TestARefusalReportsTheLimitThatRefused(t *testing.T) {
	s := NewStore(ratelimit.NewFakeClock(t0))
	tenant := Cell{Key: "rl:{a}:tenant", Policy: perSecond(3)}
	user := Cell{Key: "rl:{a}:user:1", Policy: perSecond(2)}
	s.GCRA([]Cell{tenant, user}, 1, nil)
	s.GCRA([]Cell{tenant, user}, 1, nil)
	if d, idx, _ := s.GCRA([]Cell{tenant, user}, 1, nil); d.Allowed || idx != 1 || d.Limit != 2 || d.Remaining != 0 {
		t.Fatalf("refused by cell %d: %+v, want the user's limit of 2", idx, d)
	}
}

// Two tokens spent early in an interval are long earned back when the sync
// arrives. The level it reports is then a full bucket, not more than that:
// the node takes it over as credit.
func TestSyncNeverReportsMoreThanAFullBucket(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	s := NewStore(clk)
	clk.Advance(time.Second)
	if level, _ := s.SyncBucket(Cell{Key: "k", Policy: perSecond(10)}, 2, t0, nil); level != time.Second {
		t.Fatalf("level %v, want the full bucket of 10 tokens = 1s", level)
	}
}
