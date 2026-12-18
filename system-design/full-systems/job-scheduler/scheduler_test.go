// Unit tests of the scheduler nodes: partition leases and failover, the
// rebalance, the zombie that is fenced, misfire policies, smearing, spread
// windows, clock skew and a slow database. Virtual clock throughout.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"testing"
	"time"
)

// tickAll advances the clock in steps and ticks every live node.
func tickAll(clock *ManualClock, until time.Time, step time.Duration, nodes ...*Node) {
	for !clock.Now().After(until) {
		for _, n := range nodes {
			n.Tick()
		}
		clock.Advance(step)
	}
}

func runsOf(t *testing.T, s *Store, jobID string) []Run {
	t.Helper()
	runs, err := s.JobRuns(jobID, 1000)
	if err != nil {
		t.Fatal(err)
	}
	return runs
}

func TestNodesSplitPartitionsAndTakeOverAfterACrash(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 16})
	a := NewNode(NodeConfig{ID: "a", Store: s})
	b := NewNode(NodeConfig{ID: "b", Store: s})
	tickAll(clock, t0, time.Second, a, b)
	tickAll(clock, t0.Add(30*time.Second), time.Second, a, b)
	if len(a.Owned())+len(b.Owned()) != 16 || len(a.Owned()) == 0 || len(b.Owned()) == 0 {
		t.Fatalf("owned a=%v b=%v", a.Owned(), b.Owned())
	}
	for _, p := range a.Owned() {
		if PreferredOwner(p, []string{"a", "b"}) != "a" {
			t.Fatalf("a owns %d, which rendezvous gives to b", p)
		}
	}
	a.Crash()
	crashAt := clock.Now()
	for clock.Now().Before(crashAt.Add(time.Minute)) && len(b.Owned()) < 16 {
		b.Tick()
		clock.Advance(time.Second)
	}
	took := clock.Now().Sub(crashAt)
	if len(b.Owned()) != 16 {
		t.Fatalf("b owns %d partitions after a's crash", len(b.Owned()))
	}
	if took > 12*time.Second { // lease TTL 10 s plus a tick or two
		t.Fatalf("failover took %v", took)
	}
}

func TestEveryFireTimeFiresOnceAcrossAFailover(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 8})
	var jobs []JobView
	for i := 0; i < 40; i++ {
		jobs = append(jobs, mustCreate(t, s, JobSpec{Cron: "* * * * *", Concurrency: ConcurrencyAllow}))
	}
	a := NewNode(NodeConfig{ID: "a", Store: s})
	b := NewNode(NodeConfig{ID: "b", Store: s})
	nodes := []*Node{a, b}
	for clock.Now().Before(t0.Add(10 * time.Minute)) {
		if clock.Now().Equal(t0.Add(4 * time.Minute)) {
			a.Crash()
		}
		if clock.Now().Equal(t0.Add(7 * time.Minute)) {
			a.Restart()
		}
		for _, n := range nodes {
			n.Tick()
		}
		clock.Advance(time.Second)
	}
	for _, j := range jobs {
		runs := runsOf(t, s, j.ID)
		seen := map[time.Time]int{}
		for _, r := range runs {
			seen[r.ScheduledAt]++
		}
		for m := 0; m < 10; m++ {
			if seen[t0.Add(time.Duration(m)*time.Minute)] != 1 {
				t.Fatalf("job %s minute %d fired %d times", j.ID, m, seen[t0.Add(time.Duration(m)*time.Minute)])
			}
		}
	}
}

func TestZombieNodeIsFenced(t *testing.T) {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "* * * * *"})
	a := NewNode(NodeConfig{ID: "a", Store: s})
	b := NewNode(NodeConfig{ID: "b", Store: s})
	tickAll(clock, t0.Add(-time.Second), time.Second, a, b) // from 09:59:58
	zombie, other := a, b
	if len(b.Owned()) == 1 {
		zombie, other = b, a
	}
	clock.Set(t0)
	plans := zombie.Prepare() // reads 10:00 as due, then "pauses"
	if len(plans) != 1 {
		t.Fatalf("zombie planned %d fires", len(plans))
	}
	tickAll(clock, t0.Add(20*time.Second), time.Second, other)
	zombie.Commit(plans) // wakes up with its old token
	if zombie.Stats().Fenced != 1 {
		t.Fatalf("the zombie's commit was not fenced: %+v", zombie.Stats())
	}
	if n := len(runsOf(t, s, job.ID)); n != 1 {
		t.Fatalf("%d runs for 10:00, want 1", n)
	}
	if len(zombie.Owned()) != 0 {
		t.Fatal("a fenced node must drop the partition at once")
	}
}

func misfireRuns(t *testing.T, policy string, smear time.Duration) []Run {
	s, clock := newTestStore(StoreConfig{Partitions: 1})
	job := mustCreate(t, s, JobSpec{Cron: "*/15 * * * *", Misfire: policy, Concurrency: ConcurrencyAllow})
	n := NewNode(NodeConfig{ID: "a", Store: s, SmearWindow: smear})
	tickAll(clock, t0.Add(time.Second), time.Second, n) // from 09:59:58: fires 10:00
	n.Crash()
	clock.Set(t0.Add(61*time.Minute + 30*time.Second)) // 11:01:30: missed 10:15 to 11:00, all over 60 s late
	n.Restart()
	tickAll(clock, clock.Now().Add(2*time.Second), time.Second, n)
	return runsOf(t, s, job.ID)
}

