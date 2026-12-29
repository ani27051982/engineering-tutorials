// Unit tests for breaker.go: every transition, the thresholds, minimum
// calls, the half-open probe limit, the exponential open duration, late
// results, panics and concurrent use.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"sync"
	"testing"
	"time"
)

var errTest = errors.New("boom")

// newTestBreaker returns a count breaker (last 10 calls, at least 5, 50%,
// 2 probes, open 1 s doubling to 8 s) on a manual clock, and its events.
func newTestBreaker(t *testing.T, mutate func(*Config)) (*Breaker, *ManualClock, *[]Event) {
	t.Helper()
	clock := NewManualClock(Epoch)
	var events []Event
	cfg := DefaultConfig("test")
	cfg.WindowSize, cfg.MinimumCalls, cfg.HalfOpenProbes = 10, 5, 2
	cfg.OpenDuration, cfg.MaxOpenDuration = time.Second, 8*time.Second
	cfg.Clock = clock
	cfg.OnEvent = func(e Event) { events = append(events, e) }
	if mutate != nil {
		mutate(&cfg)
	}
	b, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return b, clock, &events
}

// call makes one call with the given outcome and duration; it reports
// whether the call was permitted.
func call(t *testing.T, b *Breaker, err error, d time.Duration) bool {
	t.Helper()
	p, aerr := b.Acquire()
	if aerr != nil {
		if !IsRejected(aerr) {
			t.Fatalf("unexpected error %v", aerr)
		}
		return false
	}
	p.Record(err, d)
	return true
}

func transitions(events []Event) []string {
	var out []string
	for _, e := range events {
		if e.Kind == EventTransition {
			out = append(out, e.From.String()+">"+e.To.String()+":"+e.Reason)
		}
	}
	return out
}

func TestNewRejectsBadConfig(t *testing.T) {
	bad := []func(*Config){
		func(c *Config) { c.WindowSize = 0 },
		func(c *Config) { c.MinimumCalls = 0 },
		func(c *Config) { c.MinimumCalls = 51 },
		func(c *Config) { c.FailureRateThreshold = 0 },
		func(c *Config) { c.FailureRateThreshold = 101 },
		func(c *Config) { c.SlowCallRateThreshold = -1 },
		func(c *Config) { c.HalfOpenProbes = 0 },
		func(c *Config) { c.OpenDuration = 0 },
		func(c *Config) { c.OpenJitter = 1 },
	}
	for i, m := range bad {
		cfg := DefaultConfig("x")
		m(&cfg)
		if _, err := New(cfg); !errors.Is(err, ErrInvalidConfig) {
			t.Errorf("case %d: got %v, want ErrInvalidConfig", i, err)
		}
	}
	// A time window may need more calls than it has buckets.
	cfg := DefaultTimeConfig("x")
	cfg.MinimumCalls = 100
	if _, err := New(cfg); err != nil {
		t.Fatal(err)
	}
}

func TestStaysClosedBelowMinimumCalls(t *testing.T) {
	b, _, _ := newTestBreaker(t, nil)
	for i := 0; i < 4; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	if b.State() != Closed {
		t.Fatalf("4 failures out of 4 calls opened the breaker (minimum is 5)")
	}
	call(t, b, errTest, time.Millisecond)
	if b.State() != Open {
		t.Fatal("5 failures out of 5 calls should open it")
	}
}

func TestOpensAtFailureRateThreshold(t *testing.T) {
	b, _, ev := newTestBreaker(t, nil)
	for i := 0; i < 5; i++ {
		call(t, b, nil, time.Millisecond)
	}
	for i := 0; i < 4; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	if b.State() != Closed {
		t.Fatal("4 of 9 (44%) should not open")
	}
	call(t, b, errTest, time.Millisecond) // 5 of 10 = 50%
	if got := transitions(*ev); len(got) != 1 || got[0] != "closed>open:failure_rate" {
		t.Fatalf("transitions %v", got)
	}
}

func TestOpensOnSlowCallsEvenWhenTheySucceed(t *testing.T) {
	b, _, ev := newTestBreaker(t, nil)
	for i := 0; i < 5; i++ {
		call(t, b, nil, 600*time.Millisecond)
	}
	if got := transitions(*ev); len(got) != 1 || got[0] != "closed>open:slow_call_rate" {
		t.Fatalf("transitions %v", got)
	}
	snap := b.Snapshot()
	if snap.Counters.Slow != 5 || snap.Counters.Successes != 5 {
		t.Fatalf("counters %+v", snap.Counters)
	}
}

func TestSlowCallCheckCanBeDisabled(t *testing.T) {
	b, _, _ := newTestBreaker(t, func(c *Config) { c.SlowCallRateThreshold = 0 })
	for i := 0; i < 20; i++ {
		call(t, b, nil, 5*time.Second)
	}
	if b.State() != Closed {
		t.Fatal("slow successes opened a breaker with the slow check off")
	}
}

