// Unit tests for the simulation building blocks (the full scenarios are
// checked against golden files by the regression tests).
//
// Author: Animesh Kumar Dubey

package sim

import (
	"reflect"
	"testing"
	"time"
)

func TestGenerateIsDeterministicOrderedAndNearTheRate(t *testing.T) {
	w := Workload{Tenants: []Tenant{{Name: "a", Rate: 500, Users: 3}}, Duration: 2 * time.Second, Nodes: 4, Seed: 9}
	a, b := Generate(w), Generate(w)
	if !reflect.DeepEqual(a, b) {
		t.Fatal("same seed, different traffic")
	}
	if len(a) < 900 || len(a) > 1100 {
		t.Fatalf("%d requests for 500/s over 2 s", len(a))
	}
	for i := 1; i < len(a); i++ {
		if a[i].At < a[i-1].At {
			t.Fatal("not in time order")
		}
	}
}

func TestStickyTrafficConcentratesOnOneNode(t *testing.T) {
	w := Workload{Tenants: []Tenant{{Name: "a", Rate: 1000, Users: 1}}, Duration: time.Second, Nodes: 4, Sticky: 0.5, Seed: 1}
	perNode := make([]int, 4)
	for _, r := range Generate(w) {
		perNode[r.Node]++
	}
	if perNode[0] < 2*perNode[1] {
		t.Fatalf("node 0 got %v", perNode)
	}
}

func TestMaxInSpan(t *testing.T) {
	ms := func(v ...int) []time.Duration {
		out := make([]time.Duration, len(v))
		for i, x := range v {
			out[i] = time.Duration(x) * time.Millisecond
		}
		return out
	}
	if got := maxInSpan(ms(0, 100, 900, 999, 1000, 1001, 1950), time.Second); got != 5 {
		t.Fatalf("got %d", got) // 100..1001 holds 5 entries within one second
	}
}

// A small end-to-end run: the central GCRA is exact against its reference
// and pays one store call per request.
func TestRunCentralGCRAIsExact(t *testing.T) {
	tenants := StandardTenants()[:3]
	reqs := Generate(Workload{Tenants: tenants, Duration: 3 * time.Second, Nodes: 4, Seed: 3})
	o := Run(centralGCRA(false, false), tenants, 4, reqs, 3*time.Second, 1)
	if o.AccuracyPct != 100 || o.StoreOps != int64(len(reqs)) || o.P50us < 250 {
		t.Fatalf("%+v", o)
	}
}
