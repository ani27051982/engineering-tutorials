// Tests for the demo prints every example.
//
// Author: Animesh Kumar Dubey

package main

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/permission-service/internal/clitest"
)

func TestDemoShowsEveryExample(t *testing.T) {
	out := clitest.Run(t, main)
	for _, want := range []string{"== 1. One check, step by step ==", "== 2a.", "== 2b.", "== 3.", "== 4.", "== 5.", "== 6.", "== 7.", "== 8.",
		"group:eng#member: group index, member of group:backend#member", "**let in**", "ok: outage"} {
		if !strings.Contains(out, want) {
			t.Errorf("no %q in the output", want)
		}
	}
	if strings.Contains(out, "FAIL") || strings.Contains(out, "Load:") {
		t.Errorf("%s", out)
	}
}
