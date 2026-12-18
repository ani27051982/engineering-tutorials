// Unit tests of the store (the scheduler's database): fencing, the unique
// run key, the execution record, the version check, retries with backoff,
// the dead-letter queue, the visibility timeout, concurrency policies,
// cancellation, idempotent job creation and DAG workflows. Everything runs
// on a manual clock, so every test is deterministic.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"testing"
	"time"
)

var t0 = Epoch.Add(10 * time.Hour) // 10:00 on the test day

func newTestStore(cfg StoreConfig) (*Store, *ManualClock) {
	clock := NewManualClock(t0.Add(-2 * time.Second))
	cfg.Clock = clock
	if cfg.Partitions == 0 {
		cfg.Partitions = 4
	}
	if cfg.Backoff.Base == 0 {
		cfg.Backoff = Backoff{Base: 10 * time.Second, Max: time.Minute, Factor: 2, Jitter: JitterNone}
	}
	if cfg.Seed == 0 {
		cfg.Seed = 1
	}
	return NewStore(cfg), clock
}

func mustCreate(t *testing.T, s *Store, spec JobSpec) JobView {
	t.Helper()
	if spec.Tenant == "" {
		spec.Tenant = "acme"
	}
	v, _, err := s.CreateJob(spec, "")
	if err != nil {
		t.Fatal(err)
	}
	return v
}

// fireOnce plays one scheduler node for one tick: take every free
// partition lease and fire what is due.
func fireOnce(t *testing.T, s *Store, node string) {
	t.Helper()
	NewNode(NodeConfig{ID: node, Store: s}).Tick()
}

func lease(t *testing.T, s *Store) RunLease {
	t.Helper()
	l, ok, err := s.LeaseRun("w1")
	if err != nil || !ok {
		t.Fatalf("expected a run to lease: ok=%v err=%v", ok, err)
	}
	return l
}

func TestFencingRejectsAStaleToken(t *testing.T) {
	s, clock := newTestStore(StoreConfig{})
	job := mustCreate(t, s, JobSpec{RunAt: t0})
	p := job.Partition
	tok1, ok, _ := s.AcquireLease(p, "a", 10*time.Second)
	if !ok {
		t.Fatal("first lease not granted")
	}
	clock.Set(t0.Add(11 * time.Second)) // a's lease expired
	tok2, ok, _ := s.AcquireLease(p, "b", 10*time.Second)
	if !ok || tok2 <= tok1 {
		t.Fatalf("second lease: ok=%v token %d after %d", ok, tok2, tok1)
	}
	plan := FirePlan{Partition: p, Node: "a", Token: tok1, JobID: job.ID, Version: job.Version,
		Runs: []PlannedRun{{ScheduledAt: t0, PlannedAt: t0, DueAt: t0}}}
	if _, err := s.CommitFire(plan); !errors.Is(err, ErrFenced) {
		t.Fatalf("stale token: got %v, want ErrFenced", err)
	}
	plan.Node, plan.Token = "b", tok2
	if res, err := s.CommitFire(plan); err != nil || len(res.Created) != 1 {
		t.Fatalf("current token: %v %+v", err, res)
	}
}

func TestUniqueRunKeySuppressesASecondFire(t *testing.T) {
	s, _ := newTestStore(StoreConfig{BugNoFencing: true})
	job := mustCreate(t, s, JobSpec{Cron: "0 * * * *"})
	plan := FirePlan{Partition: job.Partition, JobID: job.ID, Version: job.Version, Token: 1,
		Runs: []PlannedRun{{ScheduledAt: t0, PlannedAt: t0, DueAt: t0}}, Next: t0.Add(time.Hour)}
	if res, _ := s.CommitFire(plan); len(res.Created) != 1 {
		t.Fatalf("first fire: %+v", res)
	}
	// The job's version moved when the first fire advanced it; a zombie's
	// plan for the same time would carry the old version, so use the new one
	// to isolate the run key.
	v, _ := s.GetJob(job.ID)
	plan.Version = v.Version
	res, _ := s.CommitFire(plan)
	if len(res.Created) != 0 || res.Duplicates != 1 {
		t.Fatalf("second fire of 10:00: %+v, want a duplicate", res)
	}
	runs, _ := s.JobRuns(job.ID, 10)
	if len(runs) != 1 {
		t.Fatalf("%d runs, want 1", len(runs))
	}
}

