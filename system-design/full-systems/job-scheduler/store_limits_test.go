// Unit tests of what the store must not do: hold its lock while a client
// or a log reader is slow, grow without end, accept input that stalls or
// confuses it, or tell the API something that is not true.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"fmt"
	"log/slog"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"
)

// answersWhile checks that the store still works while something else hangs.
func answersWhile(t *testing.T, s *Store, what string) {
	t.Helper()
	done := make(chan struct{})
	go func() {
		s.metrics.RunsStarted.Inc("acme")
		s.metrics.Lateness.Observe(0.1)
		_, _, _ = s.LeaseRun("w")
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		t.Fatalf("the store is stuck behind %s", what)
	}
}

// stuckWriter is a client that stops reading: Write returns only when the
// test ends.
type stuckWriter struct {
	once    sync.Once
	entered chan struct{}
	release chan struct{}
}

func newStuckWriter() *stuckWriter {
	return &stuckWriter{entered: make(chan struct{}), release: make(chan struct{})}
}

func (w *stuckWriter) Write(p []byte) (int, error) {
	w.once.Do(func() { close(w.entered) })
	<-w.release
	return len(p), nil
}

func TestASlowScraperDoesNotHoldALock(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	s.metrics.RunsStarted.Inc("acme")
	s.metrics.Lateness.Observe(0.1)
	// Every write of the exposition may be the one that hangs, so try each.
	for skip := 0; skip < 60; skip++ {
		w := newStuckWriter()
		passed := 0
		go func() {
			s.metrics.Registry.WritePrometheus(writerFunc(func(p []byte) (int, error) {
				if passed++; passed <= skip {
					return len(p), nil
				}
				return w.Write(p)
			}))
			w.once.Do(func() { close(w.entered) })
		}()
		<-w.entered
		answersWhile(t, s, "a client that stopped reading /metrics")
		close(w.release)
	}
}

type writerFunc func(p []byte) (int, error)

func (f writerFunc) Write(p []byte) (int, error) { return f(p) }

func TestASlowLogReaderDoesNotHoldTheStore(t *testing.T) {
	w := newStuckWriter()
	s, clock := newTestStore(StoreConfig{Logger: slog.New(slog.NewJSONHandler(w, nil))})
	mustCreate(t, s, JobSpec{RunAt: t0})
	clock.Set(t0)
	fireOnce(t, s, "a")
	l := lease(t, s)
	finished := make(chan error, 1)
	go func() { finished <- s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second) }()
	<-w.entered // "run finished" is being written, and nobody reads it
	answersWhile(t, s, "a log line nobody reads")
	close(w.release)
	if err := <-finished; err != nil {
		t.Fatal(err)
	}
}

func TestWorkflowSizeIsBounded(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	steps := func(n int) []StepSpec {
		out := make([]StepSpec, n)
		for i := range out {
			out[i].Name = fmt.Sprintf("s%03d", i)
		}
		return out
	}
	if _, _, err := s.CreateJob(JobSpec{RunAt: t0, Workflow: steps(MaxWorkflowSteps + 1)}, ""); err == nil {
		t.Errorf("a workflow of %d steps was accepted", MaxWorkflowSteps+1)
	}
	many := steps(2)
	for i := 0; i <= MaxWorkflowSteps; i++ {
		many[1].DependsOn = append(many[1].DependsOn, "s000")
	}
	if _, _, err := s.CreateJob(JobSpec{RunAt: t0, Workflow: many}, ""); err == nil {
		t.Errorf("a step with %d dependencies was accepted", len(many[1].DependsOn))
	}
	mustCreate(t, s, JobSpec{RunAt: t0, Workflow: steps(MaxWorkflowSteps)})
	clock.Set(t0)
	fireOnce(t, s, "a")
	if q, _, _ := s.Depths(); q != MaxWorkflowSteps {
		t.Errorf("%d steps queued, want %d", q, MaxWorkflowSteps)
	}
}

