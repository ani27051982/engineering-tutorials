// Unit tests for the simulation: determinism and the properties the
// lesson's tables rely on, on a smaller workload so they stay fast.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"testing"

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

func small() Workload {
	w := DefaultWorkload()
	w.Users, w.RatePerS, w.DurationS = 4000, 600, 45
	w.KillAtS, w.AddAtS = 15, 30
	return w
}

func TestRunIsDeterministic(t *testing.T) {
	cfg := Config{Name: "cookie", Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true}
	a, b := Run(small(), cfg), Run(small(), cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatal("two runs with the same seed differ")
	}
	if a.Requests == 0 || a.OK+a.Errors != a.Requests {
		t.Fatalf("requests %d ok %d errors %d", a.Requests, a.OK, a.Errors)
	}
}

func TestSyncReplicaWithMigrationLosesNothing(t *testing.T) {
	r := Run(small(), Config{Name: "ring", Method: "consistent-hash", Replication: sticky.ReplicateSync, Migrate: true})
	if r.SessionsLost != 0 || r.StaleReads != 0 {
		t.Fatalf("lost %d stale %d", r.SessionsLost, r.StaleReads)
	}
	none := Run(small(), Config{Name: "ring", Method: "consistent-hash", Replication: sticky.ReplicateNone})
	if none.SessionsLost == 0 {
		t.Fatal("without a replica the crash must lose sessions")
	}
}

func TestSourceIPHashIsTheMostUneven(t *testing.T) {
	ip := Run(small(), Config{Name: "ip", Method: "source-ip", Replication: sticky.ReplicateSync, Migrate: true})
	ck := Run(small(), Config{Name: "cookie", Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	if ip.Phases[0].Spread.MaxOverAvg <= ck.Phases[0].Spread.MaxOverAvg {
		t.Fatalf("source IP max/avg %v should exceed cookie %v", ip.Phases[0].Spread.MaxOverAvg, ck.Phases[0].Spread.MaxOverAvg)
	}
	if ck.MovedAtAdd != 0 {
		t.Fatalf("cookie affinity moved %v%% of users when a node joined", ck.MovedAtAdd)
	}
}

func TestSumMetricWhere(t *testing.T) {
	text := "# HELP x y\nx_total{a=\"1\"} 2\nx_total{a=\"2\"} 3\nx_total_other 9\nx_total 1\n"
	if got := SumMetricWhere(text, "x_total", ""); got != 6 {
		t.Fatalf("all: %v", got)
	}
	if got := SumMetricWhere(text, "x_total", `a="2"`); got != 3 {
		t.Fatalf("filtered: %v", got)
	}
}
