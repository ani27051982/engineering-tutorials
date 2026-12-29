// Unit tests of the catch-up after an outage: every missed time of a
// fire_all job runs, one after another when runs must not overlap; the line
// of waiting runs is bounded without losing a time; fire_once_now fires once
// however long the outage was; a tick stays inside its budget. Virtual clock.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

// finishNext runs the next queued run to success and returns its lease.
func finishNext(t *testing.T, s *Store) RunLease {
	t.Helper()
	l := lease(t, s)
	if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second); err != nil {
		t.Fatal(err)
	}
	return l
}

func TestFireAllWithForbidRunsEveryMissedTimeOneAfterAnother(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *", Misfire: MisfireFireAll}) // concurrency: the default, forbid
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0)
	n.Tick()
	finishNext(t, s) // 10:00 ran before the outage
	n.Crash()
	clock.Set(t0.Add(60*time.Minute + 30*time.Second)) // 11:00:30: 10:15 to 10:45 are misfires, 11:00 is just late
	n.Restart()
	n.Tick()
	if v, _ := s.GetJob(job.ID); v.ActiveRuns != 4 {
		t.Errorf("active_runs %d, want 4 (one queued, three behind it)", v.ActiveRuns)
	}
	for i := 1; i <= 4; i++ {
		l := lease(t, s)
		if want := t0.Add(time.Duration(i) * 15 * time.Minute); !l.ScheduledAt.Equal(want) {
			t.Fatalf("run %d is for %v, want %v (oldest first)", i, l.ScheduledAt, want)
		}
		if _, ok, _ := s.LeaseRun("w2"); ok {
			t.Fatalf("a second run started while the run for %v is running", l.ScheduledAt)
		}
		if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second); err != nil {
			t.Fatal(err)
		}
	}
	for _, r := range runsOf(t, s, job.ID) {
		if r.State != RunSucceeded {
			t.Errorf("%v: %s (%s)", r.ScheduledAt, r.State, r.Reason)
		}
	}
}

// A new fire time joins the line while the job is still catching up, and is
// skipped as usual once the job is back on schedule.
func TestFiresJoinTheLineOnlyWhileTheJobIsBehind(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *", Misfire: MisfireFireAll, Timeout: time.Hour})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(28 * time.Minute)) // 10:00 and 10:15 were missed
	n.Tick()
	first := lease(t, s)
	clock.Set(t0.Add(30 * time.Minute))
	n.Tick() // 10:30 is on time, but 10:15 has not even started
	if err := s.Complete(first.RunID, first.Token, OutcomeOK, "", time.Second); err != nil {
		t.Fatal(err)
	}
	finishNext(t, s) // 10:15
	finishNext(t, s) // 10:30: the job has caught up
	clock.Set(t0.Add(45 * time.Minute))
	n.Tick()
	long := lease(t, s) // 10:45, on time, and it takes more than 15 minutes
	for i := 0; i < 40; i++ {
		clock.Advance(25 * time.Second)
		if _, err := s.Heartbeat(long.RunID, long.Token); err != nil {
			t.Fatal(err)
		}
		n.Tick()
	}
	want := map[string]string{"10:00": RunSucceeded, "10:15": RunSucceeded, "10:30": RunSucceeded, "10:45": RunRunning, "11:00": RunSkipped}
	for _, r := range runsOf(t, s, job.ID) {
		if at := r.ScheduledAt.Format("15:04"); want[at] != r.State {
			t.Errorf("%s: %s (%s), want %s", at, r.State, r.Reason, want[at])
		}
	}
}

func TestTheCatchUpLineIsBoundedAndLosesNothing(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1, CatchUpLine: 10})
	job := mustCreate(t, s, JobSpec{Cron: "* * * * *", Misfire: MisfireFireAll})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(90*time.Minute + 30*time.Second)) // 91 minutes to run
	last := t0.Add(-time.Minute)
	for i := 0; i < 91; i++ {
		n.Tick()
		n.Tick()
		if v, _ := s.GetJob(job.ID); v.ActiveRuns > 11 {
			t.Fatalf("%d runs are held for one job, want at most 1 + 10", v.ActiveRuns)
		}
		l := finishNext(t, s)
		if want := last.Add(time.Minute); !l.ScheduledAt.Equal(want) {
			t.Fatalf("after %v came %v", last, l.ScheduledAt)
		}
		last = l.ScheduledAt
	}
	if _, ok, _ := s.LeaseRun("w"); ok || !last.Equal(t0.Add(90*time.Minute)) {
		t.Fatalf("the last run was for %v, more to run = %v", last, ok)
	}
	if got := s.Metrics().MisfiredTimes.Value(MisfireFireAll, "fired"); got != 90 {
		t.Errorf("misfired times fired %v, want 90 (each counted once)", got)
	}
	if got := n.Stats().Misfired; got != 90 {
		t.Errorf("node misfired_times %d, want 90", got)
	}
}

