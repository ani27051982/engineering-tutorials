// Unit tests for lease.go and lockclient.go: one holder at a time, expiry
// and takeover, release by token only, invalidation, and the network client
// that times out and releases late grants.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestLeaseOneHolderAtATime(t *testing.T) {
	l := NewLeaseService()
	a := l.Acquire("k", "app-0", time.Second, Epoch)
	b := l.Acquire("k", "app-1", time.Second, Epoch.Add(100*time.Millisecond))
	if !a.Granted || b.Granted || b.Holder != "app-0" || b.ExpiresIn != 900*time.Millisecond {
		t.Fatalf("a %+v b %+v", a, b)
	}
	c := l.Acquire("other", "app-1", time.Second, Epoch)
	if !c.Granted || c.Token <= a.Token {
		t.Fatalf("another key: %+v", c)
	}
}

func TestLeaseExpiresAndIsTakenOverWithLargerToken(t *testing.T) {
	l := NewLeaseService()
	a := l.Acquire("k", "app-0", time.Second, Epoch)
	b := l.Acquire("k", "app-1", time.Second, Epoch.Add(time.Second))
	if !b.Granted || b.Token <= a.Token {
		t.Fatalf("takeover %+v after %+v", b, a)
	}
	if c := l.Counts(); c["expired"] != 1 || c["granted"] != 2 {
		t.Fatalf("counts %v", c)
	}
	if h, tok, ok := l.Holder("k", Epoch.Add(1500*time.Millisecond)); !ok || h != "app-1" || tok != b.Token {
		t.Fatal("holder")
	}
	if _, _, ok := l.Holder("k", Epoch.Add(3*time.Second)); ok {
		t.Fatal("an expired lease has no holder")
	}
}

func TestLeaseReleaseNeedsTheCurrentToken(t *testing.T) {
	l := NewLeaseService()
	a := l.Acquire("k", "app-0", time.Second, Epoch)
	b := l.Acquire("k", "app-1", time.Second, Epoch.Add(2*time.Second))
	if l.Release("k", a.Token, Epoch.Add(2*time.Second)) {
		t.Fatal("an old token freed the new holder's lease")
	}
	if !l.Release("k", b.Token, Epoch.Add(2*time.Second)) {
		t.Fatal("the holder could not release")
	}
	if !l.Acquire("k", "app-2", time.Second, Epoch.Add(2*time.Second)).Granted {
		t.Fatal("released lease not free")
	}
}

func TestLeaseInvalidateDropsLeaseAndIssuesHigherToken(t *testing.T) {
	l := NewLeaseService()
	a := l.Acquire("k", "app-0", time.Minute, Epoch)
	tok := l.Invalidate("k", Epoch)
	if tok <= a.Token {
		t.Fatalf("invalidation token %d not above %d", tok, a.Token)
	}
	if !l.Acquire("k", "app-1", time.Minute, Epoch).Granted {
		t.Fatal("lease not dropped")
	}
	if l.Ops() != 3 {
		t.Fatalf("ops %d", l.Ops())
	}
}

func TestLockClientWithoutLatency(t *testing.T) {
	c := NewLockClient(NewLeaseService(), NewManualClock(Epoch))
	r, err := c.Acquire(context.Background(), "k", "a", time.Second)
	if err != nil || !r.Granted {
		t.Fatal(r, err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := c.Acquire(ctx, "k", "a", time.Second); !errors.Is(err, context.Canceled) || c.Timeouts() != 1 {
		t.Fatal("a cancelled call must not reach the service", err)
	}
}

func TestLockClientTimesOutAndReleasesLateGrant(t *testing.T) {
	svc := NewLeaseService()
	c := NewLockClient(svc, NewManualClock(Epoch))
	c.SetLatency(80 * time.Millisecond)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Millisecond)
	defer cancel()
	if _, err := c.Acquire(ctx, "k", "app-0", time.Minute); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	// The service still grants the lease; the client must release it.
	deadline := time.Now().Add(5 * time.Second)
	for c.LateReleased() == 0 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if c.LateReleased() != 1 || c.Timeouts() != 1 {
		t.Fatalf("late released %d, timeouts %d", c.LateReleased(), c.Timeouts())
	}
	if !svc.Acquire("k", "app-1", time.Minute, Epoch).Granted {
		t.Fatal("orphan lease left behind")
	}
}
