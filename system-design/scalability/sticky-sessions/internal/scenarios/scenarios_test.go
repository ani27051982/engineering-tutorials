// Unit tests for the worked examples: the claims the README makes about
// them, independent of the exact golden numbers.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"testing"
)

func TestCookieHMACScript(t *testing.T) {
	steps := CookieHMAC()["steps"].([]CookieStep)
	want := []string{"new", "cookie", "tampered", "tampered", "malformed", "expired", "cookie", "cookie", "tampered", "failover", "cookie", "new"}
	if len(steps) != len(want) {
		t.Fatalf("%d steps", len(steps))
	}
	for i, s := range steps {
		if s.Reason != want[i] {
			t.Errorf("step %d (%s): reason %s, want %s", i, s.Action, s.Reason, want[i])
		}
	}
	if steps[2].Node == "b1" {
		t.Error("a forged cookie picked its backend")
	}
}

func TestBoundedLoadsRespectTheCap(t *testing.T) {
	for _, r := range BoundedLoads()["rows"].([]BoundRow) {
		if r.Bound > 1 && r.MaxOverAvg > r.Bound {
			t.Errorf("c=%v: max/avg %v", r.Bound, r.MaxOverAvg)
		}
		total := 0
		for _, n := range r.Requests {
			total += n
		}
		if total != 10000 {
			t.Errorf("c=%v: %d requests", r.Bound, total)
		}
	}
}

func TestFailoverRowsAddUp(t *testing.T) {
	for _, r := range FailoverAndReplication()["rows"].([]ReplicationRow) {
		if r.IntactAfter+r.StaleAfter+r.LostAfter != r.OnCrashedNode {
			t.Errorf("%s: failover %d+%d+%d != %d", r.Mode, r.IntactAfter, r.StaleAfter, r.LostAfter, r.OnCrashedNode)
		}
		if r.IntactSwitchBack+r.StaleSwitchBack+r.LostSwitchBack != r.OnCrashedNode {
			t.Errorf("%s: switch back does not add up", r.Mode)
		}
	}
}

func TestRebalancingCookieMovesNoOne(t *testing.T) {
	for _, r := range Rebalancing()["rows"].([]RebalanceRow) {
		if r.Method == "cookie" && (r.MovedPct != 0 || r.LostNoMigration != 0) {
			t.Errorf("cookie moved %v%%", r.MovedPct)
		}
		if r.Method == "consistent-hash" && r.MovedPct > 25 {
			t.Errorf("ring moved %v%%", r.MovedPct)
		}
	}
}
