// Unit tests for outlier.go: consecutive 5xx, growing ejection time,
// success-rate and failure-percentage ejection, and the ejection cap.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"testing"
	"time"
)

func TestOutlierConsecutive5xxEjectsAndEjectionTimeGrows(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 100
	bs := pool(2)
	o := NewOutlierDetector(cfg, clk.now, bs...)
	a := bs[0]
	for i := 0; i < 4; i++ {
		if o.Record(a, false) != nil {
			t.Fatalf("ejected after %d failures", i+1)
		}
	}
	o.Record(a, true) // one success resets the count
	for i := 0; i < 4; i++ {
		o.Record(a, false)
	}
	e := o.Record(a, false)
	if e == nil || e.Reason != "consecutive_5xx" || e.Multiple != 1 || e.Until.Sub(clk.now()) != 30*time.Second {
		t.Fatalf("first ejection %+v", e)
	}
	if o.Alive(a) {
		t.Fatal("ejected backend is alive")
	}
	clk.advance(30 * time.Second)
	if !o.Alive(a) {
		t.Fatal("not readmitted after 30 s")
	}
	for i := 0; i < 4; i++ {
		o.Record(a, false)
	}
	if e := o.Record(a, false); e == nil || e.Multiple != 2 || e.Until.Sub(clk.now()) != 60*time.Second {
		t.Fatalf("second ejection should last 2 x 30 s: %+v", e)
	}
}

func TestOutlierMultiplierDecaysAfterCleanIntervals(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 100
	cfg.Consecutive5xx = 1
	a := NewBackend("a", 1)
	o := NewOutlierDetector(cfg, clk.now, a)
	o.Record(a, false) // ejected once, 30 s
	clk.advance(30 * time.Second)
	o.Alive(a)
	// Whole clean intervals in rotation: the multiplier goes back to 0.
	for i := 0; i < 3; i++ {
		clk.advance(10 * time.Second)
		o.Record(a, true)
	}
	if e := o.Record(a, false); e == nil || e.Multiple != 1 {
		t.Fatalf("after clean intervals the ejection should be short again: %+v", e)
	}
}

// drive sends n requests per backend, failing fail(b, i).
func drive(o *OutlierDetector, clk *fakeClock, bs []*Backend, n int, step time.Duration, fail func(b *Backend, i int) bool) {
	for i := 0; i < n; i++ {
		clk.advance(step)
		for _, b := range bs {
			if o.Alive(b) {
				o.Record(b, !fail(b, i))
			}
		}
	}
}

func TestOutlierSuccessRateEjectsTheWorstOfFive(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 100
	bs := pool(5)
	o := NewOutlierDetector(cfg, clk.now, bs...)
	var got []Ejection
	o.OnEject(func(e Ejection) { got = append(got, e) })
	// b fails 3 in every 10 (never 5 in a row), the others never fail.
	drive(o, clk, bs, 200, 55*time.Millisecond, func(b *Backend, i int) bool { return b.Name == "b" && i%10 < 3 })
	if len(got) != 1 || got[0].Backend.Name != "b" || got[0].Reason != "success_rate" {
		t.Fatalf("ejections %+v", got)
	}
}

// With 4 backends one outlier is at most sqrt(3) = 1.73 standard
// deviations below the mean, so a 1.9 factor can never eject it. This is
// why the minimum host count matters and why failure percentage exists.
func TestOutlierSuccessRateCannotEjectInAPoolOfFour(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig()
	cfg.SuccessRateMinimumHosts = 4
	cfg.MaxEjectionPercent = 100
	bs := pool(4)
	o := NewOutlierDetector(cfg, clk.now, bs...)
	drive(o, clk, bs, 200, 55*time.Millisecond, func(b *Backend, i int) bool { return b.Name == "d" && i%5 < 4 })
	if n := len(o.Ejected()); n != 0 {
		t.Fatalf("%d ejected; an 80%% failing host is not a 1.9-sigma outlier among 4", n)
	}

	cfg.FailurePercentageThreshold = 50
	cfg.FailurePercentageMinimumHosts = 3
	cfg.FailurePercentageRequestVolume = 50
	clk2 := newFakeClock()
	o2 := NewOutlierDetector(cfg, clk2.now, bs...)
	drive(o2, clk2, bs, 200, 55*time.Millisecond, func(b *Backend, i int) bool { return b.Name == "d" && i%5 < 4 })
	if ej := o2.Ejected(); len(ej) != 1 || ej[0].Name != "d" {
		t.Fatalf("failure percentage should eject d: %v", ej)
	}
}

func TestOutlierMaxEjectionPercentKeepsCapacity(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig() // 10%: with 3 backends, still one may go
	bs := pool(3)
	o := NewOutlierDetector(cfg, clk.now, bs...)
	for i := 0; i < 5; i++ {
		for _, b := range bs {
			o.Record(b, false)
		}
	}
	if len(o.Ejected()) != 1 || o.Skipped() != 2 {
		t.Fatalf("ejected %v skipped %d", o.Ejected(), o.Skipped())
	}
}

func TestOutlierRequestVolumeGuardsAgainstTinySamples(t *testing.T) {
	clk := newFakeClock()
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 100
	bs := pool(6)
	o := NewOutlierDetector(cfg, clk.now, bs...)
	// 20 requests each in an interval: below the 100-request volume, so
	// one bad host cannot be judged on statistics yet.
	drive(o, clk, bs, 20, 500*time.Millisecond, func(b *Backend, i int) bool { return b.Name == "a" && i%2 == 0 })
	if len(o.Ejected()) != 0 {
		t.Fatalf("ejected on too little data: %v", o.Ejected())
	}
}

// Envoy's rule has no lower bar, and this shows what that means: when every
// peer is perfect, one error in 1,000 requests is a "statistical outlier".
func TestOutlierSuccessRateEjectsForASingleErrorWhenPeersArePerfect(t *testing.T) {
	clk := newFakeClock()
	bs := pool(6)
	o := NewOutlierDetector(DefaultOutlierConfig(), clk.now, bs...)
	for i := 0; i < 1000; i++ {
		for _, b := range bs {
			o.Record(b, !(b == bs[0] && i == 500))
		}
	}
	clk.advance(10 * time.Second)
	if got := o.Ejected(); o.Alive(bs[0]) {
		t.Fatalf("ejected %v; if a minimum failure rate was added, the README's trade-off table changes too", got)
	}
}
