// Unit tests for lease.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"testing"
	"time"
)

const ttl = 10 * time.Second

func TestLockAcquireIsExclusiveUntilExpiry(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewLockService(clk)
	a, err := l.Acquire("A", ttl)
	if err != nil || a.Token != 1 || !a.Expires.Equal(t0.Add(ttl)) {
		t.Fatalf("%+v %v", a, err)
	}
	held, err := l.Acquire("B", ttl)
	if !errors.Is(err, ErrLockHeld) || held.Holder != "A" {
		t.Fatalf("%+v %v", held, err)
	}
	clk.Advance(ttl - time.Nanosecond)
	if _, err := l.Acquire("B", ttl); !errors.Is(err, ErrLockHeld) {
		t.Fatal("taken before expiry")
	}
	clk.Advance(time.Nanosecond)
	b, err := l.Acquire("B", ttl)
	if err != nil || b.Token != 2 || b.Holder != "B" {
		t.Fatalf("%+v %v", b, err)
	}
}

func TestLockReacquireBySameHolderKeepsToken(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewLockService(clk)
	a, _ := l.Acquire("A", ttl)
	clk.Advance(time.Second)
	again, err := l.Acquire("A", ttl)
	if err != nil || again.Token != a.Token || !again.Expires.After(a.Expires) {
		t.Fatalf("%+v %v", again, err)
	}
}

func TestLockRenewAndRelease(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewLockService(clk)
	a, _ := l.Acquire("A", ttl)
	clk.Advance(8 * time.Second)
	a, err := l.Renew(a, ttl)
	if err != nil || !a.Expires.Equal(t0.Add(18*time.Second)) {
		t.Fatalf("%+v %v", a, err)
	}
	if err := l.Release(a); err != nil {
		t.Fatal(err)
	}
	if _, ok := l.Current(); ok {
		t.Fatal("still held after release")
	}
	if err := l.Release(a); !errors.Is(err, ErrLeaseLost) {
		t.Fatal("double release accepted")
	}
	b, _ := l.Acquire("B", ttl)
	if b.Token != 2 {
		t.Fatalf("token %d: a release must still advance the token", b.Token)
	}
}

func TestLockRenewFailsAfterExpiryOrTakeover(t *testing.T) {
	clk := NewFakeClock(t0)
	l := NewLockService(clk)
	a, _ := l.Acquire("A", ttl)
	clk.Advance(ttl)
	if _, err := l.Renew(a, ttl); !errors.Is(err, ErrLeaseLost) {
		t.Fatal("renewed an expired lease")
	}
	l.Acquire("B", ttl)
	if _, err := l.Renew(a, ttl); !errors.Is(err, ErrLeaseLost) {
		t.Fatal("renewed someone else's lease")
	}
	// Even A's own new lease does not revive the old token.
	clk.Advance(ttl)
	a2, _ := l.Acquire("A", ttl)
	if _, err := l.Renew(a, ttl); !errors.Is(err, ErrLeaseLost) || a2.Token != 3 {
		t.Fatalf("old token renewed (new token %d)", a2.Token)
	}
}

func TestLockRejectsBadTTL(t *testing.T) {
	l := NewLockService(nil) // nil means the system clock
	if _, err := l.Acquire("A", 0); !errors.Is(err, ErrBadTTL) {
		t.Fatal("zero ttl accepted")
	}
	a, err := l.Acquire("A", time.Hour)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := l.Renew(a, -time.Second); !errors.Is(err, ErrBadTTL) {
		t.Fatal("negative ttl accepted")
	}
}

func TestFencedStorageRejectsOlderTokens(t *testing.T) {
	s := NewFencedStorage()
	if err := s.Write("A", 1, "k", "a1"); err != nil {
		t.Fatal(err)
	}
	if err := s.Write("A", 1, "k", "a2"); err != nil {
		t.Fatal("same token must be accepted: one leader writes many times")
	}
	if err := s.Write("B", 2, "k", "b1"); err != nil {
		t.Fatal(err)
	}
	if err := s.Write("A", 1, "k", "late"); !errors.Is(err, ErrFenced) {
		t.Fatalf("stale write accepted: %v", err)
	}
	if v, _ := s.Read("k"); v != "b1" {
		t.Fatalf("value %q", v)
	}
	log := s.Log()
	if len(log) != 4 || log[3].Accepted || !log[2].Accepted {
		t.Fatalf("log %+v", log)
	}
}

