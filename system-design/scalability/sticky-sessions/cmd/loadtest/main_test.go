package main

import (
	"strings"
	"testing"

	"tutorials/system-design/scalability/sticky-sessions/internal/clitest"
)

// TestLoadTestHTTPOnly runs a short real HTTP run with session hashing
// (the simulation is covered by the golden-file regression test).
func TestLoadTestHTTPOnly(t *testing.T) {
	out := clitest.Run(t, main, "-http-only", "-method", "session-hash", "-clients", "4", "-users", "40", "-requests", "300")
	if strings.Contains(out, "== 1. deterministic simulation") {
		t.Errorf("-http-only still ran the simulation:\n%s", out)
	}
	for _, want := range []string{
		"== 2. real HTTP run: method session-hash, 4 clients, 40 users, 300 requests",
		"load spread: CV ",
		"OK: every request got a 200, every user kept one state owner and read its own writes, and the metrics add up",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

// TestLoadTestWithSimulation runs both halves.
func TestLoadTestWithSimulation(t *testing.T) {
	if testing.Short() {
		t.Skip("the simulation takes several seconds")
	}
	out := clitest.Run(t, main, "-clients", "2", "-users", "20", "-requests", "100")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"p50/p95/p99 per backend over the whole run",
		"session state across the crash and the new node",
		"OK: every request got a 200",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
