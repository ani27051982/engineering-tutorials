package main

import (
	"strings"
	"testing"

	"tutorials/system-design/web-crawler/internal/clitest"
)

// TestLoadTest runs the simulation (with the timeline) and a small real
// HTTP crawl, and checks the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-hosts", "3", "-pages", "20", "-workers", "4", "-timeline")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"pages/s every 10 s: [",
		"== 2. real HTTP run: 3 sites x 20 pages on 127.0.0.1, 4 workers",
		"OK: every page fetched exactly once, one request in flight per host, no errors, and /metrics add up",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