func TestNamesAreChecked(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	long := strings.Repeat("x", 129)
	for what, spec := range map[string]JobSpec{
		"a NUL in the tenant": {Tenant: "a\x00b"},
		"a long tenant":       {Tenant: long},
		"a newline in a name": {Tenant: "a", Name: "x\ny"},
		"a long name":         {Tenant: "a", Name: long},
		"a long step name":    {Tenant: "a", Workflow: []StepSpec{{Name: long}}},
		"a NUL in a step":     {Tenant: "a", Workflow: []StepSpec{{Name: "a\x00"}}},
		"the year 1500":       {Tenant: "a", RunAt: time.Date(1500, 1, 1, 0, 0, 0, 0, time.UTC)},
		"the year 9000":       {Tenant: "a", RunAt: time.Date(9000, 1, 1, 0, 0, 0, 0, time.UTC)},
	} {
		if spec.RunAt.IsZero() {
			spec.RunAt = t0
		}
		if _, _, err := s.CreateJob(spec, ""); err == nil {
			t.Errorf("%s was accepted", what)
		}
	}
	if _, _, err := s.CreateJob(JobSpec{Tenant: strings.Repeat("x", 128), Name: "Süddeutsche Köln 9 Uhr", RunAt: t0}, ""); err != nil {
		t.Errorf("a normal name was refused: %v", err)
	}
}

func TestTenantLabelsAreBounded(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	const tenants = 300
	for i := 0; i < tenants; i++ {
		mustCreate(t, s, JobSpec{Tenant: fmt.Sprintf("t%03d", i), RunAt: t0})
	}
	clock.Set(t0)
	fireOnce(t, s, "a")
	for i := 0; i < tenants; i++ {
		lease(t, s)
	}
	text := s.Metrics().Registry.String()
	if n := strings.Count(text, "runs_started_total{"); n != 201 {
		t.Errorf("%d series for %d tenants, want 200 and one for the rest", n, tenants)
	}
	if !strings.Contains(text, `runs_started_total{tenant="other"} 100`) || s.Metrics().RunsStarted.Total() != tenants {
		t.Errorf("the tenants over the limit are not counted together")
	}
}

func TestAFinishedJobHistoryIsForgottenAfter200Runs(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "* * * * * *"})
	flow := mustCreate(t, s, JobSpec{Cron: "* * * * * *", Workflow: []StepSpec{{Name: "x"}, {Name: "y", DependsOn: []string{"x"}}}})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	const fires = 500
	for i := 0; i < fires; i++ {
		n.Tick()
		for {
			l, ok, _ := s.LeaseRun("w")
			if !ok {
				break
			}
			if _, err := s.ApplyEffect(l.RunID, l.Token, l.IdemKey, l.Attempt); err != nil {
				t.Fatal(err)
			}
			if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", 0); err != nil {
				t.Fatal(err)
			}
		}
		clock.Advance(time.Second)
	}
	if a, b := len(runsOf(t, s, job.ID)), len(runsOf(t, s, flow.ID)); a != 200 || b != 200 {
		t.Fatalf("history %d and %d, want 200 each", a, b)
	}
	if len(s.runs) != 400 || len(s.effects) != 400 || len(s.effectCount) != 400 || len(s.workflows) != 100 || len(s.runKeys) != 500 {
		t.Errorf("kept runs %d, effects %d (%d), workflows %d, run keys %d", len(s.runs), len(s.effects), len(s.effectCount),
			len(s.workflows), len(s.runKeys))
	}
	keys, once, twice := s.EffectAudit() // the audit still covers every run
	if total := s.Stats().Effects; keys < 3*(fires-2) || once != keys || twice != 0 || total != keys {
		t.Errorf("audit: %d keys, %d once, %d twice, %d applied", keys, once, twice, total)
	}
}

