// Unit tests for bulkhead.go in the bulkhead package.
//
// Author: Animesh Kumar Dubey

package bulkhead_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/bulkhead"
)

func mustNew(t *testing.T, maxConcurrent, maxQueue int) *bulkhead.Bulkhead {
	t.Helper()
	b, err := bulkhead.New("payments", maxConcurrent, maxQueue)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func acquire(t *testing.T, b *bulkhead.Bulkhead, id string) bulkhead.Admission {
	t.Helper()
	a, err := b.Acquire(id)
	if err != nil {
		t.Fatal(err)
	}
	return a
}

func TestSlotsThenQueueThenRejection(t *testing.T) {
	b := mustNew(t, 2, 1)
	var got []string
	for _, id := range []string{"a", "b", "c", "d"} {
		got = append(got, acquire(t, b, id).String())
	}
	if want := []string{"active", "active", "queued", "rejected"}; !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
	if b.ActiveCount() != 2 || b.QueuedCount() != 1 || b.RejectedCount() != 1 || !b.IsSaturated() {
		t.Fatalf("counts: active=%d queued=%d rejected=%d", b.ActiveCount(), b.QueuedCount(), b.RejectedCount())
	}
}

func TestReleasePromotesTheOldestQueuedCall(t *testing.T) {
	b := mustNew(t, 1, 3)
	for _, id := range []string{"a", "b", "c"} {
		acquire(t, b, id)
	}
	for _, step := range []struct{ release, promoted string }{{"a", "b"}, {"b", "c"}, {"c", ""}} {
		p, ok, err := b.Release(step.release)
		if err != nil || p != step.promoted || ok != (step.promoted != "") {
			t.Fatalf("Release(%q) = %q, %v, %v", step.release, p, ok, err)
		}
	}
	if b.ActiveCount() != 0 || b.IsSaturated() {
		t.Fatal("expected an empty bulkhead")
	}
}

func TestExecuteRunsInASlotAndAlwaysReleasesIt(t *testing.T) {
	b := mustNew(t, 1, 0)
	seen := 0
	if err := b.Execute(func() error { seen = b.ActiveCount(); return nil }); err != nil || seen != 1 {
		t.Fatalf("err=%v seen=%d", err, seen)
	}
	boom := errors.New("boom")
	if err := b.Execute(func() error { return boom }); !errors.Is(err, boom) {
		t.Fatalf("got %v", err)
	}
	func() {
		defer func() { _ = recover() }()
		_ = b.Execute(func() error { panic("crash") })
	}()
	if b.ActiveCount() != 0 {
		t.Fatalf("slot leaked: %d active", b.ActiveCount())
	}
}

func TestExecuteRejectsWhenFullWithoutRunningOrQueueing(t *testing.T) {
	b := mustNew(t, 1, 5)
	acquire(t, b, "slow-call")
	ran := false
	err := b.Execute(func() error { ran = true; return nil })
	if !errors.Is(err, bulkhead.ErrBulkheadFull) || ran {
		t.Fatalf("err=%v ran=%v", err, ran)
	}
	if b.QueuedCount() != 0 || b.RejectedCount() != 1 {
		t.Fatalf("queued=%d rejected=%d", b.QueuedCount(), b.RejectedCount())
	}
}

func TestRegistryIsolatesDependencies(t *testing.T) {
	r := bulkhead.NewRegistry()
	payments, _ := r.Register("payments", 1, 0)
	catalog, _ := r.Register("catalog", 1, 0)
	acquire(t, payments, "p1")
	if a := acquire(t, payments, "p2"); a != bulkhead.Rejected {
		t.Fatalf("payments p2: %v", a)
	}
	if a := acquire(t, catalog, "c1"); a != bulkhead.Active {
		t.Fatalf("catalog c1: %v", a)
	}
	if got, _ := r.Get("payments"); got != payments {
		t.Fatal("Get returned another bulkhead")
	}
	if names := r.Names(); !reflect.DeepEqual(names, []string{"catalog", "payments"}) {
		t.Fatalf("names %v", names)
	}
}

func TestErrors(t *testing.T) {
	if _, err := bulkhead.New("x", 0, 1); !errors.Is(err, bulkhead.ErrInvalidConfig) {
		t.Errorf("maxConcurrent 0: %v", err)
	}
	if _, err := bulkhead.New("x", 1, -1); !errors.Is(err, bulkhead.ErrInvalidConfig) {
		t.Errorf("maxQueue -1: %v", err)
	}
	b := mustNew(t, 1, 1)
	acquire(t, b, "a")
	acquire(t, b, "b")
	for _, id := range []string{"a", "b"} {
		if _, err := b.Acquire(id); !errors.Is(err, bulkhead.ErrDuplicateCall) {
			t.Errorf("Acquire(%q): %v", id, err)
		}
	}
	for _, id := range []string{"b", "nobody"} {
		if _, _, err := b.Release(id); !errors.Is(err, bulkhead.ErrNotActive) {
			t.Errorf("Release(%q): %v", id, err)
		}
	}
	r := bulkhead.NewRegistry()
	_, _ = r.Register("payments", 1, 0)
	if _, err := r.Register("payments", 2, 0); !errors.Is(err, bulkhead.ErrDuplicateName) {
		t.Errorf("duplicate: %v", err)
	}
	if _, err := r.Get("shipping"); !errors.Is(err, bulkhead.ErrUnknownBulkhead) {
		t.Errorf("unknown: %v", err)
	}
}
