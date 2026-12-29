//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the one-day simulation) and the named bug regressions of the job
// scheduler lesson. Each regression is named after the bug it keeps fixed.
// Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
	"tutorials/system-design/full-systems/job-scheduler/internal/scenarios"
	"tutorials/system-design/full-systems/job-scheduler/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

var ten = js.Epoch.Add(10 * time.Hour)

// zombieRun plays the double-fire incident: node A reads 10:00 as due and
// pauses past its lease; B takes the partition and fires; A wakes up and
// commits. It returns how many runs and effects 10:00 got.
func zombieRun(t *testing.T, cfg js.StoreConfig) (runs, effects int) {
	t.Helper()
	clock := js.NewManualClock(ten.Add(-20 * time.Second))
	cfg.Clock, cfg.Partitions = clock, 1
	s := js.NewStore(cfg)
	job, _, err := s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "* * * * *", Concurrency: js.ConcurrencyAllow}, "")
	if err != nil {
		t.Fatal(err)
	}
	a := js.NewNode(js.NodeConfig{ID: "a", Store: s})
	a.Tick()
	b := js.NewNode(js.NodeConfig{ID: "b", Store: s})
	clock.Set(ten)
	plans := a.Prepare() // A reads the due job, then a 30 s pause
	for clock.Now().Before(ten.Add(30 * time.Second)) {
		clock.Advance(time.Second)
		b.Tick()
	}
	a.Commit(plans) // A wakes up and commits with its old token
	for {           // the workers run everything that was queued
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		_, _ = s.ApplyEffect(l.RunID, l.Token, l.IdemKey, l.Attempt)
		_ = s.Complete(l.RunID, l.Token, js.OutcomeOK, "", 0)
	}
	all, _ := s.JobRuns(job.ID, 10)
	for _, r := range all {
		if r.ScheduledAt.Equal(ten) {
			runs++
		}
	}
	return runs, s.EffectCounts()[js.RunKey(job.ID, ten, "")]
}

// Bug: a scheduler node that paused past its partition lease (a long GC
// pause, a frozen VM) woke up and committed the fire it had read before
// the pause. The new owner had already fired the same time, so the job ran
// twice. Fix: fencing tokens checked in the commit, backed by a unique
// (job_id, scheduled_at) run key.
func TestRegression_ExpiredLeaseDoubleFire(t *testing.T) {
	runs, effects := zombieRun(t, js.StoreConfig{BugNoFencing: true, BugNoRunKey: true, BugNoExecutionRecord: true})
	if runs != 2 || effects != 2 {
		t.Fatalf("the bug no longer reproduces: %d runs, %d effects", runs, effects)
	}
	runs, effects = zombieRun(t, js.StoreConfig{})
	if runs != 1 || effects != 1 {
		t.Fatalf("with fencing: %d runs, %d effects, want 1 and 1", runs, effects)
	}
}

// Bug: a worker applied a run's effect (sent the email, charged the card)
// and crashed before acking; the visibility timeout redelivered the run and
// the effect happened again. Fix: the execution record keyed by the run's
// idempotency key (job id + scheduled time).
func TestRegression_RedeliveryAppliesEffectTwice(t *testing.T) {
	for _, bug := range []bool{true, false} {
		clock := js.NewManualClock(ten.Add(-time.Second))
		s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1, Visibility: 30 * time.Second, BugNoExecutionRecord: bug,
			Backoff: js.Backoff{Base: time.Second, Max: time.Second, Factor: 2}})
		job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", RunAt: ten}, "")
		n := js.NewNode(js.NodeConfig{ID: "a", Store: s})
		clock.Set(ten)
		n.Tick()
		l, _, _ := s.LeaseRun("w1")
		_, _ = s.ApplyEffect(l.RunID, l.Token, l.IdemKey, l.Attempt) // then the worker dies
		clock.Advance(31 * time.Second)
		s.LeaseRun("w2") // notices the expired lease
		clock.Advance(2 * time.Second)
		l2, ok, _ := s.LeaseRun("w2")
		if !ok || l2.IdemKey != l.IdemKey {
			t.Fatalf("no redelivery: %+v", l2)
		}
		_, _ = s.ApplyEffect(l2.RunID, l2.Token, l2.IdemKey, l2.Attempt)
		_ = s.Complete(l2.RunID, l2.Token, js.OutcomeOK, "", 0)
		got := s.EffectCounts()[js.RunKey(job.ID, ten, "")]
		if bug && got != 2 {
			t.Fatalf("the bug no longer reproduces: %d effects", got)
		}
		if !bug && got != 1 {
			t.Fatalf("with the execution record: %d effects, want 1", got)
		}
	}
}

