package main

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/collaborative-editing/internal/clitest"
)

func TestLoadTest(t *testing.T) {
	out := clitest.Run(t, main, "-clients", "3", "-ops", "20")
	for _, want := range []string{
		"== 1a. the viral document",
		"== 1b. partitioning ",
		"== 1c. OT vs the RGA CRDT",
		"this machine: one Transform",
		"== 2. real HTTP run: 3 clients, 20 edits each",
		"OK: no failed request, every OT client and every CRDT replica converged",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

func TestLoadTestHTTPOnly(t *testing.T) {
	out := clitest.Run(t, main, "-http-only", "-clients", "2", "-ops", "10")
	if strings.Contains(out, "== 1a.") || !strings.Contains(out, "OK: no failed request") {
		t.Errorf("output:\n%s", out)
	}
}
