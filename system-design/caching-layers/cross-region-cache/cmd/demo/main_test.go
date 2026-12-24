// Tests for the demo command: they run its main as a user would.
//
// Author: Animesh Kumar Dubey
package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"tutorials/system-design/caching-layers/cross-region-cache/internal/clitest"
)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden.
func TestDemo(t *testing.T) {
	clitest.Golden(t, clitest.Run(t, main), filepath.Join("testdata", "demo.golden"))
}

func TestWalkthroughNoticesAWrongAnswer(t *testing.T) {
	err := walkthrough([]step{{method: "GET", path: "/health", want: "sick"}})
	if err == nil || !strings.Contains(err.Error(), "answered 200 ok, want sick") {
		t.Errorf("%v", err)
	}
	if err := walkthrough([]step{{method: "BAD METHOD", path: "/"}}); err == nil {
		t.Error("a bad method was sent")
	}
}

func TestExitStatusWhenTheWalkthroughFails(t *testing.T) {
	code := 0
	exit = func(c int) { code = c }
	saved := defaultMode
	defaultMode = "maybe"
	defer func() { exit, defaultMode = os.Exit, saved }()
	if out := clitest.Run(t, main); code != 1 || !strings.Contains(out, "== 6. The same over HTTP") {
		t.Fatalf("exit status %d", code)
	}
}
