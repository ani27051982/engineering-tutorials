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
		_, _ = s.ApplyEffect(l.RunID, l.IdemKey, l.Attempt)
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
		_, _ = s.ApplyEffect(l.RunID, l.IdemKey, l.Attempt) // then the worker dies
		clock.Advance(31 * time.Second)
		s.LeaseRun("w2") // notices the expired lease
		clock.Advance(2 * time.Second)
		l2, ok, _ := s.LeaseRun("w2")
		if !ok || l2.IdemKey != l.IdemKey {
			t.Fatalf("no redelivery: %+v", l2)
		}
		_, _ = s.ApplyEffect(l2.RunID, l2.IdemKey, l2.Attempt)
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
// backlog delayed every on-time run. Fix: MaxCatchUp caps the runs of one
// job per fire, and smearing spreads catch-up runs over a window.
func TestRegression_CatchUpFloodsTheQueue(t *testing.T) {
	clock := js.NewManualClock(ten.Add(-time.Second))
	s := js.NewStore(js.StoreConfig{Clock: clock, Partitions: 1})
	job, _, _ := s.CreateJob(js.JobSpec{Tenant: "acme", Cron: "* * * * *", Misfire: js.MisfireFireAll,
		Concurrency: js.ConcurrencyAllow}, "")
	n := js.NewNode(js.NodeConfig{ID: "a", Store: s, MaxCatchUp: 100, SmearWindow: 10 * time.Minute})
	clock.Set(ten.Add(48 * time.Hour)) // two days down: 2,880 missed minutes
	n.Tick()
	runs, _ := s.JobRuns(job.ID, 5000)
	if len(runs) > 100 {
		t.Fatalf("%d runs enqueued by one fire, cap is 100", len(runs))
	}
	q, d, _ := s.Depths()
	if q > 5 || d < len(runs)-5 {
		t.Fatalf("catch-up runs not smeared: %d queued now, %d delayed", q, d)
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