func TestRejectsWhileOpenWithRetryAfter(t *testing.T) {
	b, clock, _ := newTestBreaker(t, nil)
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(300 * time.Millisecond)
	_, err := b.Acquire()
	var rej *RejectedError
	if !errors.As(err, &rej) || rej.State != Open || rej.RetryAfter != 700*time.Millisecond {
		t.Fatalf("got %v", err)
	}
	if !errors.Is(err, ErrOpen) || rej.Error() == "" {
		t.Fatal("rejection must match ErrOpen")
	}
	if b.Snapshot().Counters.Rejected != 1 {
		t.Fatal("rejection not counted")
	}
}

func TestHalfOpenLimitsProbesAndClosesWhenTheyPass(t *testing.T) {
	b, clock, ev := newTestBreaker(t, nil)
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Second)
	p1, err1 := b.Acquire()
	p2, err2 := b.Acquire()
	_, err3 := b.Acquire()
	if err1 != nil || err2 != nil || !p1.Probe() || !p2.Probe() {
		t.Fatalf("two probes should be permitted: %v %v", err1, err2)
	}
	var rej *RejectedError
	if !errors.As(err3, &rej) || rej.State != HalfOpen {
		t.Fatalf("third call while half-open: %v", err3)
	}
	if b.Snapshot().ProbesInFlight != 2 {
		t.Fatal("probes in flight")
	}
	p1.Record(nil, time.Millisecond)
	if b.State() != HalfOpen {
		t.Fatal("one probe answered, the other is still out")
	}
	p2.Record(nil, time.Millisecond)
	want := []string{"closed>open:failure_rate", "open>half_open:open_elapsed", "half_open>closed:probes_passed"}
	if got := transitions(*ev); len(got) != 3 || got[2] != want[2] || got[1] != want[1] {
		t.Fatalf("transitions %v", got)
	}
	if st := b.Snapshot().Stats; st.Calls != 0 {
		t.Fatalf("window must start empty after closing, has %+v", st)
	}
}

func TestOneFailedProbeOfTwoReopensAtOnce(t *testing.T) {
	b, clock, ev := newTestBreaker(t, nil)
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Second)
	p1, _ := b.Acquire()
	p2, _ := b.Acquire()
	p1.Record(errTest, time.Millisecond) // 1 of 2 = 50%: the verdict is certain
	if b.State() != Open {
		t.Fatal("should reopen without waiting for the second probe")
	}
	p2.Record(nil, time.Millisecond) // late: ignored
	if b.State() != Open {
		t.Fatal("late probe result changed the state")
	}
	got := transitions(*ev)
	if got[len(got)-1] != "half_open>open:probe_failed" {
		t.Fatalf("transitions %v", got)
	}
	if b.Snapshot().Counters.Late != 1 {
		t.Fatal("late result not counted")
	}
}

func TestOpenDurationDoublesUpToTheCapAndResetsOnClose(t *testing.T) {
	b, clock, ev := newTestBreaker(t, func(c *Config) { c.HalfOpenProbes = 1 })
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	var opens []time.Duration
	for i := 0; i < 5; i++ {
		e := (*ev)[len(*ev)-1]
		opens = append(opens, e.OpenFor)
		clock.Advance(e.OpenFor)
		call(t, b, errTest, time.Millisecond) // the probe fails
	}
	want := []time.Duration{time.Second, 2 * time.Second, 4 * time.Second, 8 * time.Second, 8 * time.Second}
	for i := range want {
		if opens[i] != want[i] {
			t.Fatalf("open durations %v, want %v", opens, want)
		}
	}
	clock.Advance(8 * time.Second)
	call(t, b, nil, time.Millisecond) // probe passes: closed
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	if last := (*ev)[len(*ev)-1]; last.To != Open || last.OpenFor != time.Second {
		t.Fatalf("after closing, the next open should start again at 1 s: %+v", last)
	}
}

func TestJitterShortensOpenDurationWithinBounds(t *testing.T) {
	for seed := uint64(0); seed < 50; seed++ {
		b, _, ev := newTestBreaker(t, func(c *Config) {
			c.OpenJitter = 0.2
			c.Rand = newRand(seed)
		})
		for i := 0; i < 5; i++ {
			call(t, b, errTest, time.Millisecond)
		}
		d := (*ev)[len(*ev)-1].OpenFor
		if d > time.Second || d < 800*time.Millisecond {
			t.Fatalf("seed %d: open for %s, want 0.8 s to 1 s", seed, d)
		}
	}
}