// Smearing delays the first missed run only. If every run in the line had its
// own offset, a job could catch up by one line per smear window at most.
func TestRunsInLineAreNotSmearedOneByOne(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1, CatchUpLine: 1}) // often empty before the next tick
	mustCreate(t, s, JobSpec{Cron: "* * * * *", Misfire: MisfireFireAll})
	n := NewNode(NodeConfig{ID: "a", Store: s, SmearWindow: 10 * time.Minute})
	clock.Set(t0.Add(2 * time.Hour)) // 121 fire times to run
	recovered := clock.Now()
	for done := 0; done < 121; {
		n.Tick()
		for l, ok, _ := s.LeaseRun("w"); ok; l, ok, _ = s.LeaseRun("w") {
			if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", 0); err != nil {
				t.Fatal(err)
			}
			done++
		}
		clock.Advance(time.Second)
		if clock.Now().After(recovered.Add(20 * time.Minute)) {
			t.Fatalf("only %d of 121 runs 20 minutes after the recovery", done)
		}
	}
}

func TestCancellingAWaitingCatchUpRunKeepsTheLineMoving(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *", Misfire: MisfireFireAll})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(50 * time.Minute)) // 10:00 to 10:45
	n.Tick()
	byTime := map[string]string{}
	for _, r := range runsOf(t, s, job.ID) {
		byTime[r.ScheduledAt.Format("15:04")] = r.ID
	}
	for _, at := range []string{"10:15", "10:00"} { // one in the middle of the line, then the head
		if r, err := s.CancelRun(byTime[at]); err != nil || r.State != RunCancelled {
			t.Fatalf("cancel %s: %v %v", at, r.State, err)
		}
	}
	for _, want := range []string{"10:30", "10:45"} {
		if l := finishNext(t, s); l.ScheduledAt.Format("15:04") != want {
			t.Fatalf("got %v, want %s", l.ScheduledAt, want)
		}
	}
	if q, d, r := s.Depths(); q+d+r != 0 {
		t.Errorf("queued %d delayed %d running %d after everything finished", q, d, r)
	}
}

func TestFireAllWithForbidRunsWorkflowsOneAfterAnother(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *", Misfire: MisfireFireAll,
		Workflow: []StepSpec{{Name: "a"}, {Name: "b", DependsOn: []string{"a"}}}})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(35 * time.Minute))
	n.Tick()
	var got []string
	for {
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		got = append(got, l.ScheduledAt.Format("15:04")+l.Step)
		if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second); err != nil {
			t.Fatal(err)
		}
	}
	if fmt.Sprint(got) != "[10:00a 10:00b 10:15a 10:15b 10:30a 10:30b]" {
		t.Fatalf("steps ran as %v", got)
	}
	if v, _ := s.GetJob(job.ID); v.ActiveRuns != 0 {
		t.Errorf("%d active runs left", v.ActiveRuns)
	}
}

// However the runs end and whenever the scheduler is down, a fire_all job
// with forbid runs every fire time exactly once, in order, never two at once.
func TestFireAllWithForbidRandomSchedules(t *testing.T) {
	for seed := uint64(0); seed < 60; seed++ {
		rng := rand.New(rand.NewPCG(seed, 11))
		s, clock := newTestStore(StoreConfig{Partitions: 1, CatchUpLine: 1 + rng.IntN(6), Visibility: 10 * time.Second})
		job := mustCreate(t, s, JobSpec{Cron: "* * * * *", Misfire: MisfireFireAll, MaxAttempts: 1000})
		n := NewNode(NodeConfig{ID: "a", Store: s, MaxCatchUp: 1 + rng.IntN(20)})
		end := t0.Add(2 * time.Hour)
		var held *RunLease
		var done []time.Time
		step := func(tick bool) {
			if tick {
				n.Tick()
			}
			if held == nil {
				if l, ok, _ := s.LeaseRun("w"); ok {
					held = &l
				}
				return
			}
			if _, ok, _ := s.LeaseRun("w2"); ok {
				t.Fatalf("seed %d: two runs at once", seed)
			}
			outcome := OutcomeOK
			switch rng.IntN(10) {
			case 0:
				outcome = OutcomeError
			case 1:
				held = nil // the worker dies: the lease expires
				return
			}
			if s.Complete(held.RunID, held.Token, outcome, "", 0) == nil && outcome == OutcomeOK {
				done = append(done, held.ScheduledAt)
			}
			held = nil
		}
		up := true
		for clock.Now().Before(end) {
			if rng.IntN(200) == 0 {
				up = !up
			}
			step(up)
			clock.Advance(time.Duration(1+rng.IntN(4)) * time.Second)
		}
		if _, err := s.PauseJob(job.ID); err != nil { // no new times; what was fired still runs
			t.Fatal(err)
		}
		for i := 0; i < 20000; i++ {
			if q, d, r := s.Depths(); q+d+r == 0 && held == nil {
				break
			}
			step(false)
			clock.Advance(3 * time.Second)
		}
		skipped := map[time.Time]bool{}
		for _, r := range runsOf(t, s, job.ID) {
			if r.State == RunSkipped { // allowed only for an on-time fire that met a long on-time run
				if r.CatchUp {
					t.Fatalf("seed %d: the missed time %v was skipped", seed, r.ScheduledAt)
				}
				skipped[r.ScheduledAt] = true
			}
		}
		v, _ := s.GetJob(job.ID)
		want := t0
		for _, at := range done {
			for skipped[want] {
				want = want.Add(time.Minute)
			}
			if !at.Equal(want) {
				t.Fatalf("seed %d: run for %v, want %v", seed, at, want)
			}
			want = want.Add(time.Minute)
		}
		for skipped[want] {
			want = want.Add(time.Minute)
		}
		if !want.Equal(v.NextFire) {
			t.Fatalf("seed %d: runs up to %v, but the job moved on to %v", seed, want, v.NextFire)
		}
	}
}

