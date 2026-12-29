// Every store call fails fast with ErrUnavailable while the database is
// down, and the read replica serves what a job looked like ReplicaLag ago.
//
// Author: Animesh Kumar Dubey
package scheduler

import (
	"errors"
	"testing"
	"time"
)

func TestEveryCallFailsWhileTheDatabaseIsDown(t *testing.T) {
	s, _ := newTestStore(StoreConfig{})
	v := mustCreate(t, s, JobSpec{RunAt: t0})
	s.SetAvailable(false)
	calls := map[string]func() error{
		"AcquireLease":   func() error { _, _, err := s.AcquireLease(0, "a", time.Second); return err },
		"ApplyEffect":    func() error { _, err := s.ApplyEffect("r", 1, "k", 1); return err },
		"CancelRun":      func() error { _, err := s.CancelRun("r"); return err },
		"CommitFire":     func() error { _, err := s.CommitFire(FirePlan{}); return err },
		"Complete":       func() error { return s.Complete("r", 1, OutcomeOK, "", time.Second) },
		"CreateJob":      func() error { _, _, err := s.CreateJob(JobSpec{RunAt: t0}, ""); return err },
		"DueJobs":        func() error { _, err := s.DueJobs(0, t0, 10); return err },
		"GetJob":         func() error { _, err := s.GetJob(v.ID); return err },
		"GetRun":         func() error { _, err := s.GetRun("r"); return err },
		"GetWorkflow":    func() error { _, err := s.GetWorkflow("w"); return err },
		"Heartbeat":      func() error { _, err := s.Heartbeat("r", 1); return err },
		"JobRuns":        func() error { _, err := s.JobRuns(v.ID, 10); return err },
		"LeaseRun":       func() error { _, _, err := s.LeaseRun("w"); return err },
		"LiveNodes":      func() error { _, err := s.LiveNodes(); return err },
		"NodeHeartbeat":  func() error { return s.NodeHeartbeat("a", time.Second) },
		"ReleaseLease":   func() error { return s.ReleaseLease(0, "a", 1) },
		"RenewLease":     func() error { _, err := s.RenewLease(0, "a", 1, time.Second); return err },
		"ReplicaDueJobs": func() error { _, err := s.ReplicaDueJobs(0, t0, 10); return err },
		"ReplicaGetJob":  func() error { _, err := s.ReplicaGetJob(v.ID); return err },
		"PauseJob":       func() error { _, err := s.PauseJob(v.ID); return err },
	}
	for name, call := range calls {
		if err := call(); !errors.Is(err, ErrUnavailable) {
			t.Errorf("%s while the database is down = %v, want ErrUnavailable", name, err)
		}
	}
	s.SetAvailable(true)
	if _, err := s.GetJob(v.ID); err != nil {
		t.Errorf("GetJob after the database came back: %v", err)
	}
}

func TestReplicaReadsLag(t *testing.T) {
	s, clock := newTestStore(StoreConfig{ReplicaLag: 5 * time.Second})
	v := mustCreate(t, s, JobSpec{RunAt: t0.Add(time.Hour)})
	if _, err := s.ReplicaGetJob(v.ID); !errors.Is(err, ErrNotFound) {
		t.Errorf("a job created just now is on the replica already: %v", err)
	}
	if _, err := s.ReplicaGetJob("nope"); !errors.Is(err, ErrNotFound) {
		t.Errorf("ReplicaGetJob of an unknown job = %v", err)
	}
	clock.Advance(6 * time.Second)
	if _, err := s.PauseJob(v.ID); err != nil {
		t.Fatal(err)
	}
	got, err := s.ReplicaGetJob(v.ID)
	if err != nil || got.Paused {
		t.Errorf("the replica shows %+v, %v; want the job as it was before the pause", got, err)
	}
	clock.Advance(6 * time.Second)
	if got, err := s.ReplicaGetJob(v.ID); err != nil || !got.Paused {
		t.Errorf("after the lag the replica shows %+v, %v; want it paused", got, err)
	}
	if _, err := s.PauseJob("nope"); !errors.Is(err, ErrNotFound) {
		t.Errorf("PauseJob of an unknown job = %v", err)
	}
}
