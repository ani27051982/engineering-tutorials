// Unit tests for recrawl.go and the conditional GET in fetch.go.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"math"
	"math/rand/v2"
	"net/http"
	"testing"
	"time"
)

func TestChangeRateEstimatorIsCloseToTheTruth(t *testing.T) {
	// A page that changes on average every 6 hours, visited every 4 hours
	// for 6 months: the naive "changes seen / time" says every ~7 h.
	r := rand.New(rand.NewPCG(1, 2))
	rate := 1 / (6 * time.Hour).Seconds()
	h := &PageHistory{}
	now := t0
	nextChange := now.Add(time.Duration(r.ExpFloat64() / rate * float64(time.Second)))
	h.Observe(now, false)
	for i := 0; i < 1100; i++ {
		now = now.Add(4 * time.Hour)
		changed := false
		for !nextChange.After(now) {
			changed = true
			nextChange = nextChange.Add(time.Duration(r.ExpFloat64() / rate * float64(time.Second)))
		}
		h.Observe(now, changed)
	}
	got, ok := h.ChangeRate()
	if !ok {
		t.Fatal("no estimate")
	}
	naive := float64(h.Changes) / h.Observed.Seconds()
	if math.Abs(got-rate)/rate > 0.15 {
		t.Fatalf("estimate %.3g/s, truth %.3g/s", got, rate)
	}
	if math.Abs(naive-rate) < math.Abs(got-rate) {
		t.Fatalf("naive %.3g beat the estimator %.3g", naive, got)
	}
}

func TestPolicyRevisitsPagesThatChangeOftenSooner(t *testing.T) {
	p := RecrawlPolicy{}
	unknown := &PageHistory{}
	if p.Interval(unknown) != 24*time.Hour {
		t.Fatal("initial interval")
	}
	often := &PageHistory{Visits: 10, Changes: 9, Observed: 10 * 24 * time.Hour}
	never := &PageHistory{Visits: 10, Changes: 0, Observed: 10 * 24 * time.Hour}
	fast := &PageHistory{Visits: 10, Changes: 10, Observed: 10 * time.Minute}
	if a, b := p.Interval(often), p.Interval(never); a >= b || a > 24*time.Hour || b < 10*24*time.Hour {
		t.Fatalf("often %v never %v", a, b)
	}
	if p.Interval(fast) != time.Hour {
		t.Fatalf("min not applied: %v", p.Interval(fast))
	}
	if (RecrawlPolicy{Uniform: true}).Interval(often) != 24*time.Hour {
		t.Fatal("uniform")
	}
}

func TestQuietPageBacksOffStepByStepNotStraightToMax(t *testing.T) {
	p := RecrawlPolicy{ChangesPerVisit: 1}
	var h PageHistory
	h.Observe(t0, false)
	at := t0
	var got []time.Duration
	for i := 0; i < 4; i++ {
		at = at.Add(p.Interval(&h))
		h.Observe(at, false)
		got = append(got, p.Interval(&h))
	}
	want := []time.Duration{48 * time.Hour, 144 * time.Hour, 432 * time.Hour, 720 * time.Hour}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("intervals %v, want %v", got, want)
		}
	}
}

func TestSquareRootPolicyCompressesTheRange(t *testing.T) {
	p := RecrawlPolicy{ChangesPerVisit: 2, SquareRoot: true, Max: 365 * 24 * time.Hour}
	// Pages that change every 4 h and every 100 h (true rate, many visits).
	fast := &PageHistory{Visits: 1000, Changes: 1000 - int(1000*math.Exp(-0.25)), Observed: 1000 * time.Hour}
	slow := &PageHistory{Visits: 1000, Changes: int(1000 * (1 - math.Exp(-0.01))), Observed: 1000 * time.Hour}
	a, b := p.Interval(fast), p.Interval(slow)
	if a < 3*time.Hour || a > 5*time.Hour || b < 18*time.Hour || b > 22*time.Hour {
		t.Fatalf("sqrt intervals %v and %v, want about 4 h and 20 h", a, b)
	}
}

func TestRecrawlQueueOrdersByDueTime(t *testing.T) {
	var q RecrawlQueue
	q.Schedule("b", t0.Add(2*time.Hour))
	q.Schedule("a", t0.Add(time.Hour))
	q.Schedule("c", t0.Add(time.Hour))
	if _, _, ok := q.PopDue(t0); ok {
		t.Fatal("nothing is due yet")
	}
	var got []string
	for {
		u, _, ok := q.PopDue(t0.Add(3 * time.Hour))
		if !ok {
			break
		}
		got = append(got, u)
	}
	if len(got) != 3 || got[0] != "a" || got[1] != "c" || got[2] != "b" {
		t.Fatalf("order %v", got)
	}
}

func TestConditionalGetReturns304WithoutABody(t *testing.T) {
	page := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("ETag", `"v1"`)
		w.Header().Set("Last-Modified", "Thu, 01 Jan 2026 00:00:00 GMT")
		if r.Header.Get("If-None-Match") == `"v1"` {
			w.WriteHeader(http.StatusNotModified)
			return
		}
		w.Header().Set("Content-Type", "text/html")
		_, _ = w.Write([]byte("<p>the page</p>"))
	})
	f := &HandlerFetcher{Hosts: map[string]http.Handler{"s.test": page}}
	first, err := f.FetchIf(context.Background(), "http://s.test/", Validators{})
	if err != nil || first.Status != 200 || first.ETag != `"v1"` || len(first.Body) == 0 {
		t.Fatalf("first %+v %v", first, err)
	}
	again, err := f.FetchIf(context.Background(), "http://s.test/", Validators{ETag: first.ETag, LastModified: first.LastModified})
	if err != nil || again.Status != http.StatusNotModified || len(again.Body) != 0 {
		t.Fatalf("again %+v %v", again, err)
	}
}
