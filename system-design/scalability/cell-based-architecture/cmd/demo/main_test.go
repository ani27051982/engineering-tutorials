// Test of the demo: it prints every example and finds nothing wrong.
//
// Author: Animesh Kumar Dubey

package main

import (
	"strings"
	"testing"

	"tutorials/system-design/scalability/cell-based-architecture/internal/clitest"
)

func TestDemoShowsEveryExample(t *testing.T) {
	out := clitest.Run(t, main)
	for _, want := range []string{"== 1. One request", "== 2. The blast radius", "== 3a.", "== 3b.", "== 3c.", "== 4a.", "== 4b.", "== 4c.", "== 5.", "== 6a.", "== 6b.", "== 7.",
		"== Capacity plan", "| four steps |", "ok: mover_crash"} {
		if !strings.Contains(out, want) {
			t.Errorf("no %q in the output", want)
		}
	}
	if strings.Contains(out, "FAIL") || strings.Contains(out, "Load:") {
		t.Errorf("%s", out)
	}
}
