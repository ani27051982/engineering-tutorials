// Tests for both halves of the load test.
//
// Author: Animesh Kumar Dubey

package main

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/permission-service/internal/clitest"
	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

func TestSimulationHalf(t *testing.T) {
	out := clitest.Run(t, main, "-sim-only")
	for _, want := range []string{"== Load: speed ==", "== Load: right and wrong ==", "| cache + index |", "load test took"} {
		if !strings.Contains(out, want) {
			t.Errorf("no %q in\n%s", want, out)
		}
	}
	if strings.Contains(out, "FAIL") || strings.Contains(out, "Real HTTP") {
		t.Error(out)
	}
}

func TestHTTPHalf(t *testing.T) {
	out := clitest.Run(t, main, "-http-only")
	if !strings.Contains(out, "== Real HTTP run 1 of 1 ==") || !strings.Contains(out, "PASS") || strings.Contains(out, "== Load") {
		t.Error(out)
	}
}

func TestFailuresAreCounted(t *testing.T) {
	failed := 0
	report(sim.HTTPResult{Failovers: true, Took: 1}, &failed)
	report(sim.HTTPResult{Wrong: 1, Failovers: true, Took: 1}, &failed)
	if failed != 1 {
		t.Errorf("%d", failed)
	}
}