func TestMisfirePolicies(t *testing.T) {
	count := func(runs []Run) (normal, catchUp int) {
		for _, r := range runs {
			if r.CatchUp {
				catchUp++
			} else {
				normal++
			}
		}
		return
	}
	if n, c := count(misfireRuns(t, MisfireFireOnce, 0)); n != 1 || c != 1 {
		t.Errorf("fire_once_now: %d normal, %d catch-up; want 1 and 1", n, c)
	}
	if n, c := count(misfireRuns(t, MisfireFireAll, 0)); n != 1 || c != 4 {
		t.Errorf("fire_all: %d normal, %d catch-up; want 1 and 4", n, c)
	}
	if n, c := count(misfireRuns(t, MisfireSkip, 0)); n != 1 || c != 0 {
		t.Errorf("skip: %d normal, %d catch-up; want 1 and 0", n, c)
	}
	once := misfireRuns(t, MisfireFireOnce, 0)
	for _, r := range once {
		if r.CatchUp && !r.ScheduledAt.Equal(t0.Add(time.Hour)) {
			t.Errorf("fire_once_now fired %v, want the latest missed time 11:00", r.ScheduledAt)
		}
	}
}

func TestSmearSpreadsCatchUpRuns(t *testing.T) {
	runs := misfireRuns(t, MisfireFireAll, 10*time.Minute)
	recovered := t0.Add(61*time.Minute + 30*time.Second)
	distinct := map[time.Time]bool{}
	for _, r := range runs {
		if !r.CatchUp {
			continue
		}
		if r.DueAt.Before(recovered) || r.DueAt.After(recovered.Add(10*time.Minute)) {
			t.Fatalf("catch-up due %v, want within 10 min of %v", r.DueAt, recovered)
		}
		distinct[r.DueAt] = true
	}
	if len(distinct) < 3 {
		t.Fatalf("smear put 4 catch-up runs on %d distinct times", len(distinct))
	}
}

func TestSpreadWindowIsDeterministicAndBounded(t *testing.T) {
	nominal := t0
	a := PlannedAt("job-000001", nominal, 30*time.Minute)
	if a != PlannedAt("job-000001", nominal, 30*time.Minute) {
		t.Fatal("PlannedAt must be a pure function")
	}
	seen := map[time.Duration]bool{}
	for i := 0; i < 1000; i++ {
		off := PlannedAt("job-"+itoa6(i), nominal, 30*time.Minute).Sub(nominal)
		if off < 0 || off >= 30*time.Minute {
			t.Fatalf("offset %v out of the window", off)
		}
		seen[off/time.Minute] = true
	}
	if len(seen) < 29 {
		t.Fatalf("1,000 jobs only use %d of 30 minutes", len(seen))
	}
}

func itoa6(i int) string {
	b := []byte("000000")
	for k := 5; k >= 0 && i > 0; k-- {
		b[k] = byte('0' + i%10)
		i /= 10
	}
	return string(b)
}

func TestClockSkewFiresEarlyOnlyWithTheLocalClock(t *testing.T) {
	for _, local := range []bool{false, true} {
		clock := NewManualClock(t0.Add(-60 * time.Second)) // the database says 09:59:00
		s := NewStore(StoreConfig{Clock: clock, Partitions: 1})
		job := mustCreate(t, s, JobSpec{RunAt: t0})
		skewed := SkewedClock{Base: clock, Skew: 90 * time.Second} // this node thinks it is 10:00:30
		n := NewNode(NodeConfig{ID: "fast", Store: s, Clock: skewed, UseLocalClock: local})
		n.Tick()
		n.Tick()
		fired := len(runsOf(t, s, job.ID)) > 0
		if fired != local {
			t.Errorf("UseLocalClock=%v: fired 60 s early = %v", local, fired)
		}
	}
}

func TestSlowDatabaseStopsANodeNearTheEndOfItsLease(t *testing.T) {
	slow := false
	var clock *ManualClock
	s, clock := newTestStore(StoreConfig{Partitions: 1, AfterCall: func(op string) {
		if slow && op == "renew_lease" {
			clock.Advance(9 * time.Second) // the renewal answers 9 s later
		}
	}})
	job := mustCreate(t, s, JobSpec{RunAt: t0})
	n := NewNode(NodeConfig{ID: "a", Store: s}) // lease TTL 10 s, renewed every 3.3 s, safety margin 2 s
	n.Tick()                                    // 09:59:58: acquires the lease
	slow = true
	clock.Set(t0.Add(2 * time.Second))
	n.Tick() // 10:00:02: renews, the answer comes at 10:00:11; by its own count the lease ends at 10:00:12
	if got := len(runsOf(t, s, job.ID)); got != 0 {
		t.Fatalf("a node inside the safety margin fired %d runs", got)
	}
	slow = false
	clock.Advance(4 * time.Second)
	n.Tick() // a fast renewal, then the fire
	if got := len(runsOf(t, s, job.ID)); got != 1 {
		t.Fatalf("after a fast renewal: %d runs, want 1", got)
	}
}