// Bug: the scheduler read due jobs from a lagging read replica; a job paused
// a moment earlier still looked active there and fired after the pause
// returned 200. Fix: the commit checks the job's version on the primary.
func TestRegression_PausedJobFiredFromStaleReplica(t *testing.T) {
	for _, bug := range []bool{true, false} {
		clock := js.NewManualClock(ten.Add(-time.Minute))
		s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1, ReplicaLag: 5 * time.Second, BugNoVersionCheck: bug})
		job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "0 * * * *"}, "")
		n := js.NewNode(js.NodeConfig{ID: "a", Store: s, ReadReplica: true})
		n.Tick()
		clock.Set(ten.Add(-time.Second))
		if _, err := s.PauseJob(job.ID); err != nil {
			t.Fatal(err)
		}
		clock.Set(ten)
		n.Tick()
		runs, _ := s.JobRuns(job.ID, 10)
		if bug && len(runs) != 1 {
			t.Fatalf("the bug no longer reproduces: %d runs", len(runs))
		}
		if !bug && len(runs) != 0 {
			t.Fatalf("a job paused 1 s before 10:00 fired %d times", len(runs))
		}
	}
}

// Bug: each scheduler node compared due times with its own clock; a node
// whose clock ran 90 s fast fired jobs 90 s early. Fix: decide "is it
// due" with the database's clock (one clock for every node).
func TestRegression_ClockSkewFiresEarly(t *testing.T) {
	for _, bug := range []bool{true, false} {
		clock := js.NewManualClock(ten.Add(-time.Minute))
		s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
		job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", RunAt: ten}, "")
		n := js.NewNode(js.NodeConfig{ID: "fast", Store: s, Clock: js.SkewedClock{Base: clock, Skew: 90 * time.Second}, UseLocalClock: bug})
		n.Tick()
		runs, _ := s.JobRuns(job.ID, 1)
		if fired := len(runs) == 1; fired != bug {
			t.Fatalf("UseLocalClock=%v: fired 60 s early = %v", bug, fired)
		}
	}
}

// Bug: priority was an int whose zero value meant "high", so every job
// created without a priority was high priority, and the scheduler never
// smeared catch-up runs (high priority runs are not delayed). Fix: an
// explicit Priority type whose empty value means normal.
func TestRegression_ZeroPriorityMeantHigh(t *testing.T) {
	clock := js.NewManualClock(ten.Add(-time.Second))
	s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
	job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "0 * * * *"}, "")
	if job.Spec.Priority != js.PriorityNormal {
		t.Fatalf("default priority %q, want normal", job.Spec.Priority)
	}
	n := js.NewNode(js.NodeConfig{ID: "a", Store: s, SmearWindow: 10 * time.Minute})
	clock.Set(ten.Add(30 * time.Minute)) // 10:00 is 30 minutes late
	n.Tick()
	runs, _ := s.JobRuns(job.ID, 1)
	if len(runs) != 1 || !runs[0].CatchUp || !runs[0].DueAt.After(clock.Now()) {
		t.Fatalf("the catch-up run was not smeared: %+v", runs)
	}
}

// Bug: a naive "next time with these wall-clock fields" search skipped a
// 02:30 daily job on the spring-forward day (02:30 does not exist that day)
// and ran a 01:30 daily job twice on the fall-back day (01:30 happens
// twice). Fix: a time in the gap moves to the end of the gap; a repeated
// time runs at its first occurrence; interval jobs follow real hours.
func TestRegression_DSTSkippedAndDoubledDailyJob(t *testing.T) {
	ny, _ := js.LoadZone("America/New_York")
	for _, tc := range []struct {
		expr, day string
		want      int
	}{
		{"30 2 * * *", "2026-03-08", 1}, // spring forward: 02:30 does not exist
		{"30 1 * * *", "2026-11-01", 1}, // fall back: 01:30 happens twice
		{"0 * * * *", "2026-03-08", 23},
		{"0 * * * *", "2026-11-01", 25},
	} {
		sched := js.MustParseCron(tc.expr)
		start, _ := time.ParseInLocation("2006-01-02", tc.day, ny)
		end := start.AddDate(0, 0, 1)
		got := len(sched.Times(start.Add(-time.Second), end.Add(-time.Second), ny, 100))
		if got != tc.want {
			t.Errorf("%s on %s: %d runs, want %d", tc.expr, tc.day, got, tc.want)
		}
	}
}

