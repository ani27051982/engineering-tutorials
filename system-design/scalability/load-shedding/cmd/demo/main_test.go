package main

import (
	"path/filepath"
	"regexp"
	"testing"

	"tutorials/system-design/scalability/load-shedding/internal/clitest"
)

// logTime is the one part of the demo's output that depends on the real
// clock: the timestamp of the JSON log line it prints.
var logTime = regexp.MustCompile(`"time":"[^"]*"`)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden, with the log line's timestamp masked.
func TestDemo(t *testing.T) {
	got := logTime.ReplaceAllString(clitest.Run(t, main), `"time":"T"`)
	clitest.Golden(t, got, filepath.Join("testdata", "demo.golden"))
}
