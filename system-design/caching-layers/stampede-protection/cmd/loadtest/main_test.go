package main

import (
	"strings"
	"testing"

	"tutorials/system-design/caching-layers/stampede-protection/internal/clitest"
)

// TestLoadTest runs the simulations and a short real HTTP run per mode, and
// checks the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "200")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"across the fleet (first expiry wave, 14 s)",
		"full cache flush at 3 s",
		"== 2. real HTTP run: 4 clients, 200 requests per mode",
		"OK: every request got a 200 and the metrics add up in every mode",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
