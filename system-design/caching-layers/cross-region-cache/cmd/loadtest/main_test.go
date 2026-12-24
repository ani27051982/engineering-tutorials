// Tests for the loadtest command: they run its main as a user would.
//
// Author: Animesh Kumar Dubey
package main

import (
	"os"
	"strings"
	"testing"

	"tutorials/system-design/caching-layers/cross-region-cache/internal/clitest"
)

// TestLoadTest runs the simulations and a short real HTTP run per mode, and
// checks the verdict line.
func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "4", "-requests", "200")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"| 5s | both |",
		"replication to eu-west stalls from 10s to 25s; its marker node dies at 15s",
		"| markers and stream deletes lost |",
		"eu-west is cut off from the main region from 10s to 40s",
		"== 2. real HTTP run: 4 clients, 200 requests per mode",
		"OK: every request was answered",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

func TestExitStatusWhenTheRunIsWrong(t *testing.T) {
	code := 0
	exit = func(c int) { code = c }
	defer func() { exit = os.Exit }()
	// Reads and writes can never add up to a negative number of requests.
	out := clitest.Run(t, main, "-requests", "-1")
	if code != 1 || strings.Contains(out, "OK:") {
		t.Fatalf("exit status %d:\n%s", code, out)
	}
	if err := realRun([]string{"maybe"}, 1, 1); err == nil {
		t.Error("an unknown mode ran")
	}
}
