package main

import (
	"strings"
	"testing"

	"tutorials/system-design/load-balancing/internal/clitest"
)

// TestLoadTest runs both halves with a short real HTTP run and checks the
// simulation tables and the final verdict.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "200")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"retries (round robin)",
		"== 2. real HTTP run: 4 clients, 200 requests",
		"200 requests in ",
		"OK: no errors and the proxy's metrics add up to the requests sent",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
