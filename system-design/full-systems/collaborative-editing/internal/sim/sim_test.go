// Unit tests for the simulation package: the short real HTTP run converges
// and its counters add up, and traces are deterministic. The full
// simulations are checked against golden files by the regression tests.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"testing"
)

func TestShortHTTPRunConverges(t *testing.T) {
	res, err := RunHTTP(4, 20)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}

func TestTracesAreDeterministic(t *testing.T) {
	cfg := CompareConfigs()[1]
	a, la := GenerateTrace(cfg)
	b, lb := GenerateTrace(cfg)
	if !reflect.DeepEqual(a, b) || !reflect.DeepEqual(la, lb) || len(a) != cfg.Clients*cfg.PerClient {
		t.Fatal("trace changed between two runs with the same seed")
	}
}

// smallViral is the viral document in a size that runs in a moment.
func smallViral(editors int) ViralWorkload {
	w := DefaultViralWorkload()
	w.Editors, w.DurationS = editors, 6
	return w
}

// After a crash a client sends its operation again once. A second copy would
// show up as a deduplicated resend of an operation the old owner never had.
func TestCrashMakesEachClientResendOnce(t *testing.T) {
	r, err := RunViral(smallViral(200), ViralConfig{Batch: true, Relay: true, CursorHz: 5, CrashAtS: 2.03})
	if err != nil {
		t.Fatal(err)
	}
	// Only what was logged in the last few milliseconds before the crash can
	// be a duplicate.
	if r.DupResends > 2 || r.LostAckedOps != 0 || r.OpsAcked != r.OpsSent || !r.LogConsistent {
		t.Fatalf("%+v", r)
	}
}

// Work that an overloaded owner does after the run must not count for it.
func TestRatesCountOnlyTheRun(t *testing.T) {
	w := smallViral(200)
	r, err := RunViral(w, ViralConfig{}) // every operation to everyone
	if err != nil {
		t.Fatal(err)
	}
	if r.OwnerCPUPct > 100 || r.AckedInTime >= r.OpsAcked || r.AckedPerS != round2(float64(r.AckedInTime)/w.DurationS) {
		t.Fatalf("%+v", r)
	}
	// One core cannot send more than 1 s / (2 us per message) messages a second.
	if most := 1e6 / w.MsgUs; r.FanoutPerS > most {
		t.Fatalf("%.0f messages/s, one core sends at most %.0f", r.FanoutPerS, most)
	}
}
