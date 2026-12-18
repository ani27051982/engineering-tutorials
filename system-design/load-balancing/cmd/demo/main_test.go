package main

import (
	"path/filepath"
	"testing"

	"tutorials/system-design/load-balancing/internal/clitest"
)

// TestDemo runs the demo (deterministic: seeded random source, injected
// clock, loopback only) and compares what it prints with testdata/demo.golden.
func TestDemo(t *testing.T) {
	clitest.Golden(t, clitest.Run(t, main), filepath.Join("testdata", "demo.golden"))
}
