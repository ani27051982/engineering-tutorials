package main

import (
	"strings"
	"testing"

	"tutorials/system-design/patterns/retry-backoff/internal/clitest"
)

// TestLoadTest runs the simulations and a short real HTTP run, and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "200")
	for _, want := range []string{
		"== 1a. outage simulation",
		"== 1b. the same outage with 8 attempts",
		"== 1c. thundering herd",
		"== 2. real HTTP run: 4 clients, 200 requests",
		"OK: no errors, and the client's and the server's metrics agree on every attempt and retry",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
