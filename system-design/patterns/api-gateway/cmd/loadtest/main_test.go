package main

import (
	"strings"
	"testing"

	"tutorials/system-design/patterns/api-gateway/internal/clitest"
)

// TestLoadTest runs the simulations and the real HTTP run (default size, so
// the run lasts long enough for the route reloads it checks), and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"a) scaling the gateway",
		"b) rate-limit accuracy",
		"c) isolation",
		"== 2. real HTTP run: 4 clients, 4000 requests",
		"by route (clients / gateway_requests_total):",
		"OK: no errors, and the gateway's /metrics add up to the requests sent",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