func TestExecutionRecordAppliesAnEffectOnce(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	if ok, _ := s.ApplyEffect("run-1", "job-1@10:00", 1); !ok {
		t.Fatal("first apply should apply")
	}
	if ok, _ := s.ApplyEffect("run-1", "job-1@10:00", 2); ok {
		t.Fatal("a redelivery must not apply the effect again")
	}
	if got := s.EffectCounts()["job-1@10:00"]; got != 1 {
		t.Fatalf("effect count %d, want 1", got)
	}
	bug, _ := newTestStore(StoreConfig{BugNoExecutionRecord: true})
	bug.ApplyEffect("run-1", "k", 1)
	bug.ApplyEffect("run-1", "k", 2)
	if got := bug.EffectCounts()["k"]; got != 2 {
		t.Fatalf("without the record the effect count is %d, want 2", got)
	}
}

func TestVersionCheckRejectsAPlanForAPausedJob(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	job := mustCreate(t, s, JobSpec{Cron: "0 * * * *"})
	plan := FirePlan{Partition: job.Partition, JobID: job.ID, Version: job.Version, Token: 0,
		Runs: []PlannedRun{{ScheduledAt: t0, PlannedAt: t0, DueAt: t0}}}
	if _, err := s.PauseJob(job.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.CommitFire(plan); !errors.Is(err, ErrStaleJob) {
		t.Fatalf("got %v, want ErrStaleJob", err)
	}
	runs, _ := s.JobRuns(job.ID, 10)
	if len(runs) != 0 {
		t.Fatalf("a paused job fired: %d runs", len(runs))
	}
}

func TestIdempotentCreate(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	a, created, _ := s.CreateJob(JobSpec{Tenant: "acme", RunAt: t0}, "key-1")
	b, again, _ := s.CreateJob(JobSpec{Tenant: "acme", RunAt: t0}, "key-1")
	if !created || again || a.ID != b.ID {
		t.Fatalf("created=%v again=%v ids %s %s", created, again, a.ID, b.ID)
	}
	c, _, _ := s.CreateJob(JobSpec{Tenant: "other", RunAt: t0}, "key-1")
	if c.ID == a.ID {
		t.Fatal("idempotency keys must be scoped by tenant")
	}
}

func TestValidation(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	bad := []JobSpec{
		{Cron: "61 * * * *"},
		{Cron: "0 2 * * *", TimeZone: "Mars/Olympus"},
		{},                             // neither cron nor run_at
		{Cron: "0 * * * *", RunAt: t0}, // both
		{Cron: "0 * * * *", Priority: "urgent"},
		{Cron: "0 * * * *", Window: 25 * time.Hour},
		{Cron: "0 * * * *", Workflow: []StepSpec{{Name: "a", DependsOn: []string{"a"}}}},
	}
	for i, spec := range bad {
		spec.Tenant = "acme"
		if _, _, err := s.CreateJob(spec, ""); err == nil {
			t.Errorf("spec %d accepted: %+v", i, spec)
		}
	}
}

func TestRetriesWithBackoffThenDeadLetter(t *testing.T) {
	s, clock := newTestStore(StoreConfig{})
	job := mustCreate(t, s, JobSpec{RunAt: t0, MaxAttempts: 3})
	clock.Set(t0)
	fireOnce(t, s, "a")
	// Complete is reported at the due time itself, so with backoff 10 s
	// doubling (no jitter) attempt 2 is due at +10 s and attempt 3 at +30 s.
	wantDue := []time.Duration{0, 10 * time.Second, 30 * time.Second}
	for attempt := 1; attempt <= 3; attempt++ {
		clock.Set(t0.Add(wantDue[attempt-1]))
		l := lease(t, s)
		if l.Attempt != attempt {
			t.Fatalf("attempt %d leased as attempt %d", attempt, l.Attempt)
		}
		if err := s.Complete(l.RunID, l.Token, OutcomeError, "boom", time.Second); err != nil {
			t.Fatal(err)
		}
		if attempt < 3 {
			clock.Set(t0.Add(wantDue[attempt]).Add(-time.Millisecond))
			if _, ok, _ := s.LeaseRun("w"); ok {
				t.Fatalf("attempt %d leased before its backoff elapsed", attempt+1)
			}
		}
	}
	runs, _ := s.JobRuns(job.ID, 1)
	if runs[0].State != RunDead || len(s.DeadLetters()) != 1 {
		t.Fatalf("state %s, dead letters %d", runs[0].State, len(s.DeadLetters()))
	}
}

func TestVisibilityTimeoutRedeliversAndTheLateWorkerIsIgnored(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Visibility: 30 * time.Second})
	job := mustCreate(t, s, JobSpec{RunAt: t0})
	clock.Set(t0)
	fireOnce(t, s, "a")
	first := lease(t, s)
	clock.Set(t0.Add(31 * time.Second)) // no heartbeat: the lease expires
	if _, ok, _ := s.LeaseRun("w2"); ok {
		t.Fatal("redelivered before the retry backoff")
	}
	clock.Advance(10 * time.Second) // the retry backoff of the failed attempt
	second := lease(t, s)
	if second.RunID != first.RunID || second.Attempt != 2 || second.IdemKey != first.IdemKey {
		t.Fatalf("redelivery: %+v after %+v", second, first)
	}
	if err := s.Complete(first.RunID, first.Token, OutcomeOK, "", time.Second); !errors.Is(err, ErrStaleLease) {
		t.Fatalf("the first worker's late ack: %v, want ErrStaleLease", err)
	}
	if err := s.Complete(second.RunID, second.Token, OutcomeOK, "", time.Second); err != nil {
		t.Fatal(err)
	}
	runs, _ := s.JobRuns(job.ID, 1)
	if runs[0].State != RunSucceeded {
		t.Fatalf("state %s", runs[0].State)
	}
}

