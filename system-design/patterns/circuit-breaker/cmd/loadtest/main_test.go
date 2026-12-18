package main

import (
	"strings"
	"testing"

	"tutorials/system-design/patterns/circuit-breaker/internal/clitest"
)

// TestLoadTest runs the simulation and a short real HTTP run, and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "400")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"retries (10 instances, count windows)",
		"open duration (10 instances, count windows, 90 s outage, mean of 8 seeds)",
		"== 2. real HTTP run: 4 clients, 400 requests",
		"answered from:",
		"OK: every request got a 200 and the metrics add up",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