func TestFireOnceNowFiresOnceAfterALongOutage(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "* * * * *", Concurrency: ConcurrencyAllow})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(72*time.Hour + 30*time.Second)) // 4,321 times, more than MaxCatchUp lists in one tick
	for i := 0; i < 10; i++ {
		n.Tick()
		clock.Advance(time.Second)
	}
	var catchUp []time.Time
	for _, r := range runsOf(t, s, job.ID) {
		if r.CatchUp {
			catchUp = append(catchUp, r.ScheduledAt)
		}
	}
	if want := t0.Add(72*time.Hour - time.Minute); len(catchUp) != 1 || !catchUp[0].Equal(want) {
		t.Fatalf("catch-up runs %v, want one for %v", catchUp, want)
	}
	if got := n.Stats().SkippedTimes; got != 4319 {
		t.Errorf("skipped_times %d, want 4,319", got)
	}
}

func TestATickStaysInsideMaxFiresPerTick(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 2})
	for i := 0; i < 50; i++ {
		mustCreate(t, s, JobSpec{Cron: "* * * * *", Misfire: MisfireFireAll, Concurrency: ConcurrencyAllow})
	}
	n := NewNode(NodeConfig{ID: "a", Store: s, MaxFiresPerTick: 100})
	clock.Set(t0.Add(time.Hour)) // 50 jobs x 61 missed minutes
	total := 0
	for i := 0; i < 40; i++ {
		n.Tick()
		created := n.Stats().RunsCreated - total
		if created > 100 {
			t.Fatalf("tick %d created %d runs, the limit is 100", i+1, created)
		}
		total += created
	}
	if total != 50*61 {
		t.Fatalf("%d runs created in all, want %d", total, 50*61)
	}
}

func TestNodeStatsDoNotCountARefusedPlan(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *"})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	clock.Set(t0.Add(61*time.Minute + 30*time.Second))
	plans := n.Prepare()
	if _, err := s.PauseJob(job.ID); err != nil {
		t.Fatal(err)
	}
	n.Commit(plans)
	if st := n.Stats(); st.StaleJob != 1 || st.SkippedTimes != 0 || st.Misfired != 0 {
		t.Fatalf("a refused plan was counted: %+v", st)
	}
}

func TestResumeKeepsAFireWhosePlannedTimeIsStillAhead(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "0 10 * * *", Window: time.Hour})
	clock.Set(job.PlannedNext.Add(-time.Minute)) // after 10:00, before the planned start
	if _, err := s.PauseJob(job.ID); err != nil {
		t.Fatal(err)
	}
	v, err := s.ResumeJob(job.ID)
	if err != nil || !v.NextFire.Equal(t0) {
		t.Fatalf("next fire %v (%v), want today's %v", v.NextFire, err, t0)
	}
	if _, err := s.PauseJob(job.ID); err != nil {
		t.Fatal(err)
	}
	clock.Set(job.PlannedNext.Add(time.Minute)) // now it really was missed while paused
	if v, err = s.ResumeJob(job.ID); err != nil || !v.NextFire.Equal(t0.Add(24*time.Hour)) {
		t.Fatalf("next fire %v (%v), want tomorrow", v.NextFire, err)
	}
}

func TestAWorkerThatLostItsLeaseCannotApplyTheEffect(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1, Visibility: 30 * time.Second})
	mustCreate(t, s, JobSpec{RunAt: t0, MaxAttempts: 1})
	clock.Set(t0)
	fireOnce(t, s, "a")
	l := lease(t, s)
	clock.Advance(31 * time.Second)
	s.LeaseRun("w2") // notices the expired lease: the run is dead
	if r, _ := s.GetRun(l.RunID); r.State != RunDead {
		t.Fatalf("state %s, want dead", r.State)
	}
	applied, err := s.ApplyEffect(l.RunID, l.Token, l.IdemKey, l.Attempt)
	if applied || !errors.Is(err, ErrStaleLease) {
		t.Fatalf("a paused worker applied the effect of a dead run: %v %v", applied, err)
	}
	if n := s.EffectCounts()[l.IdemKey]; n != 0 {
		t.Fatalf("%d effects, want 0", n)
	}
}
