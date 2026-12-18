// Unit tests for the simulation: it is deterministic, and the claims the
// README makes from its tables hold on a shorter run.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"reflect"
	"strings"
	"testing"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
)

func short(w Workload, d time.Duration) Workload {
	w.Duration, w.Warmup = d, 100*time.Millisecond
	return w
}

func TestRunIsDeterministic(t *testing.T) {
	w := short(RoutingMix, 300*time.Millisecond)
	s := RoutingSetups()[0]
	a, b := Run(w, s, DefaultCapacity), Run(w, s, DefaultCapacity)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
	s.Seed = 99
	if c := Run(w, s, DefaultCapacity); reflect.DeepEqual(a, c) {
		t.Fatal("another seed gave the same run")
	}
}

func TestStrongerCommitModesCostLatency(t *testing.T) {
	w := short(WriteHeavy, 400*time.Millisecond)
	var p50 []float64
	for _, m := range repl.Modes {
		r := Run(w, Setup{Name: m.String(), N: 3, Mode: m, Policy: repl.PolicyLagAware, LagThreshold: time.Second},
			DefaultCapacity)
		if r.Writes == 0 || r.WriteErrors+r.WriteUnknown > 0 {
			t.Fatalf("%v: %d acked, %d errors, %d unknown", m, r.Writes, r.WriteErrors, r.WriteUnknown)
		}
		p50 = append(p50, r.WriteP50)
	}
	if !(p50[0] < p50[1] && p50[1] < p50[2]) {
		t.Fatalf("write p50 async %v, semisync %v, quorum %v", p50[0], p50[1], p50[2])
	}
}

func TestReplicasScaleReads(t *testing.T) {
	w := short(ReadHeavy, 300*time.Millisecond)
	rs := RunAll(w, ReadScalingSetups())
	if rs[0].ReadsShed == 0 || rs[3].ReadsShed != 0 {
		t.Fatalf("shed: primary only %d, 7 replicas %d", rs[0].ReadsShed, rs[3].ReadsShed)
	}
	if rs[2].ReadsPerSec < 2.5*rs[0].ReadsPerSec || rs[3].ReadsPerSec <= rs[2].ReadsPerSec {
		t.Fatalf("reads/s: %v %v %v %v", rs[0].ReadsPerSec, rs[1].ReadsPerSec, rs[2].ReadsPerSec, rs[3].ReadsPerSec)
	}
}

func TestRoutingPoliciesAndTheirAnomalies(t *testing.T) {
	w := short(RoutingMix, 500*time.Millisecond)
	by := map[string]Result{}
	for _, r := range RunAll(w, RoutingSetups()) {
		by[r.Policy] = r
	}
	any := by[string(repl.PolicyAny)]
	if any.StaleReads == 0 || any.RYWViolations == 0 || any.MonoViolations == 0 {
		t.Fatalf("any-replica should show every anomaly: %+v", any)
	}
	if r := by[string(repl.PolicySession)]; r.RYWViolations != 0 || r.Fallbacks == 0 {
		t.Fatalf("session: %d read-your-writes violations, %d fallbacks", r.RYWViolations, r.Fallbacks)
	}
	if r := by[string(repl.PolicyPinned)]; r.MonoViolations != 0 {
		t.Fatalf("pinned: %d monotonic violations", r.MonoViolations)
	}
	if r := by[string(repl.PolicyLSNFloor)]; r.RYWViolations != 0 || r.MonoViolations != 0 {
		t.Fatalf("lsn-floor: %+v", r)
	}
	if r := by[string(repl.PolicyPrimary)]; r.StaleReads != 0 || r.PrimaryReads != r.Reads {
		t.Fatalf("primary: %+v", r)
	}
}

func TestFailoverLosesAsyncWritesOnlyWhenReplicasAreFarBehind(t *testing.T) {
	w := short(FailoverMix, 1500*time.Millisecond)
	for _, s := range FailoverSetups() {
		s.CrashAt, s.LeaseTTL = 300*time.Millisecond, 300*time.Millisecond
		r := Run(w, s, DefaultCapacity)
		if r.FailoverEpoch != 2 || r.FailoverMs <= 0 {
			t.Fatalf("%s: no failover: %+v", s.Name, r)
		}
		far := strings.Contains(s.Name, "another region")
		if far != (r.AckedLost > 0) {
			t.Fatalf("%s: lost %d acknowledged writes", s.Name, r.AckedLost)
		}
		if s.Mode != repl.Async && r.AckedLost != 0 {
			t.Fatalf("%s lost writes", s.Name)
		}
	}
}

func TestTableHasOneLinePerResult(t *testing.T) {
	rs := []Result{{Name: "a"}, {Name: "b"}}
	for _, kind := range []string{"write", "read", "routing", "failover"} {
		out := Table(rs, kind)
		if !strings.Contains(out, "| a ") || !strings.Contains(out, "| b ") {
			t.Fatalf("%s table:\n%s", kind, out)
		}
	}
}

func TestSumMetricWhere(t *testing.T) {
	text := "# TYPE x_total counter\nx_total{mode=\"a\",result=\"committed\"} 2\n" +
		"x_total{mode=\"a\",result=\"committed_degraded\"} 3\nx_total{mode=\"a\",result=\"timeout\"} 4\nxy_total 9\n"
	if got := SumMetricWhere(text, "x_total", `result="committed`); got != 5 {
		t.Fatalf("committed = %v", got)
	}
	if got := SumMetricWhere(text, "x_total", ""); got != 9 {
		t.Fatalf("all = %v", got)
	}
}