func TestHeartbeatKeepsALongRunLeased(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Visibility: 30 * time.Second})
	mustCreate(t, s, JobSpec{RunAt: t0, Timeout: 5 * time.Minute})
	clock.Set(t0)
	fireOnce(t, s, "a")
	l := lease(t, s)
	for i := 0; i < 10; i++ {
		clock.Advance(20 * time.Second)
		if _, err := s.Heartbeat(l.RunID, l.Token); err != nil {
			t.Fatalf("heartbeat %d: %v", i, err)
		}
	}
	if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", 200*time.Second); err != nil {
		t.Fatalf("200 s run with heartbeats: %v", err)
	}
}

func TestCancelRunningRun(t *testing.T) {
	s, clock := newTestStore(StoreConfig{})
	mustCreate(t, s, JobSpec{RunAt: t0})
	clock.Set(t0)
	fireOnce(t, s, "a")
	l := lease(t, s)
	if _, err := s.CancelRun(l.RunID); err != nil {
		t.Fatal(err)
	}
	cancel, err := s.Heartbeat(l.RunID, l.Token)
	if err != nil || !cancel {
		t.Fatalf("heartbeat after cancel: cancel=%v err=%v", cancel, err)
	}
	if err := s.Complete(l.RunID, l.Token, OutcomeCancelled, "", time.Second); err != nil {
		t.Fatal(err)
	}
	r, _ := s.GetRun(l.RunID)
	if r.State != RunCancelled {
		t.Fatalf("state %s", r.State)
	}
	if _, err := s.CancelRun(l.RunID); !errors.Is(err, ErrNotCancellable) {
		t.Fatalf("cancelling a finished run: %v", err)
	}
}

func TestConcurrencyPolicies(t *testing.T) {
	for _, tc := range []struct {
		policy       string
		wantActive   int
		wantSkipped  int
		wantCanceled int
	}{
		{ConcurrencyAllow, 2, 0, 0},
		{ConcurrencyForbid, 1, 1, 0},
		{ConcurrencyReplace, 1, 0, 1},
	} {
		s, clock := newTestStore(StoreConfig{})
		job := mustCreate(t, s, JobSpec{Cron: "* * * * *", Concurrency: tc.policy, Timeout: 10 * time.Minute})
		clock.Set(t0)
		fireOnce(t, s, "a")
		lease(t, s) // the 10:00 run is running
		clock.Set(t0.Add(time.Minute))
		fireOnce(t, s, "b")
		runs, _ := s.JobRuns(job.ID, 10)
		active, skipped, cancelled := 0, 0, 0
		for _, r := range runs {
			switch {
			case r.State == RunSkipped:
				skipped++
			case r.State == RunCancelled || (r.State == RunRunning && s.runs[r.ID].cancelRequested):
				cancelled++
			case !Terminal(r.State):
				active++
			}
		}
		if active != tc.wantActive || skipped != tc.wantSkipped || cancelled != tc.wantCanceled {
			t.Errorf("%s: active %d skipped %d cancelled %d", tc.policy, active, skipped, cancelled)
		}
	}
}