// A run that falls out of the history before it ends is forgotten when it
// ends; a dead one stays, because the dead-letter queue shows it.
func TestARunLeavesTheHistoryBeforeItEnds(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "* * * * * *", Concurrency: ConcurrencyAllow, MaxAttempts: 1})
	n := NewNode(NodeConfig{ID: "a", Store: s})
	for i := 0; i < 260; i++ {
		clock.Advance(time.Second)
		n.Tick()
	}
	queued, _, _ := s.Depths()
	first := lease(t, s)
	if err := s.Complete(first.RunID, first.Token, OutcomeOK, "", 0); err != nil {
		t.Fatal(err)
	}
	second := lease(t, s)
	if err := s.Complete(second.RunID, second.Token, OutcomeError, "boom", 0); err != nil {
		t.Fatal(err)
	}
	if _, err := s.GetRun(first.RunID); !errors.Is(err, ErrNotFound) {
		t.Errorf("a finished run outside the history is still kept: %v", err)
	}
	if dlq := s.DeadLetters(); len(dlq) != 1 || dlq[0].JobID != job.ID {
		t.Errorf("dead letters %+v", dlq)
	}
	if len(s.runs) != queued-1 {
		t.Errorf("%d runs kept, want %d", len(s.runs), queued-1)
	}
}

// A step can leave the history in the very moment it ends: the step that it
// starts takes its place. It must be counted once, or its workflow run is
// forgotten while other steps are still there, or never.
func TestAWorkflowRunIsKeptAsLongAsItsSteps(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	mustCreate(t, s, JobSpec{Cron: "* * * * * *", Concurrency: ConcurrencyAllow, Workflow: []StepSpec{{Name: "a"},
		{Name: "b", DependsOn: []string{"a"}}, {Name: "c", DependsOn: []string{"b"}}}})
	n := NewNode(NodeConfig{ID: "n", Store: s})
	for len(s.runs) < maxHistory { // full: the oldest first step is the next to end
		clock.Advance(time.Second)
		n.Tick()
	}
	for {
		kept := map[string]int{}
		for _, r := range s.runs {
			kept[r.WorkflowRun]++
		}
		for id, wf := range s.workflows {
			if wf.rows != kept[id] {
				t.Fatalf("%s counts %d step runs, %d are kept", id, wf.rows, kept[id])
			}
			delete(kept, id)
		}
		if len(kept) != 0 {
			t.Fatalf("step runs are kept without their workflow run: %v", kept)
		}
		l, ok, _ := s.LeaseRun("w")
		if !ok {
			break
		}
		if err := s.Complete(l.RunID, l.Token, OutcomeOK, "", 0); err != nil {
			t.Fatal(err)
		}
	}
	if len(s.runs) != maxHistory {
		t.Errorf("%d runs kept, want %d", len(s.runs), maxHistory)
	}
}

func TestACancelledRetryIsNotCountedAsDelayed(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	mustCreate(t, s, JobSpec{RunAt: t0})
	clock.Set(t0)
	fireOnce(t, s, "a")
	l := lease(t, s)
	if err := s.Complete(l.RunID, l.Token, OutcomeError, "boom", 0); err != nil {
		t.Fatal(err)
	}
	if _, d, _ := s.Depths(); d != 1 {
		t.Fatalf("%d runs delayed, want the retry", d)
	}
	if _, err := s.CancelRun(l.RunID); err != nil {
		t.Fatal(err)
	}
	if _, d, _ := s.Depths(); d != 0 || s.Stats().Delayed != 0 {
		t.Errorf("a cancelled run still counts as delayed: %d", d)
	}
	clock.Advance(time.Hour)
	if _, ok, _ := s.LeaseRun("w"); ok {
		t.Error("the cancelled run was dispatched")
	}
	if _, d, _ := s.Depths(); d != 0 {
		t.Errorf("%d runs delayed after the retry time passed", d)
	}
}

