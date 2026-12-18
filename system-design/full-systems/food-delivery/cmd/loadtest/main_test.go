package main

import (
	"strings"
	"testing"

	"tutorials/system-design/full-systems/food-delivery/internal/clitest"
)

func TestLoadTestSimulationsOnly(t *testing.T) {
	out := clitest.Run(t, main, "-sim-only")
	for _, want := range []string{
		"== 1. deterministic simulations",
		"dinner rush, one city",
		"per-API latency: ",
		"overload: one node",
		"rider location ingestion",
		"city launch: ",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
	if strings.Contains(out, "== 2. real HTTP run") {
		t.Error("-sim-only still ran the HTTP run")
	}
}

func TestLoadTestHTTPOnlyRepeated(t *testing.T) {
	out := clitest.Run(t, main, "-http-only", "-clients", "4", "-orders", "60", "-repeat", "2")
	if strings.Contains(out, "== 1. deterministic simulations") {
		t.Error("-http-only still ran the simulations")
	}
	for _, want := range []string{
		"== 2. real HTTP run 1/2: 4 clients, 60 orders in 3 cities",
		"== 2. real HTTP run 2/2: 4 clients, 60 orders in 3 cities",
		"orders created ",
		"OK: no order stuck, no double charge, money balances, no coupon overuse, nothing oversold, client counts equal /metrics",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}
