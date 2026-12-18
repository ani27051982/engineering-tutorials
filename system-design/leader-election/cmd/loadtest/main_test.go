package main

import (
	"strings"
	"testing"

	"tutorials/system-design/leader-election/internal/clitest"
)

// TestLoadTest runs the simulation and a short real HTTP run, and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "200")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"== 2. real HTTP run: 3 nodes ticking every 1 ms, 4 clients, 200 writes",
		"200 writes in ",
		"OK: every write acknowledged once, readable, identical on all nodes, and counted by /metrics",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
