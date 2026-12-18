package main

import (
	"strings"
	"testing"

	"tutorials/system-design/databases/replication-read-replicas/internal/clitest"
)

// TestLoadTest runs the simulations and a short real HTTP run per mode, and
// checks the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "2", "-requests", "20")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"write latency: ",
		"read scaling: ",
		"routing: ",
		"failover: ",
		"== 2. real HTTP run: 2 sessions x 20 requests per mode",
		"session violations: read-your-writes 0, monotonic 0",
		"OK: every request answered, session reads never went back in time, and the metrics add up in every mode",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
