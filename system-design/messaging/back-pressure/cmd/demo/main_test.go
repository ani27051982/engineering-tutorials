package main

import (
	"path/filepath"
	"regexp"
	"testing"

	"tutorials/system-design/messaging/back-pressure/internal/clitest"
)

// clockFields are the parts of the demo's JSON log line that depend on the
// real clock.
var clockFields = regexp.MustCompile(`"(time|duration_ms)":("[^"]*"|[0-9.]+)`)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden, with the log line's time and duration masked.
func TestDemo(t *testing.T) {
	got := clockFields.ReplaceAllString(clitest.Run(t, main), `"$1":"N"`)
	clitest.Golden(t, got, filepath.Join("testdata", "demo.golden"))
}