func TestCanceledCallsAndNotAFailureAreNotFailures(t *testing.T) {
	b, _, _ := newTestBreaker(t, nil)
	for i := 0; i < 10; i++ {
		call(t, b, context.Canceled, time.Millisecond)
		call(t, b, NotAFailure(errors.New("404")), time.Millisecond)
	}
	if b.State() != Closed || b.Snapshot().Counters.Failures != 0 {
		t.Fatalf("snapshot %+v", b.Snapshot())
	}
	call(t, b, context.DeadlineExceeded, time.Millisecond)
	if b.Snapshot().Counters.Failures != 1 {
		t.Fatal("a timeout is a failure")
	}
	if NotAFailure(nil) != nil {
		t.Fatal("NotAFailure(nil)")
	}
}

func TestExecuteRecordsOutcome(t *testing.T) {
	b, _, _ := newTestBreaker(t, nil)
	if err := b.Execute(context.Background(), func(context.Context) error { return nil }); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 5; i++ {
		_ = b.Execute(context.Background(), func(context.Context) error { return errTest })
	}
	err := b.Execute(context.Background(), func(context.Context) error { t.Fatal("ran while open"); return nil })
	if !IsRejected(err) {
		t.Fatalf("got %v", err)
	}
}

func TestHalfOpenTripsWhenProbesNeverAnswer(t *testing.T) {
	b, clock, ev := newTestBreaker(t, func(c *Config) { c.HalfOpenMaxWait = 5 * time.Second })
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Second)
	_, _ = b.Acquire()
	_, _ = b.Acquire() // both probes leak
	clock.Advance(5 * time.Second)
	if b.State() != Open {
		t.Fatal("leaked probes must not leave the breaker half-open forever")
	}
	if got := transitions(*ev); got[len(got)-1] != "half_open>open:probe_timeout" {
		t.Fatalf("transitions %v", got)
	}
}

func TestPermitIsRecordedOnce(t *testing.T) {
	b, _, _ := newTestBreaker(t, nil)
	p, _ := b.Acquire()
	p.Done(errTest)
	p.Done(errTest)
	p.Record(errTest, time.Millisecond)
	if b.Snapshot().Counters.Failures != 1 {
		t.Fatal("a permit counted more than once")
	}
}

func TestTimeWindowBreakerForgetsOldFailures(t *testing.T) {
	b, clock, _ := newTestBreaker(t, func(c *Config) {
		c.Window, c.WindowSize, c.BucketWidth = TimeBased, 10, time.Second
	})
	for i := 0; i < 4; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(11 * time.Second)
	for i := 0; i < 4; i++ {
		call(t, b, nil, time.Millisecond)
	}
	call(t, b, errTest, time.Millisecond) // 1 of 5 in the window
	if b.State() != Closed {
		t.Fatal("failures from 11 s ago still counted")
	}
}

func TestConcurrentUseIsSafe(t *testing.T) {
	cfg := DefaultConfig("race")
	cfg.OpenDuration = time.Millisecond
	b := MustNew(cfg)
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for i := 0; i < 2000; i++ {
				var err error
				if (i+g)%3 == 0 {
					err = errTest
				}
				_ = b.Execute(context.Background(), func(context.Context) error { return err })
				_ = b.Snapshot()
			}
		}(g)
	}
	wg.Wait()
	c := b.Snapshot().Counters
	if c.Successes+c.Failures+c.Rejected+c.Late != 16000 {
		t.Fatalf("counters %+v do not add up to 16000 calls", c)
	}
}

func TestStateStrings(t *testing.T) {
	if Closed.String() != "closed" || Open.String() != "open" || HalfOpen.String() != "half_open" || State(9).String() != "state(9)" {
		t.Fatal("state names")
	}
	if CountBased.String() != "count" || TimeBased.String() != "time" {
		t.Fatal("window names")
	}
}

// With the default 3 probes and a 50% threshold one failed (or slow) probe
// is only a third of the probes, so it takes two to reopen the breaker.
func TestDefaultThreeProbesNeedTwoBadOnesToReopen(t *testing.T) {
	open := func() (*Breaker, *[]Event) {
		b, clock, ev := newTestBreaker(t, func(c *Config) { c.HalfOpenProbes = 3 })
		for i := 0; i < 5; i++ {
			call(t, b, errTest, time.Millisecond)
		}
		clock.Advance(time.Second)
		return b, ev
	}
	last := func(ev *[]Event) string {
		tr := transitions(*ev)
		return tr[len(tr)-1]
	}
	b, ev := open()
	call(t, b, errTest, time.Millisecond)
	if b.State() != HalfOpen {
		t.Fatalf("1 failed probe of 3 moved the breaker to %s", b.State())
	}
	call(t, b, nil, time.Millisecond)
	call(t, b, nil, time.Millisecond)
	if last(ev) != "half_open>closed:probes_passed" {
		t.Fatalf("1 failed and 2 passed probes: %s", last(ev))
	}
	b, ev = open()
	call(t, b, nil, time.Millisecond)
	call(t, b, errTest, time.Millisecond)
	call(t, b, errTest, time.Millisecond)
	if last(ev) != "half_open>open:probe_failed" {
		t.Fatalf("2 failed probes of 3: %s", last(ev))
	}
	b, ev = open()
	call(t, b, nil, 600*time.Millisecond)
	call(t, b, nil, 600*time.Millisecond)
	if last(ev) != "half_open>open:probe_slow" {
		t.Fatalf("2 slow probes of 3: %s", last(ev))
	}
}

