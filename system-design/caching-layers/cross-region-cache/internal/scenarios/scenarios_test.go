// Unit tests for the worked examples: what each one is supposed to show.
// The exact traces are compared by the regression tests.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"errors"
	"testing"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

func TestStaleRefillLastsATTLWithoutAStreamDelete(t *testing.T) {
	runs := StaleRefill()["runs"].([]Trace)
	if runs[0].StaleUntilMs < 60000 || runs[1].StaleUntilMs > 2200 || runs[2].StaleUntilMs > 2200 {
		t.Fatalf("stale until %v, %v and %v ms", runs[0].StaleUntilMs, runs[1].StaleUntilMs, runs[2].StaleUntilMs)
	}
}

func TestOnlyRowFirstOrAVersionedDeleteAvoidsTheStuckValue(t *testing.T) {
	want := []bool{true, true, false, false}
	for i, r := range InvalidationOrder()["runs"].([]Trace) {
		if stuck := r.StaleUntilMs > 60000; stuck != want[i] {
			t.Errorf("%s: stale until %v ms", r.Name, r.StaleUntilMs)
		}
	}
}

func TestTwoWritersBreakTheUnsafeMarkerOnly(t *testing.T) {
	two := RemoteMarker()["two_writers"].([]Trace)
	if two[0].StaleUntilMs == 0 || two[1].StaleUntilMs != 0 {
		t.Fatalf("unsafe stale until %v ms, safe %v ms", two[0].StaleUntilMs, two[1].StaleUntilMs)
	}
}

func TestTokenStepsAreNeverStale(t *testing.T) {
	stale := 0
	for _, s := range FreshnessToken()["steps"].([]Step) {
		if s.Stale {
			stale++
			if s.Action != "Asha, with markers only, reads item-0" {
				t.Errorf("stale: %+v", s)
			}
		}
	}
	if stale != 1 {
		t.Errorf("%d stale steps", stale)
	}
}

func TestLongerHoldOffsAreSaferAndCostMore(t *testing.T) {
	sweep := ColdRegionWarmup()["sweep"].([]map[string]any)
	for i := 1; i < len(sweep)-1; i++ {
		if sweep[i]["wrong_entries"].(int) >= sweep[i-1]["wrong_entries"].(int) || sweep[i]["refused_good"].(int) <= sweep[i-1]["refused_good"].(int) {
			t.Errorf("%v against %v", sweep[i], sweep[i-1])
		}
	}
	if last := sweep[len(sweep)-1]; last["wrong_entries"] != 0 || last["refused_good"] != 0 {
		t.Errorf("versions: %v", last)
	}
}

func TestCapacityRows(t *testing.T) {
	rows := Capacity()["rows"].([]map[string]any)
	if a, b := rows[0]["plan"].(cr.Plan), rows[2]["plan"].(cr.Plan); len(rows) != 3 || a.Streams != 1 || b.Streams <= a.Streams {
		t.Fatalf("%+v and %+v", a, b)
	}
}

func TestMustPanicsOnAnError(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Fatal("no panic")
		}
	}()
	must(0, errors.New("broken"))
}
