// Tests of both halves of the load test.
//
// Author: Animesh Kumar Dubey

package main

import (
	"strings"
	"testing"

	"tutorials/system-design/scalability/cell-based-architecture/internal/clitest"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
)

func TestSimulationHalf(t *testing.T) {
	out := clitest.Run(t, main, "-sim-only")
	for _, want := range []string{"== Load: one day ==", "== Load: customers hit by each incident ==", "ok: day", "load test took"} {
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
	if text, bad := report(sim.HTTPResult{Took: 1}); bad != 1 || !strings.Contains(text, "FAIL") {
		t.Errorf("%d %s", bad, text)
	}
	t.Setenv("TMPDIR", "/nowhere")
	if _, bad := real(); bad != 1 {
		t.Error("no folder for the map, and no failure")
	}
}
