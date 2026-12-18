package main

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/job-scheduler/internal/clitest"
)

func TestLoadTestSimulationsOnly(t *testing.T) {
	out := clitest.Run(t, main, "-sim-only")
	for _, want := range []string{
		"== 1. one simulated day (virtual clock, deterministic) ==",
		"peak ",
		"== 2. due index: 100,000 jobs, 10 minutes of 1 s ticks ==",
		"load test took ",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
	if strings.Contains(out, "FAIL") || strings.Contains(out, "== 3.") {
		t.Errorf("output:\n%s", out)
	}
}

func TestLoadTestHTTPOnlyRepeated(t *testing.T) {
	out := clitest.Run(t, main, "-http-only", "-repeat", "2", "-jobs", "40")
	for _, want := range []string{
		"== 3. real HTTP run 1 of 2 (loopback, random port) ==",
		"== 3. real HTTP run 2 of 2 (loopback, random port) ==",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
	if strings.Contains(out, "FAIL") || strings.Contains(out, "== 1.") {
		t.Errorf("output:\n%s", out)
	}
}
