// Unit tests for window.go (count and time windows) and clock.go.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"math/rand/v2"
	"testing"
	"time"
)

func newRand(seed uint64) *rand.Rand { return rand.New(rand.NewPCG(seed, 99)) }

func TestStatsRates(t *testing.T) {
	s := Stats{Calls: 8, Failures: 2, Slow: 4}
	if s.FailureRate() != 25 || s.SlowRate() != 50 {
		t.Fatalf("%v %v", s.FailureRate(), s.SlowRate())
	}
	if (Stats{}).FailureRate() != 0 || (Stats{}).SlowRate() != 0 {
		t.Fatal("empty stats")
	}
}

func TestCountWindowKeepsLastNCalls(t *testing.T) {
	w := NewCountWindow(4)
	for _, f := range []bool{true, true, false, false} {
		w.Record(Epoch, f, f)
	}
	if s := w.Stats(Epoch); s != (Stats{Calls: 4, Failures: 2, Slow: 2}) {
		t.Fatalf("%+v", s)
	}
	w.Record(Epoch, false, false) // pushes out the first failure
	w.Record(Epoch, false, false) // and the second
	if s := w.Stats(Epoch); s != (Stats{Calls: 4}) {
		t.Fatalf("%+v", s)
	}
	w.Reset()
	if s := w.Stats(Epoch); s != (Stats{}) {
		t.Fatalf("after reset %+v", s)
	}
	if NewCountWindow(0).Describe() != "last 1 calls" {
		t.Fatal("size floor")
	}
}

func TestCountWindowMatchesNaiveModel(t *testing.T) {
	rng := newRand(1)
	w := NewCountWindow(7)
	var all []Stats
	for i := 0; i < 500; i++ {
		f, s := rng.IntN(3) == 0, rng.IntN(4) == 0
		w.Record(Epoch, f, s)
		all = append(all, Stats{Calls: 1, Failures: b2i(f), Slow: b2i(s)})
		var want Stats
		for _, x := range all[max(0, len(all)-7):] {
			want.Calls += x.Calls
			want.Failures += x.Failures
			want.Slow += x.Slow
		}
		if got := w.Stats(Epoch); got != want {
			t.Fatalf("step %d: got %+v want %+v", i, got, want)
		}
	}
}

func b2i(b bool) int {
	if b {
		return 1
	}
	return 0
}

func TestTimeWindowRollsBuckets(t *testing.T) {
	w := NewTimeWindow(3, time.Second)
	at := func(ms int) time.Time { return Epoch.Add(time.Duration(ms) * time.Millisecond) }
	w.Record(at(100), true, false)
	w.Record(at(1100), false, true)
	w.Record(at(2100), false, false)
	if s := w.Stats(at(2500)); s != (Stats{Calls: 3, Failures: 1, Slow: 1}) {
		t.Fatalf("%+v", s)
	}
	// At 3.0 s the bucket [0 s, 1 s) has left the 3 s window.
	if s := w.Stats(at(3000)); s != (Stats{Calls: 2, Slow: 1}) {
		t.Fatalf("%+v", s)
	}
	// Recording at 3.5 s reuses the slot of [0 s, 1 s) and clears it.
	w.Record(at(3500), false, false)
	if s := w.Stats(at(3500)); s != (Stats{Calls: 3, Slow: 1}) {
		t.Fatalf("%+v", s)
	}
	if s := w.Stats(at(60000)); s != (Stats{}) {
		t.Fatalf("a minute later %+v", s)
	}
	if w.Describe() != "last 3s in 3 buckets of 1s" {
		t.Fatal(w.Describe())
	}
}

func TestManualClock(t *testing.T) {
	c := NewManualClock(Epoch)
	c.Advance(time.Second)
	c.Advance(-time.Hour) // ignored
	c.Set(Epoch)          // earlier: ignored
	if c.Since(Epoch) != time.Second {
		t.Fatal(c.Now())
	}
	if RealClock().Now().IsZero() {
		t.Fatal("real clock")
	}
}

func TestTimeWindowWorksBefore1970(t *testing.T) {
	for _, start := range []time.Time{{}, time.Unix(-3, 500), time.Unix(0, 0)} {
		w := NewTimeWindow(3, time.Second)
		for i := 0; i < 7; i++ {
			at := start.Add(time.Duration(i) * time.Second)
			w.Record(at, true, false)
			if s := w.Stats(at); s.Calls != min(i+1, 3) {
				t.Fatalf("from %s, second %d: %+v", start, i, s)
			}
		}
	}
}
