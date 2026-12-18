package main

import (
	"strings"
	"testing"

	"tutorials/system-design/messaging/back-pressure/internal/clitest"
)

// TestLoadTest runs the simulations and a short real HTTP run, and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-events", "400")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"consistency, derived from the same runs",
		"writer concurrency limit (block entry)",
		"four tenants share the pipeline",
		"== 2. real HTTP run: 4 clients, 400 events",
		"OK: every event was written exactly once and the metrics add up",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
