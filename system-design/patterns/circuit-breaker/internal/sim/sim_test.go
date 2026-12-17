// Tests for the virtual-clock simulation: it is deterministic, and the
// effects the lesson claims hold on every configuration.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"strings"
	"testing"
)

func TestSimulationIsDeterministic(t *testing.T) {
	cfg := BreakerComparison()[4] // 10 x count window
	a, b := Run(cfg), Run(cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
	if a.Requests < 59000 || a.Requests > 61000 {
		t.Fatalf("%d requests for 1,000/s over 60 s", a.Requests)
	}
}

func TestBreakerProtectsDependencyAndCallers(t *testing.T) {
	rows := RunAll(BreakerComparison())
	for i := 0; i < len(rows); i += 3 {
		off, count, tw := rows[i], rows[i+1], rows[i+2]
		if off.Opens != 0 || off.Rejected != 0 || off.DetectS != -1 {
			t.Fatalf("%s: a missing breaker opened", off.Name)
		}
		for _, r := range []Result{count, tw} {
			if r.DepCallsPerSecond >= off.DepCallsPerSecond/2 {
				t.Errorf("%s: %v dependency calls/s, no breaker %v", r.Name, r.DepCallsPerSecond, off.DepCallsPerSecond)
			}
			if r.AvgInflight >= off.AvgInflight {
				t.Errorf("%s: in-flight %v not below %v", r.Name, r.AvgInflight, off.AvgInflight)
			}
			if r.DetectS < 0 || r.Opens == 0 {
				t.Errorf("%s never opened", r.Name)
			}
		}
		// A count window reacts faster than a 10 s time window at this rate.
		if count.DetectS >= tw.DetectS {
			t.Errorf("%s opened at %v, time window at %v", count.Name, count.DetectS, tw.DetectS)
		}
	}
	// More instances means each breaker sees less traffic: slower to open
	// and more probes in total.
	if !(rows[1].DetectS < rows[4].DetectS && rows[4].DetectS < rows[7].DetectS) {
		t.Errorf("count window open times %v %v %v should grow with instances", rows[1].DetectS, rows[4].DetectS, rows[7].DetectS)
	}
	if rows[7].DepCallsPerSecond <= rows[1].DepCallsPerSecond {
		t.Errorf("100 instances should probe more than 1")
	}
}

func TestRetryStormAndBudget(t *testing.T) {
	rows := RunAll(RetryComparison())
	oneTry, noBudget, budget, storm, around := rows[0], rows[1], rows[2], rows[3], rows[4]
	if storm.AttemptsPerRequest < 1.5 || storm.DepCallsPerSecond < 2*1000 {
		t.Errorf("retries without breaker or budget should amplify load: %+v", storm)
	}
	if budget.RetriesDenied == 0 {
		t.Error("the budget denied nothing")
	}
	if noBudget.DepCallsPerSecond > 2*oneTry.DepCallsPerSecond {
		t.Errorf("with the breaker around each attempt, retries add little load: %v vs %v", noBudget.DepCallsPerSecond, oneTry.DepCallsPerSecond)
	}
	if around.DetectS <= noBudget.DetectS || around.DepCallsPerSecond < 3*noBudget.DepCallsPerSecond {
		t.Errorf("breaker around the retry loop should open later and let more load through: %+v", around)
	}
}

func TestLongerOpenDurationsTradeLoadForRecovery(t *testing.T) {
	var rows []Result
	for _, c := range OpenDurationComparison() {
		rows = append(rows, RunAveraged(c, OpenDurationSeeds[:3]))
	}
	for i := 1; i < len(rows); i++ {
		if rows[i].DepCallsPerSecond >= rows[i-1].DepCallsPerSecond {
			t.Errorf("%s should send fewer probes than %s", rows[i].Name, rows[i-1].Name)
		}
		if rows[i].RecoverS <= rows[i-1].RecoverS {
			t.Errorf("%s should recover later than %s", rows[i].Name, rows[i-1].Name)
		}
	}
}

func TestTableFormats(t *testing.T) {
	rows := []Result{{Name: "x", DetectS: -1, RecoverS: 1.5}}
	if s := Table(rows, false); !strings.Contains(s, "1.50s") || !strings.Contains(s, " - ") {
		t.Fatal(s)
	}
	if s := Table(rows, true); !strings.Contains(s, "tries/req") {
		t.Fatal(s)
	}
	if SumMetricWhere("a_total{x=\"1\"} 2\na_total{x=\"2\"} 3\nab 9\n", "a_total", `x="2"`) != 3 {
		t.Fatal("SumMetricWhere")
	}
}
