package main

import (
	"strings"
	"testing"

	"tutorials/system-design/distributed-cache/internal/clitest"
)

// TestLoadTest runs the simulation (with the timeline) and a short real
// HTTP run, and checks the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "2", "-requests", "100", "-timeline")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"DB queries per second: [",
		"== 2. real HTTP run: 2 clients, 100 cache-aside reads",
		"100 requests in ",
		"OK: no errors, the nodes' metrics add up and every key is on both owners at the same version",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