// Bug: after a long scheduler outage, a job with misfire fire_all and a
// 1-minute schedule enqueued every missed run at once (thousands), and the
// backlog delayed every on-time run. Fix: smearing spreads the catch-up runs
// over a window. MaxCatchUp only bounds the size of one transaction: the
// job stays due, and the next ticks create the rest.
func TestRegression_CatchUpFloodsTheQueue(t *testing.T) {
	const missed = 2881 // two days of minutes
	for _, smear := range []time.Duration{0, 10 * time.Minute} {
		clock := js.NewManualClock(ten.Add(-time.Second))
		s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
		_, _, _ = s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "* * * * *", Misfire: js.MisfireFireAll,
			Concurrency: js.ConcurrencyAllow}, "")
		n := js.NewNode(js.NodeConfig{ID: "a", Store: s, MaxCatchUp: 100, SmearWindow: smear})
		clock.Set(ten.Add(48 * time.Hour))
		created := 0
		for i := 0; i < 40; i++ {
			n.Tick()
			q, d, _ := s.Depths()
			if q+d-created > 100 {
				t.Fatalf("tick %d created %d runs, MaxCatchUp is 100", i+1, q+d-created)
			}
			created = q + d
			clock.Advance(25 * time.Millisecond)
		}
		_, _, _ = s.LeaseRun("w") // moves what is due by now from the delayed heap to the queue
		q, _, _ := s.Depths()
		if created != missed {
			t.Fatalf("smear %v: %d runs created, want all %d missed times", smear, created, missed)
		}
		if smear == 0 && q < missed-1 {
			t.Fatalf("the bug no longer reproduces: %d runs due at once", q)
		}
		if smear > 0 && q > 50 {
			t.Fatalf("catch-up runs not smeared: %d of %d are due within the first second", q, missed)
		}
	}
}

// Bug: a job that set only misfire fire_all kept the default concurrency
// policy forbid, and all its missed times were committed together: the oldest
// one ran and every other was recorded as skipped, because "the previous run
// is still active". A billing job lost every missed period but one. Fix: the
// missed times wait in line and run one after another.
func TestRegression_FireAllWithForbidRanOnlyTheOldestTime(t *testing.T) {
	clock := js.NewManualClock(ten.Add(-time.Second))
	s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
	job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "*/15 * * * *", Misfire: js.MisfireFireAll}, "")
	n := js.NewNode(js.NodeConfig{ID: "a", Store: s})
	clock.Set(ten.Add(65 * time.Minute)) // 10:00, 10:15, 10:30, 10:45 and 11:00 were missed
	n.Tick()
	for i := 0; i < 5; i++ {
		l, ok, _ := s.LeaseRun("w")
		if _, second, _ := s.LeaseRun("w2"); !ok || second {
			t.Fatalf("missed time %d: leased %v, another run at the same time %v", i+1, ok, second)
		}
		if want := ten.Add(time.Duration(i) * 15 * time.Minute); !l.ScheduledAt.Equal(want) {
			t.Fatalf("run %d is for %v, want %v", i+1, l.ScheduledAt, want)
		}
		_ = s.Complete(l.RunID, l.Token, js.OutcomeOK, "", 0)
	}
	runs, _ := s.JobRuns(job.ID, 10)
	for _, r := range runs {
		if r.State != js.RunSucceeded {
			t.Errorf("%v is %s (%s)", r.ScheduledAt, r.State, r.Reason)
		}
	}
}

// The real load run once failed on a busy machine: the failover took just
// over a second, one commit caught up two seconds of the same every-second
// job, and the default concurrency policy (forbid) skipped the second. The
// store was right; the load run's cron jobs have to allow overlap. A longer
// lease makes every failover take more than a second.
func TestRegression_LoadRunSurvivesASlowFailover(t *testing.T) {
	cfg := sim.DefaultHTTPConfig()
	cfg.OneOff, cfg.LeaseTTL = 300, 2500*time.Millisecond
	r, err := sim.RunHTTP(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if !r.OK() {
		t.Fatalf("problems: %v", r.Problems)
	}
	if r.MaxLatenessMs < 1000 {
		t.Fatalf("failover took %.0f ms: this run did not test a slow one", r.MaxLatenessMs)
	}
}