func TestProbeTimeoutCountsFromTheOldestUnansweredProbe(t *testing.T) {
	b, clock, ev := newTestBreaker(t, func(c *Config) { c.HalfOpenProbes, c.HalfOpenMaxWait = 3, 5*time.Second })
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Minute)
	first, _ := b.Acquire()
	clock.Advance(3 * time.Second)
	_, _ = b.Acquire() // never answers
	first.Record(nil, time.Millisecond)
	clock.Advance(4 * time.Second) // 7 s after the first probe, 4 s after the unanswered one
	if b.State() != HalfOpen {
		t.Fatalf("tripped %v although the unanswered probe is only 4 s old", transitions(*ev))
	}
	clock.Advance(time.Second)
	if got := transitions(*ev); b.State() != Open {
		t.Fatalf("a probe unanswered for 5 s must trip the breaker: %v", got)
	}
}

func TestAnAnswerIsCountedBeforeTheProbeTimeout(t *testing.T) {
	b, clock, _ := newTestBreaker(t, func(c *Config) { c.HalfOpenProbes, c.HalfOpenMaxWait = 1, 5*time.Second })
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Second)
	p, _ := b.Acquire()
	clock.Advance(6 * time.Second) // nobody asked the breaker meanwhile
	p.Record(nil, time.Millisecond)
	if b.State() != Closed {
		t.Fatalf("the only probe passed, but the breaker is %s", b.State())
	}
}

// A cancelled call says nothing about the dependency, so it leaves no trace
// in the window; if it had already waited SlowCallDuration, that is known to
// be slow and counts as slow.
func TestCancelledCallHasNoOutcomeUnlessItWasAlreadySlow(t *testing.T) {
	b, _, ev := newTestBreaker(t, nil)
	for i := 0; i < 10; i++ {
		call(t, b, context.Canceled, 200*time.Millisecond)
	}
	s := b.Snapshot()
	if s.Stats.Calls != 0 || s.Counters.Successes != 0 || s.Counters.Canceled != 10 || (*ev)[0].Kind != EventCanceled {
		t.Fatalf("cancelled calls were counted: %+v", s)
	}
	for i := 0; i < 5; i++ {
		call(t, b, NotAFailure(errors.New("404")), time.Millisecond)
	}
	if s := b.Snapshot(); s.Stats.Calls != 5 || s.Counters.Successes != 5 {
		t.Fatalf("a 404 is an answer and counts as a success: %+v", s)
	}
	for i := 0; i < 5; i++ {
		call(t, b, context.Canceled, 600*time.Millisecond)
	}
	if got := transitions(*ev); len(got) != 1 || got[0] != "closed>open:slow_call_rate" {
		t.Fatalf("5 of 10 calls had waited 600 ms: %v", got)
	}
}

func TestLongCancelledCallHasNoOutcomeWithTheSlowCheckOff(t *testing.T) {
	b, clock, _ := newTestBreaker(t, func(c *Config) { c.SlowCallRateThreshold = 0 })
	for i := 0; i < 5; i++ {
		call(t, b, errTest, time.Millisecond)
	}
	clock.Advance(time.Second)
	for i := 0; i < 5; i++ {
		if !call(t, b, context.Canceled, 10*time.Second) {
			t.Fatal("a cancelled probe must give its slot back")
		}
	}
	if b.State() != HalfOpen {
		t.Fatalf("cancelled probes moved the breaker to %s", b.State())
	}
}

func TestJitterWithoutRandStillSpreadsTheProbes(t *testing.T) {
	distinct := map[time.Duration]bool{}
	for i := 0; i < 20; i++ {
		b, _, ev := newTestBreaker(t, func(c *Config) { c.OpenJitter = 0.2 })
		for j := 0; j < 5; j++ {
			call(t, b, errTest, time.Millisecond)
		}
		d := (*ev)[len(*ev)-1].OpenFor
		if d > time.Second || d < 800*time.Millisecond {
			t.Fatalf("open for %s, want 0.8 s to 1 s", d)
		}
		distinct[d] = true
	}
	if len(distinct) < 2 {
		t.Fatalf("20 breakers with OpenJitter and no Rand all open for %v", distinct)
	}
}
