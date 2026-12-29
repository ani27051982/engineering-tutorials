// Unit tests for fallback.go and the consistency choice it makes: bounded
// staleness. The stale-read anomaly is shown on purpose.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestFallbackOrderCacheDegradedDefault(t *testing.T) {
	clock := NewManualClock(Epoch)
	var seen []Source
	f := &Fallback[string]{
		Cache:    NewStaleCache[string](time.Minute, 0, clock),
		Degraded: func(k string) (string, bool) { return "degraded " + k, k != "nodegraded" },
		Default:  func(string) string { return "default" },
		OnAnswer: func(_ string, s Source) { seen = append(seen, s) },
	}
	ok := func(context.Context) (string, error) { return "fresh", nil }
	fail := func(context.Context) (string, error) { return "", errTest }
	ctx := context.Background()
	if a, _ := f.Get(ctx, "k", ok); a.Source != SourcePrimary || a.Value != "fresh" {
		t.Fatal(a)
	}
	clock.Advance(10 * time.Second)
	if a, _ := f.Get(ctx, "k", fail); a.Source != SourceCache || a.Value != "fresh" || a.Age != 10*time.Second || a.Err == nil {
		t.Fatalf("%+v", a)
	}
	if a, _ := f.Get(ctx, "other", fail); a.Source != SourceDegraded {
		t.Fatalf("%+v", a)
	}
	if a, err := f.Get(ctx, "nodegraded", fail); a.Source != SourceDefault || err != nil {
		t.Fatalf("%+v", a)
	}
	if len(seen) != 4 {
		t.Fatal(seen)
	}
}

func TestFallbackWithNothingReturnsTheError(t *testing.T) {
	f := &Fallback[int]{}
	a, err := f.Get(context.Background(), "k", func(context.Context) (int, error) { return 0, errTest })
	if !errors.Is(err, errTest) || a.Source != SourceNone {
		t.Fatalf("%+v %v", a, err)
	}
}

func TestFallbackCoversRejections(t *testing.T) {
	f := &Fallback[int]{Default: func(string) int { return 7 }}
	a, err := f.Get(context.Background(), "k", func(context.Context) (int, error) {
		return 0, &RejectedError{Breaker: "b", State: Open}
	})
	if err != nil || a.Value != 7 {
		t.Fatalf("%+v %v", a, err)
	}
}

// Consistency: a fallback from the cache is an eventually consistent read.
// This test shows the anomaly it allows (the caller reads a price the
// dependency has already changed) and the bound that limits it.
func TestStaleReadAnomalyIsBoundedByMaxStale(t *testing.T) {
	clock := NewManualClock(Epoch)
	truth := 1999
	down := false
	f := &Fallback[int]{Cache: NewStaleCache[int](60*time.Second, 0, clock)}
	read := func() (Answer[int], error) {
		return f.Get(context.Background(), "sku-1", func(context.Context) (int, error) {
			if down {
				return 0, errTest
			}
			return truth, nil
		})
	}
	if a, _ := read(); a.Value != 1999 {
		t.Fatal(a)
	}
	down = true
	truth = 2499 // the dependency changed the price while we cannot reach it
	clock.Advance(30 * time.Second)
	a, err := read()
	if err != nil || a.Value != 1999 || a.Source != SourceCache {
		t.Fatalf("expected the stale read: %+v %v", a, err)
	}
	if a.Value == truth {
		t.Fatal("not stale?")
	}
	clock.Advance(31 * time.Second) // 61 s old: past the bound
	if _, err := read(); err == nil {
		t.Fatal("a value older than MaxStale was served")
	}
	down = false
	if a, _ := read(); a.Value != 2499 || a.Source != SourcePrimary {
		t.Fatalf("%+v", a)
	}
}

func TestStaleCacheSizeCap(t *testing.T) {
	c := NewStaleCache[int](0, 2, NewManualClock(Epoch))
	c.Put("a", 1)
	c.Put("b", 2)
	c.Put("a", 3) // update, no eviction
	c.Put("c", 4) // evicts a, the oldest insert
	if _, _, ok := c.Get("a"); ok || c.Len() != 2 {
		t.Fatal("cap not enforced")
	}
	if v, _, ok := c.Get("c"); !ok || v != 4 {
		t.Fatal("c")
	}
}

// A 404 removes the cached value, and an answer that was already on its way
// when the 404 arrived must not bring it back.
func TestLateAnswerDoesNotUndoANotFound(t *testing.T) {
	clock := NewManualClock(Epoch)
	f := &Fallback[int]{Cache: NewStaleCache[int](time.Minute, 0, clock)}
	ctx := context.Background()
	answer := func(v int, err error) func(context.Context) (int, error) {
		return func(context.Context) (int, error) { return v, err }
	}
	gone := NotAFailure(&StatusError{Code: 404})
	_, _ = f.Get(ctx, "k", answer(1999, nil))
	clock.Advance(time.Second)
	_, _ = f.Get(ctx, "k", func(context.Context) (int, error) {
		clock.Advance(time.Second)
		_, _ = f.Get(ctx, "k", answer(0, gone)) // asked later, answered sooner
		return 1999, nil
	})
	if a, err := f.Get(ctx, "k", answer(0, errTest)); err == nil {
		t.Fatalf("a deleted product came back from the cache: %+v", a)
	}
	clock.Advance(time.Second)
	_, _ = f.Get(ctx, "k", answer(2499, nil)) // the product exists again
	if a, err := f.Get(ctx, "k", answer(0, errTest)); err != nil || a.Value != 2499 {
		t.Fatalf("%+v %v", a, err)
	}
	_, _ = f.Get(ctx, "k", answer(0, NotAFailure(&StatusError{Code: 403})))
	if a, err := f.Get(ctx, "k", answer(0, errTest)); err != nil || a.Value != 2499 {
		t.Fatalf("only 404 and 410 say the value is gone: %+v %v", a, err)
	}
}