func TestTenantQuotaAndFairQueue(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Fairness: FairWFQ, TenantMaxRunning: 2})
	for i := 0; i < 10; i++ {
		mustCreate(t, s, JobSpec{Tenant: "bulk", RunAt: t0})
	}
	mustCreate(t, s, JobSpec{Tenant: "small", RunAt: t0})
	clock.Set(t0)
	fireOnce(t, s, "a")
	var got []string
	for {
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		got = append(got, l.Tenant)
	}
	// Quota: at most 2 bulk runs at once; fairness: small is not behind 10.
	if len(got) != 3 {
		t.Fatalf("leased %v, want 2 bulk and 1 small", got)
	}
	small := false
	for _, x := range got {
		small = small || x == "small"
	}
	if !small {
		t.Fatalf("small tenant starved: %v", got)
	}
}

func TestFIFOPutsASmallTenantBehindTheBulk(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Fairness: FairFIFO})
	for i := 0; i < 10; i++ {
		mustCreate(t, s, JobSpec{Tenant: "bulk", RunAt: t0})
	}
	mustCreate(t, s, JobSpec{Tenant: "small", RunAt: t0.Add(time.Second)})
	clock.Set(t0.Add(time.Second))
	fireOnce(t, s, "a")
	var last string
	for {
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		last = l.Tenant
	}
	if last != "small" {
		t.Fatalf("FIFO served small before the bulk backlog (last %s)", last)
	}
}

func TestPriorityWithinATenant(t *testing.T) {
	s, clock := newTestStore(StoreConfig{})
	mustCreate(t, s, JobSpec{RunAt: t0, Priority: PriorityLow, Name: "low"})
	mustCreate(t, s, JobSpec{RunAt: t0, Name: "normal"})
	mustCreate(t, s, JobSpec{RunAt: t0, Priority: PriorityHigh, Name: "high"})
	clock.Set(t0)
	fireOnce(t, s, "a")
	var order []Priority
	for {
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		order = append(order, s.runs[l.RunID].Priority)
	}
	if len(order) != 3 || order[0] != PriorityHigh || order[1] != PriorityNormal || order[2] != PriorityLow {
		t.Fatalf("order %v", order)
	}
}

func TestWorkflowRunsInDependencyOrder(t *testing.T) {
	s, clock := newTestStore(StoreConfig{})
	job := mustCreate(t, s, JobSpec{RunAt: t0, Workflow: []StepSpec{
		{Name: "extract"}, {Name: "a", DependsOn: []string{"extract"}}, {Name: "b", DependsOn: []string{"extract"}},
		{Name: "load", DependsOn: []string{"a", "b"}}}})
	clock.Set(t0)
	fireOnce(t, s, "a")
	var order []string
	for i := 0; i < 10; i++ {
		var batch []RunLease
		for {
			l, ok, _ := s.LeaseRun("w")
			if !ok {
				break
			}
			batch = append(batch, l)
		}
		if len(batch) == 0 {
			break
		}
		for _, l := range batch {
			order = append(order, l.Step)
			if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second); err != nil {
				t.Fatal(err)
			}
		}
	}
	want := []string{"extract", "a", "b", "load"}
	if len(order) != len(want) {
		t.Fatalf("order %v", order)
	}
	for i := range want {
		if order[i] != want[i] {
			t.Fatalf("order %v, want %v", order, want)
		}
	}
	runs, _ := s.JobRuns(job.ID, 10)
	wf, err := s.GetWorkflow(runs[0].WorkflowRun)
	if err != nil || wf.State != RunSucceeded {
		t.Fatalf("workflow %+v %v", wf, err)
	}
}

func TestDatabaseDownRejectsEverything(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	s.SetAvailable(false)
	if _, _, err := s.CreateJob(JobSpec{Tenant: "a", RunAt: t0}, ""); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("create: %v", err)
	}
	if _, _, err := s.LeaseRun("w"); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("lease: %v", err)
	}
	s.SetAvailable(true)
	if _, _, err := s.CreateJob(JobSpec{Tenant: "a", RunAt: t0}, ""); err != nil {
		t.Fatal(err)
	}
}
