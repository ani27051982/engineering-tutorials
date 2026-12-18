package main

import (
	"strings"
	"testing"

	"tutorials/system-design/rate-limiting/internal/clitest"
)

// TestLoadTest runs the simulation and a short real HTTP run, and checks
// the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "2", "-per-client", "20")
	for _, want := range []string{
		"(simulation took ",
		"== Real HTTP run (machine dependent): 2 clients x 20 requests",
		"OK: no errors, 200 + 429 = 40 sent, /metrics counted 40 decisions",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
