// Unit tests of the in-process runtime: real goroutines, a real clock and
// short durations. They assert outcomes (succeeded, timed out, cancelled,
// failed over), never speed.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"context"
	"strings"
	"testing"
	"time"
)

func startCluster(t *testing.T, nodes, workers int) (*Store, *Cluster) {
	t.Helper()
	s := NewStore(StoreConfig{Partitions: 8, Visibility: 500 * time.Millisecond, Seed: 1,
		Backoff: Backoff{Base: 20 * time.Millisecond, Max: 100 * time.Millisecond, Factor: 2, Jitter: JitterFull}})
	c := NewCluster(ClusterConfig{Store: s, Nodes: nodes, Workers: workers, Tick: 10 * time.Millisecond,
		LeaseTTL: 300 * time.Millisecond})
	c.Start(context.Background())
	t.Cleanup(c.Stop)
	return s, c
}

func waitState(t *testing.T, s *Store, jobID string, want string) Run {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		runs, _ := s.JobRuns(jobID, 1)
		if len(runs) == 1 && runs[0].State == want {
			return runs[0]
		}
		time.Sleep(5 * time.Millisecond)
	}
	runs, _ := s.JobRuns(jobID, 1)
	t.Fatalf("job %s never reached %s: %+v", jobID, want, runs)
	return Run{}
}

func TestWorkerRunsRetriesAndTimesOut(t *testing.T) {
	s, _ := startCluster(t, 2, 4)
	now := s.Now()
	ok := mustCreate(t, s, JobSpec{RunAt: now, Work: WorkSpec{Duration: 5 * time.Millisecond}})
	flaky := mustCreate(t, s, JobSpec{RunAt: now, MaxAttempts: 3, Work: WorkSpec{FailAttempts: 1}})
	slow := mustCreate(t, s, JobSpec{RunAt: now, MaxAttempts: 1, Timeout: 30 * time.Millisecond, Work: WorkSpec{Duration: time.Second}})
	crash := mustCreate(t, s, JobSpec{RunAt: now, MaxAttempts: 3, Work: WorkSpec{CrashAttempts: 1}})
	waitState(t, s, ok.ID, RunSucceeded)
	if r := waitState(t, s, flaky.ID, RunSucceeded); r.Attempt != 2 {
		t.Errorf("flaky succeeded on attempt %d, want 2", r.Attempt)
	}
	if r := waitState(t, s, slow.ID, RunDead); !strings.HasPrefix(r.Reason, OutcomeTimeout) {
		t.Errorf("slow job reason %q", r.Reason)
	}
	r := waitState(t, s, crash.ID, RunSucceeded)
	if r.Attempt != 2 || s.EffectCounts()[r.IdemKey()] != 1 {
		t.Errorf("crash-after-effect: attempt %d, effects %d", r.Attempt, s.EffectCounts()[r.IdemKey()])
	}
}

func TestWorkerStopsACancelledRun(t *testing.T) {
	s, _ := startCluster(t, 1, 2)
	job := mustCreate(t, s, JobSpec{RunAt: s.Now(), Timeout: time.Minute, Work: WorkSpec{Duration: time.Minute}})
	r := waitState(t, s, job.ID, RunRunning)
	if _, err := s.CancelRun(r.ID); err != nil {
		t.Fatal(err)
	}
	waitState(t, s, job.ID, RunCancelled)
}

func TestClusterFailsOverToAnotherNode(t *testing.T) {
	s, c := startCluster(t, 2, 2)
	deadline := time.Now().Add(5 * time.Second)
	for len(s.Stats().OwnedByNode) < 2 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	c.Node("sched-1").Crash()
	var jobs []JobView
	for i := 0; i < 20; i++ {
		jobs = append(jobs, mustCreate(t, s, JobSpec{RunAt: s.Now().Add(50 * time.Millisecond)}))
	}
	for _, j := range jobs {
		r := waitState(t, s, j.ID, RunSucceeded)
		if r.FiredBy != "sched-2" {
			t.Errorf("job %s fired by %s after sched-1 crashed", j.ID, r.FiredBy)
		}
	}
}

func TestMetricsExposition(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	s.Metrics().Lateness.Observe(0.5)
	text := s.Metrics().Registry.String()
	for _, name := range []string{"# TYPE run_lateness_seconds histogram", "runs_queued", "scheduler_fires_total", "dead_letter_runs"} {
		if !strings.Contains(text, name) {
			t.Errorf("metrics output lacks %q", name)
		}
	}
}
