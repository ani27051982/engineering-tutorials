// Unit tests for the simulation package: the short real HTTP run converges
// and its counters add up, and traces are deterministic. The full
// simulations are checked against golden files by the regression tests.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"testing"
)

func TestShortHTTPRunConverges(t *testing.T) {
	res, err := RunHTTP(4, 20)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}

func TestTracesAreDeterministic(t *testing.T) {
	cfg := CompareConfigs()[1]
	a, la := GenerateTrace(cfg)
	b, lb := GenerateTrace(cfg)
	if !reflect.DeepEqual(a, b) || !reflect.DeepEqual(la, lb) || len(a) != cfg.Clients*cfg.PerClient {
		t.Fatal("trace changed between two runs with the same seed")
	}
}