func TestUnfencedStorageAcceptsEverything(t *testing.T) {
	s := NewUnfencedStorage()
	s.Write("B", 2, "k", "b1")
	if err := s.Write("A", 1, "k", "late"); err != nil {
		t.Fatal(err)
	}
	if v, ok := s.Read("k"); !ok || v != "late" {
		t.Fatalf("%q %v", v, ok)
	}
	if len(s.Log()) != 2 {
		t.Fatal("log")
	}
}

func TestLeaseNodeCampaignsRenewsAndLosesWhenPaused(t *testing.T) {
	clk := NewFakeClock(t0)
	svc := NewLockService(clk)
	a := NewLeaseNode("A", svc, clk, ttl)
	b := NewLeaseNode("B", svc, clk, ttl)
	if !a.Step() || b.Step() {
		t.Fatal("A should win, B lose")
	}
	for i := 0; i < 5; i++ { // A keeps renewing every 5 s
		clk.Advance(5 * time.Second)
		if !a.Step() || b.Step() {
			t.Fatalf("round %d: A should keep the lease", i)
		}
	}
	if a.Token() != 1 {
		t.Fatal("renewals must not change the token")
	}
	clk.Advance(ttl) // A pauses through its whole lease
	if a.IsLeader() {
		t.Fatal("A's own clock says the lease is over")
	}
	if !b.Step() || b.Token() != 2 {
		t.Fatalf("B did not take over (token %d)", b.Token())
	}
	if a.Step() {
		t.Fatal("A must not get the lease back while B holds it")
	}
}

func TestLeaseNodeResign(t *testing.T) {
	clk := NewFakeClock(t0)
	svc := NewLockService(clk)
	a := NewLeaseNode("A", svc, clk, ttl)
	b := NewLeaseNode("B", svc, clk, ttl)
	if err := a.Resign(); !errors.Is(err, ErrLeaseLost) {
		t.Fatal("resigned without a lease")
	}
	a.Step()
	if err := a.Resign(); err != nil {
		t.Fatal(err)
	}
	if a.IsLeader() || !b.Step() {
		t.Fatal("B should lead at once after A resigns")
	}
}

func TestLeaseFencingStopsPausedLeader(t *testing.T) {
	clk := NewFakeClock(t0)
	svc := NewLockService(clk)
	a := NewLeaseNode("A", svc, clk, ttl)
	b := NewLeaseNode("B", svc, clk, ttl)
	store := NewFencedStorage()
	a.Step()
	decided := a.IsLeader()
	clk.Advance(15 * time.Second) // GC pause
	b.Step()
	if err := b.Write(store, "x", "from B"); err != nil {
		t.Fatal(err)
	}
	if !decided {
		t.Fatal("setup: A believed it led before the pause")
	}
	if err := a.Write(store, "x", "from A"); !errors.Is(err, ErrFenced) {
		t.Fatalf("paused leader's write got through: %v", err)
	}
	if v, _ := store.Read("x"); v != "from B" {
		t.Fatalf("value %q", v)
	}
}

func TestLeaseStatus(t *testing.T) {
	clk := NewFakeClock(t0)
	svc := NewLockService(clk)
	a := NewLeaseNode("A", svc, clk, ttl)
	if s := a.Status(); s.Leader || s.Holder != "" || s.Token != 0 {
		t.Fatalf("%+v", s)
	}
	a.Step()
	clk.Advance(3 * time.Second)
	if s := a.Status(); !s.Leader || s.Holder != "A" || s.Token != 1 || s.ExpireMs != 7000 {
		t.Fatalf("%+v", s)
	}
}

func TestSystemClockMovesForward(t *testing.T) {
	var c Clock = SystemClock{}
	if c.Now().IsZero() {
		t.Fatal("zero time")
	}
	n := NewLeaseNode("A", NewLockService(nil), nil, time.Hour)
	if !n.Step() || !n.IsLeader() {
		t.Fatal("a node on the system clock should lead an empty lock")
	}
}
