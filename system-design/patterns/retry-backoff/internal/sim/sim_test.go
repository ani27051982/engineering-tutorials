// Tests for the simulations: deterministic, and showing what they claim.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"testing"
)

func TestOutageIsDeterministic(t *testing.T) {
	a := RunOutage(OutagePolicies()[3])
	b := RunOutage(OutagePolicies()[3])
	if !reflect.DeepEqual(a, b) {
		t.Fatal("two runs differ")
	}
}

func TestOutageShowsTheStormAndTheBudgetFixingIt(t *testing.T) {
	rs := RunOutages(OutagePolicies())
	byName := map[string]OutageResult{}
	for _, r := range rs {
		byName[r.Name] = r
	}
	none, imm := byName["no retries"], byName["immediate retries"]
	noJit, full, budget := byName["exponential, no jitter"], byName["full jitter"], byName["full jitter + 10% budget"]
	if none.PeakLoadX > 1.2 || imm.PeakLoadX < 5.5 {
		t.Fatalf("peaks: none %.2f immediate %.2f", none.PeakLoadX, imm.PeakLoadX)
	}
	if budget.PeakLoadX > 1.6 || budget.AttemptsPerRequest > 1.1 {
		t.Fatalf("budget: peak %.2f, %.3f attempts per request", budget.PeakLoadX, budget.AttemptsPerRequest)
	}
	if !(noJit.RecoveryS > full.RecoveryS && full.RecoveryS > budget.RecoveryS) {
		t.Fatalf("recovery: no jitter %v, full jitter %v, budget %v", noJit.RecoveryS, full.RecoveryS, budget.RecoveryS)
	}
	if budget.SuccessPct < imm.SuccessPct || budget.SuccessPct < full.SuccessPct {
		t.Fatal("the budget should succeed at least as often as the retry storms")
	}
	for _, r := range rs {
		if r.Requests < 35000 || r.Requests > 37000 {
			t.Fatalf("%s: %d requests", r.Name, r.Requests)
		}
	}
}

func TestMetastableFailureWithoutBudget(t *testing.T) {
	rs := RunOutages(MetastablePolicies())
	if rs[0].Recovered || rs[0].SuccessPct > 50 {
		t.Fatalf("8 attempts without budget should never recover: %+v", rs[0])
	}
	if !rs[1].Recovered || rs[1].SuccessPct < 80 {
		t.Fatalf("with the budget it should: %+v", rs[1])
	}
}

func TestHerdWithoutJitterStaysInLockStep(t *testing.T) {
	rs := RunHerds(HerdConfigs())
	noJitter := rs[0]
	if noJitter.PeakSlot != 1000 || noJitter.GaveUp < 500 {
		t.Fatalf("%+v", noJitter)
	}
	for _, r := range rs[1:] {
		if r.Succeeded != 1000 || r.PeakSlotX > noJitter.PeakSlotX/3 || r.Attempts > noJitter.Attempts/2 {
			t.Fatalf("%s: %+v", r.Name, r)
		}
	}
}

func TestParseMetrics(t *testing.T) {
	m := ParseMetrics("# HELP x\nx_total{a=\"1\"} 2\nx_total{a=\"2\"} 3\ny 1\n")
	if m.Sum("x_total", "") != 5 || m.Sum("x_total", `a="2"`) != 3 || m.Sum("y", "") != 1 {
		t.Fatal(m)
	}
}
