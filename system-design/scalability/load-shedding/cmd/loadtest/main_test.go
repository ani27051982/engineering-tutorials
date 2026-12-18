package main

import (
	"strings"
	"testing"

	"tutorials/system-design/scalability/load-shedding/internal/clitest"
)

func TestLoadTestSimulationOnly(t *testing.T) {
	out := clitest.Run(t, main, "-sim-only")
	for _, want := range []string{
		"== 1. deterministic simulation",
		"bursts: 200 ms at 2x",
		"client side, against the max in-flight server",
		"autoscaling: 800 req/s",
		"load balancer: 3 nodes",
		"per shard: 4 shards",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
	if strings.Contains(out, "== 2. real HTTP run") {
		t.Error("-sim-only still ran the HTTP run")
	}
}

func TestLoadTestHTTPOnly(t *testing.T) {
	out := clitest.Run(t, main, "-http-only", "-clients", "4", "-requests", "300")
	if strings.Contains(out, "== 1. deterministic simulation") {
		t.Error("-http-only still ran the simulation")
	}
	for _, want := range []string{
		"== 2. real HTTP run: 4 clients, 300 requests",
		"OK: every attempt got a 200 or a 503 with a reason, and the client's counts equal the server's metrics",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