func TestReasonExplainsTheFinalState(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	for i := 0; i < 3; i++ {
		mustCreate(t, s, JobSpec{RunAt: t0})
	}
	clock.Set(t0)
	fireOnce(t, s, "a")
	retried, late, failed := lease(t, s), lease(t, s), lease(t, s)
	_ = s.Complete(retried.RunID, retried.Token, OutcomeError, "boom", 0)
	_, _ = s.CancelRun(late.RunID)
	_ = s.Complete(late.RunID, late.Token, OutcomeOK, "", 0) // finished before the cancel reached the worker
	_, _ = s.CancelRun(failed.RunID)
	_ = s.Complete(failed.RunID, failed.Token, OutcomeError, "boom", 0)
	clock.Advance(10 * time.Second)
	again := lease(t, s)
	_ = s.Complete(again.RunID, again.Token, OutcomeOK, "", 0)
	for id, want := range map[string][2]string{retried.RunID: {RunSucceeded, ""}, late.RunID: {RunSucceeded, ""},
		failed.RunID: {RunCancelled, "cancelled by request"}} {
		if r, _ := s.GetRun(id); r.State != want[0] || r.Reason != want[1] {
			t.Errorf("run %s: %s, reason %q; want %s, reason %q", id, r.State, r.Reason, want[0], want[1])
		}
	}
}

func TestWorkflowShowsWhatItsStepsDo(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{RunAt: t0, Workflow: []StepSpec{{Name: "x"}, {Name: "y", DependsOn: []string{"x"}}}})
	clock.Set(t0)
	fireOnce(t, s, "a")
	run := runsOf(t, s, job.ID)[0]
	check := func(wantX, wantY, wantWF string) {
		t.Helper()
		wf, err := s.GetWorkflow(run.WorkflowRun)
		if err != nil || wf.Steps["x"].State != wantX || wf.Steps["y"].State != wantY || wf.State != wantWF {
			t.Errorf("x %s, y %s, workflow %s (%v); want %s, %s, %s", wf.Steps["x"].State, wf.Steps["y"].State, wf.State, err,
				wantX, wantY, wantWF)
		}
	}
	check(RunQueued, "waiting", "running")
	l := lease(t, s)
	check(RunRunning, "waiting", "running")
	_ = s.Complete(l.RunID, l.Token, OutcomeError, "boom", 0)
	check(RunRetryWait, "waiting", "running")
	if _, err := s.CancelRun(l.RunID); err != nil {
		t.Fatal(err)
	}
	check(RunCancelled, RunUpstreamFailed, RunCancelled)
}

func TestTheSameKeyWithAnotherJobIsRefused(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	a, _, err := s.CreateJob(JobSpec{Tenant: "acme", Name: "nightly", Cron: "30 2 * * *"}, "key-1")
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateJob(JobSpec{Tenant: "acme", Name: "other", Cron: "0 5 * * *"}, "key-1"); !errors.Is(err, ErrKeyReused) {
		t.Errorf("another job under the same key: %v, want ErrKeyReused", err)
	}
	if b, created, err := s.CreateJob(JobSpec{Tenant: "acme", Name: "nightly", Cron: "30 2 * * *"}, "key-1"); err != nil || created || b.ID != a.ID {
		t.Errorf("a real replay: %v created=%v %v", b.ID, created, err)
	}
}

func TestPartitionsOwnedDoesNotReadEveryRun(t *testing.T) {
	s, _ := newTestStore(StoreConfig{Partitions: 4})
	NewNode(NodeConfig{ID: "a", Store: s}).Tick()
	for i := 0; i < 100000; i++ {
		id := fmt.Sprint("r", i)
		s.runs[id] = &Run{ID: id, State: fmt.Sprint("state-", i)} // one map entry each if somebody counts them
	}
	var before, after runtime.MemStats
	runtime.ReadMemStats(&before)
	text := s.Metrics().Registry.String()
	runtime.ReadMemStats(&after)
	if used := after.TotalAlloc - before.TotalAlloc; used > 1<<20 {
		t.Errorf("one scrape with 100,000 runs in the store allocated %d bytes", used)
	}
	if !strings.Contains(text, `partitions_owned{owner="a"} 4`) {
		t.Error("partitions_owned is wrong")
	}
}
