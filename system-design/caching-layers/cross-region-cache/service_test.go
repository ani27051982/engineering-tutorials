// Unit tests for service.go below HTTP: configuration, the background pump,
// calls to the main region that fail on the way, and warming.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"
)

// newService is a service on a manual clock: waiting moves the clock and
// lets the streams deliver. hook, if set, runs after every wait.
func newService(t *testing.T, cfg ServiceConfig, hook func(*Service)) (*Service, *ManualClock) {
	t.Helper()
	clock := NewManualClock(Epoch)
	var s *Service
	cfg.Clock, cfg.Items = clock, 2
	cfg.Sleep = func(_ context.Context, d time.Duration) {
		clock.Advance(d)
		s.Pump()
		if hook != nil {
			hook(s)
		}
	}
	s, err := NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return s, clock
}

var ctx = context.Background()

func TestNewServiceDefaultsAndErrors(t *testing.T) {
	s, err := NewService(ServiceConfig{})
	if err != nil {
		t.Fatal(err)
	}
	if s.Main().Pos() != 100 || s.Region("ap-south").RTT() != 190*time.Millisecond || !s.Region("us-east").IsMain() || s.Region("mars") != nil {
		t.Fatalf("defaults: %d rows", s.Main().Pos())
	}
	for want, cfg := range map[string]ServiceConfig{
		"mode must be one of":                {Mode: "maybe"},
		"listed twice":                       {Regions: []RegionConfig{{Name: "a", IsMain: true}, {Name: "a"}}},
		"one region must be the main region": {Regions: []RegionConfig{{Name: "a"}}},
	} {
		if _, err := NewService(cfg); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("want %q, got %v", want, err)
		}
	}
}

func TestSleepEndsWithItsContext(t *testing.T) {
	ended, cancel := context.WithCancel(ctx)
	cancel()
	start := time.Now()
	sleep(ended, time.Hour)
	sleep(ctx, time.Millisecond)
	if d := time.Since(start); d < time.Millisecond || d > time.Minute {
		t.Fatalf("slept for %v", d)
	}
}

func TestStartPumpsUntilClose(t *testing.T) {
	s, err := NewService(ServiceConfig{Items: 1, Regions: []RegionConfig{{Name: "us", IsMain: true}, {Name: "eu", Lag: time.Millisecond}}})
	if err != nil {
		t.Fatal(err)
	}
	s.Start(time.Millisecond)
	s.Main().Write("item-0", "new", time.Now())
	deadline := time.Now().Add(10 * time.Second)
	for s.Region("eu").Stats(time.Now()).Backlog > 0 {
		if time.Now().After(deadline) {
			t.Fatal("the background pump delivers nothing")
		}
		time.Sleep(time.Millisecond)
	}
	s.Close()
	s.Pump()
	if n := s.Main().LogLen(); n != 0 {
		t.Fatalf("%d records kept although every region has them", n)
	}
	s.Main().Write("item-0", "after Close", time.Now().Add(-time.Hour))
	time.Sleep(5 * time.Millisecond)
	if s.Region("eu").Stats(time.Now()).Backlog != 1 {
		t.Fatal("still pumping after Close")
	}
}

func TestWriteWhoseAnswerIsLostKeepsItsMarker(t *testing.T) {
	waits := 0
	s, clock := newService(t, ServiceConfig{}, func(s *Service) {
		if waits++; waits == 2 { // the first wait is the way there, the second the way back
			s.Link("eu-west").SetDown(true)
		}
	})
	eu := s.Region("eu-west")
	both, _ := ParseMode(ModeBoth)
	if _, err := s.Put(ctx, eu, both, "item-0", "new", 0); !errors.Is(err, ErrUnknownOutcome) {
		t.Fatalf("err %v", err)
	}
	if s.Main().Pos() != 3 || eu.Stats(clock.Now()).Markers != 1 {
		t.Fatalf("log at %d, %d markers: the write committed, so readers must be warned", s.Main().Pos(), eu.Stats(clock.Now()).Markers)
	}
	if took := clock.Now().Sub(Epoch); took != 500*time.Millisecond {
		t.Fatalf("gave up after %v, want the timeout", took)
	}
	s.Link("eu-west").SetDown(false)
	if a, err := s.Get(ctx, eu, both, "item-0", 0, false); err != nil || a.Source != SourceMain || a.Value != "new" {
		t.Fatalf("%+v %v", a, err)
	}
}

func TestReadWhoseAnswerIsLostFallsBack(t *testing.T) {
	waits := 0
	s, _ := newService(t, ServiceConfig{}, func(s *Service) {
		if waits++; waits == 1 {
			s.Link("eu-west").SetDown(true)
		}
	})
	a, err := s.Get(ctx, s.Region("eu-west"), Protection{AlwaysMain: true}, "item-0", 0, false)
	if err != nil || a.Source != SourceStale || a.Why != WhyAlways || a.Version != 1 {
		t.Fatalf("%+v %v", a, err)
	}
}

