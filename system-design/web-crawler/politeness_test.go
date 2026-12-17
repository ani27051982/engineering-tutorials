// Unit tests for politeness.go: the delay follows response time, backs off
// on 429/503 and honours Retry-After; the DNS cache answers repeats and
// caches failures.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"net/http"
	"testing"
	"time"
)

func TestDelayFollowsResponseTime(t *testing.T) {
	p := NewPoliteness(PolitenessConfig{})
	if d := p.Delay("a.test"); d != time.Second {
		t.Fatalf("default %v", d)
	}
	// A fast server: the 1 s floor applies.
	next := p.Observe("a.test", t0, 50*time.Millisecond, 200, 0)
	if next != t0.Add(time.Second) {
		t.Fatalf("next %v", next.Sub(t0))
	}
	// The server slows to 2 s per page: the delay grows towards 4 x 2 s.
	for i := 0; i < 20; i++ {
		p.Observe("a.test", t0, 2*time.Second, 200, 0)
	}
	if d := p.Delay("a.test"); d < 7*time.Second || d > 8*time.Second {
		t.Fatalf("slow server delay %v", d)
	}
}

func TestRobotsDelayIsAFloor(t *testing.T) {
	p := NewPoliteness(PolitenessConfig{MaxDelay: 5 * time.Second})
	p.SetRobotsDelay("a.test", 10*time.Second)
	if d := p.Delay("a.test"); d != 10*time.Second {
		t.Fatalf("robots floor %v", d)
	}
}

func TestBackoffOn429HonoursRetryAfterThenRecovers(t *testing.T) {
	p := NewPoliteness(PolitenessConfig{})
	next := p.Observe("a.test", t0, 100*time.Millisecond, http.StatusTooManyRequests, 30*time.Second)
	if next != t0.Add(30*time.Second) {
		t.Fatalf("Retry-After ignored: next in %v", next.Sub(t0))
	}
	// Without Retry-After a 503 doubles the delay again.
	next = p.Observe("a.test", t0, 100*time.Millisecond, http.StatusServiceUnavailable, 0)
	if p.Strikes("a.test") != 2 || next.Sub(t0) != 30*time.Second {
		t.Fatalf("strikes %d next %v", p.Strikes("a.test"), next.Sub(t0))
	}
	if d := p.Delay("a.test"); d != 4*time.Second {
		t.Fatalf("delay after two strikes %v", d)
	}
	// Successes halve the back-off: 2 s, then 1 s.
	p.Observe("a.test", t0.Add(time.Minute), 100*time.Millisecond, 200, 0)
	if d := p.Delay("a.test"); d != 2*time.Second || p.Strikes("a.test") != 0 {
		t.Fatalf("after one success %v", d)
	}
	p.Observe("a.test", t0.Add(time.Minute), 100*time.Millisecond, 200, 0)
	if d := p.Delay("a.test"); d != time.Second {
		t.Fatalf("after two successes %v", d)
	}
}

func TestRetryAfterIsCapped(t *testing.T) {
	p := NewPoliteness(PolitenessConfig{MaxRetryAfter: time.Minute})
	next := p.Observe("a.test", t0, 0, 503, 24*time.Hour)
	if next.Sub(t0) != time.Minute {
		t.Fatalf("pause %v", next.Sub(t0))
	}
}

func TestParseRetryAfter(t *testing.T) {
	if d := ParseRetryAfter("120", t0); d != 2*time.Minute {
		t.Fatal(d)
	}
	date := t0.Add(90 * time.Second).Format(http.TimeFormat)
	if d := ParseRetryAfter(date, t0); d != 90*time.Second {
		t.Fatal(d)
	}
	for _, bad := range []string{"", "soon", "-5"} {
		if d := ParseRetryAfter(bad, t0); d != 0 {
			t.Fatalf("%q -> %v", bad, d)
		}
	}
}

type fakeResolver struct {
	calls int
	addrs map[string]string
}

func (r *fakeResolver) LookupHost(_ context.Context, host string) ([]string, error) {
	r.calls++
	if a, ok := r.addrs[host]; ok {
		return []string{a}, nil
	}
	return nil, errors.New("no such host")
}

func TestDNSCacheAnswersRepeatsAndCachesFailures(t *testing.T) {
	clk := NewFakeClock(t0)
	r := &fakeResolver{addrs: map[string]string{"a.test": "10.0.0.1"}}
	d := NewDNSCache(r, clk)
	for i := 0; i < 5; i++ {
		if a, err := d.Lookup(context.Background(), "a.test"); err != nil || a != "10.0.0.1" {
			t.Fatal(a, err)
		}
		if _, err := d.Lookup(context.Background(), "dead.test"); err == nil {
			t.Fatal("dead.test resolved")
		}
	}
	if r.calls != 2 {
		t.Fatalf("resolver called %d times, want 2", r.calls)
	}
	clk.Advance(2 * time.Minute) // the failure expires, the answer does not
	_, _ = d.Lookup(context.Background(), "dead.test")
	_, _ = d.Lookup(context.Background(), "a.test")
	if r.calls != 3 {
		t.Fatalf("resolver called %d times, want 3", r.calls)
	}
	if ip, _ := d.Lookup(context.Background(), "127.0.0.1"); ip != "127.0.0.1" || r.calls != 3 {
		t.Fatal("IP literal went to the resolver")
	}
	st := d.Stats()
	if st.Lookups != 12 || st.Resolved != 3 || st.Hits != 9 || st.Failures != 2 {
		t.Fatalf("stats %+v", st)
	}
}