func TestBreakerStopsPayingTheTimeout(t *testing.T) {
	s, clock := newService(t, ServiceConfig{}, nil)
	eu := s.Region("eu-west")
	s.Link("eu-west").SetDown(true)
	var took []time.Duration
	for i := 0; i < 5; i++ {
		start := clock.Now()
		if _, err := s.Get(ctx, eu, Protection{AlwaysMain: true}, "item-0", 0, true); !errors.Is(err, ErrMainUnreachable) {
			t.Fatalf("strict read %d: %v", i, err)
		}
		took = append(took, clock.Now().Sub(start))
	}
	if took[2] != 500*time.Millisecond || took[3] != 0 || took[4] != 0 {
		t.Fatalf("reads took %v: three timeouts, then answers at once", took)
	}
	if n := s.Link("eu-west").FastFails(); n != 2 {
		t.Fatalf("%d calls failed fast", n)
	}
}

func TestWarmingCopiesFromTheOtherRegionAndRespectsDeletesAndTokens(t *testing.T) {
	s, clock := newService(t, ServiceConfig{}, nil)
	eu, ap := s.Region("eu-west"), s.Region("ap-south")
	get := func(r *Region, mode string, token int64) Answer {
		t.Helper()
		p, _ := ParseMode(mode)
		a, err := s.Get(ctx, r, p, "item-0", token, false)
		if err != nil {
			t.Fatal(err)
		}
		return a
	}
	s.WarmFrom("ap-south", eu)
	if a := get(ap, ModeNone, 0); a.Source != SourceLocal {
		t.Fatalf("nothing to copy yet: %+v", a)
	}
	ap.Flush()
	get(eu, ModeNone, 0)
	if a := get(ap, ModeNone, 0); a.Source != SourceWarm || a.Value != "value of item-0" {
		t.Fatalf("not copied: %+v", a)
	}
	// A write from ap-south: eu-west still caches the old value, and
	// ap-south's own delete must refuse the copy.
	w, err := s.Put(ctx, ap, Protection{}, "item-0", "new", 0)
	if err != nil {
		t.Fatal(err)
	}
	if e, ok := eu.Peek("item-0", clock.Now()); !ok || e.Version != 1 {
		t.Fatalf("the test needs the old value in eu-west, has %+v", e)
	}
	if a := get(ap, ModeNone, 0); a.Source != SourceLocal {
		t.Fatalf("after the write: %+v", a)
	}
	if got := s.fills.Value("ap-south", string(TooOld)); got != 2 { // the copy and the replica's row
		t.Fatalf("%v values refused", got)
	}
	// Caught up, and eu-west caches the new value.
	clock.Advance(5 * time.Second)
	s.Pump()
	get(eu, ModeNone, 0)
	ap.Flush()
	if a := get(ap, ModeToken, w.Token); a.Source != SourceWarm || a.Version != w.Version {
		t.Fatalf("a copy as new as the token: %+v", a)
	}
	s.WarmFrom("ap-south", nil)
	ap.Flush()
	if a := get(ap, ModeNone, 0); a.Source != SourceLocal {
		t.Fatalf("warming is off: %+v", a)
	}
}

func TestAWarmCopyOlderThanTheTokenIsNotTheAnswer(t *testing.T) {
	s, clock := newService(t, ServiceConfig{}, nil)
	eu, ap := s.Region("eu-west"), s.Region("ap-south")
	if _, err := s.Get(ctx, eu, Protection{}, "item-0", 0, false); err != nil {
		t.Fatal(err)
	}
	eu.PauseStream() // eu-west falls behind, ap-south does not
	c := s.Main().Write("item-1", "new", clock.Now())
	clock.Advance(3 * time.Second)
	s.Pump()
	s.WarmFrom("ap-south", eu)
	a, err := s.Get(ctx, ap, Protection{Token: true}, "item-0", c.Pos, false)
	if err != nil || a.Source != SourceLocal || a.Token != c.Pos {
		t.Fatalf("%+v %v: eu-west cannot prove its entry", a, err)
	}
}

func TestTheMainRegionForgetsItsEntryWithTheCommit(t *testing.T) {
	s, err := NewService(ServiceConfig{Items: 1, Clock: NewManualClock(Epoch), Sleep: func(context.Context, time.Duration) {}}) // nothing pumps
	if err != nil {
		t.Fatal(err)
	}
	us := s.Region("us-east")
	if _, err := s.Get(ctx, us, Protection{}, "item-0", 0, false); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Put(ctx, s.Region("eu-west"), Protection{}, "item-0", "new", 0); err != nil {
		t.Fatal(err)
	}
	if a, err := s.Get(ctx, us, Protection{}, "item-0", 0, false); err != nil || a.Value != "new" {
		t.Fatalf("%+v %v", a, err)
	}
}
