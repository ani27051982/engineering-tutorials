// Unit tests for the virtual-clock simulation: determinism, accounting
// invariants and the qualitative results the lesson relies on, on a short
// run so the suite stays fast.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"strings"
	"testing"
	"time"
)

func short(scheme, hot string) Config {
	c := Base()
	c.Duration = 6 * time.Second
	c.Keys = 10000
	c.Scheme, c.HotKey, c.Name = scheme, hot, scheme+hot
	c.Events = []Event{{At: 2 * time.Second, Op: "add", Node: "f"}, {At: 4 * time.Second, Op: "crash", Node: "c"}}
	return c
}

func TestRunIsDeterministic(t *testing.T) {
	a, b := Run(short("bounded", "")), Run(short("bounded", ""))
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
}

func TestWorkloadIsTheSameForEveryScheme(t *testing.T) {
	var n int
	for i, s := range []string{"ring", "bounded", "rendezvous", "jump"} {
		r := Run(short(s, ""))
		if r.Succeeded+r.Failed != r.Requests {
			t.Fatalf("%s: %d + %d != %d", s, r.Succeeded, r.Failed, r.Requests)
		}
		if i == 0 {
			n = r.Requests
		} else if r.Requests != n {
			t.Fatalf("%s saw %d requests, ring saw %d", s, r.Requests, n)
		}
		if len(r.PerSecondP99Ms) != 6 || len(r.PerSecondMisses) != 6 {
			t.Fatalf("%s: timeline %d/%d seconds", s, len(r.PerSecondP99Ms), len(r.PerSecondMisses))
		}
	}
}

func TestSchemesBehaveAsTheLessonSays(t *testing.T) {
	ring, bounded, jump := Run(short("ring", "")), Run(short("bounded", "")), Run(short("jump", ""))
	// Adding a 6th node moves about 1/6 of the keys under every scheme.
	for _, r := range []Result{ring, jump} {
		if r.KeysMovedOnAdd < 1300 || r.KeysMovedOnAdd > 2100 {
			t.Fatalf("%s moved %d of 10000 keys on add", r.Name, r.KeysMovedOnAdd)
		}
	}
	// Removing a middle node renumbers jump's buckets: far more moves.
	if jump.KeysMovedOnCrash < 3*ring.KeysMovedOnCrash {
		t.Fatalf("jump moved %d on crash, ring %d", jump.KeysMovedOnCrash, ring.KeysMovedOnCrash)
	}
	// Bounded load evens the load and cuts the tail, at the price of
	// displaced requests and more cache misses.
	if bounded.MaxOverMean >= ring.MaxOverMean || bounded.P99Ms >= ring.P99Ms {
		t.Fatalf("bounded %v/%v vs ring %v/%v", bounded.MaxOverMean, bounded.P99Ms, ring.MaxOverMean, ring.P99Ms)
	}
	if bounded.Displaced == 0 || bounded.CacheMisses <= ring.CacheMisses {
		t.Fatalf("bounded displaced %d, misses %d vs %d", bounded.Displaced, bounded.CacheMisses, ring.CacheMisses)
	}
}

func TestHotKeyMitigationsCostWhatTheySay(t *testing.T) {
	cfg := func(hot string) Config {
		c := short("ring", hot)
		c.Events, c.WriteFraction = nil, 0.05
		return c
	}
	none, salt, reps := Run(cfg("")), Run(cfg("salting")), Run(cfg("replicas"))
	if none.WorkPerRequest != 1 {
		t.Fatalf("no mitigation: %v work per request", none.WorkPerRequest)
	}
	// Read replicas: every write goes to 3 copies, so 1 + 0.05 x 2.
	if reps.WorkPerRequest < 1.09 || reps.WorkPerRequest > 1.11 {
		t.Fatalf("replicas: %v", reps.WorkPerRequest)
	}
	// Salting writes 8 copies, but only for the few hot keys.
	if salt.HotKeysSalted == 0 || salt.HotKeysSalted > 30 || salt.WorkPerRequest <= 1 {
		t.Fatalf("salting: %d keys, %v work", salt.HotKeysSalted, salt.WorkPerRequest)
	}
	for _, r := range []Result{salt, reps} {
		if r.MaxOverMean >= none.MaxOverMean {
			t.Fatalf("%s max/mean %v not below %v", r.Name, r.MaxOverMean, none.MaxOverMean)
		}
	}
}

func TestDetectHotKeysFindsTheZipfHead(t *testing.T) {
	c := short("ring", "")
	d := DetectHotKeys(c, 64, 3)
	top := d["top"].([]map[string]any)
	if len(top) != 3 || top[0]["key"] != KeyName(0) || top[1]["key"] != KeyName(1) {
		t.Fatalf("%v", top)
	}
}

func TestTableAndDescribe(t *testing.T) {
	rs := []Result{Run(short("rendezvous", ""))}
	if s := Table(rs, false); !strings.Contains(s, "rendezvous") || !strings.Contains(s, "moved:add") {
		t.Fatal(s)
	}
	if s := Table(rs, true); !strings.Contains(s, "work/req") {
		t.Fatal(s)
	}
	d := Describe(short("ring", ""))
	if d["rate_per_s"] != 5500.0 || len(d["events"].([]map[string]any)) != 2 {
		t.Fatalf("%v", d)
	}
}

func TestSumMetric(t *testing.T) {
	text := "# HELP x X.\nx_total{a=\"1\"} 2\nx_total{a=\"2\"} 3\nx_total_other 9\nx 1\n"
	if SumMetric(text, "x_total") != 5 || SumMetric(text, `x_total{a="2"}`) != 3 || SumMetric(text, "x") != 1 {
		t.Fatal("SumMetric")
	}
}

// Every request goes to one cold node that cannot keep up. A request that
// gives up in the queue has fetched nothing, so there cannot be more misses
// than requests served. Rejected requests used to fill the cache for free.
func TestARejectedRequestDoesNotFillTheCache(t *testing.T) {
	c := short("ring", "")
	c.Nodes, c.Duration, c.MissPenalty = []string{"c"}, 2*time.Second, 100*time.Millisecond
	c.Events = []Event{{Op: "add", Node: "f"}, {Op: "crash", Node: "c"}}
	r := Run(c)
	if r.Failed < r.Requests/2 || r.CacheMisses > r.Succeeded {
		t.Fatalf("%d requests, %d failed: %d misses for %d served", r.Requests, r.Failed, r.CacheMisses, r.Succeeded)
	}
}

// Under bounded load a write has to delete the copies that displaced reads
// left on other nodes, as replicas and salted copies have to be written.
func TestBoundedLoadPaysForItsCopies(t *testing.T) {
	reads := short("bounded", "")
	reads.Events = nil
	mixed := reads
	mixed.WriteFraction = 0.05
	a, b := Run(reads), Run(mixed)
	if a.WorkPerRequest != 1 || b.WorkPerRequest <= 1.01 || b.CacheMisses <= a.CacheMisses {
		t.Fatalf("reads only: %v work, %d misses; with writes: %v work, %d misses",
			a.WorkPerRequest, a.CacheMisses, b.WorkPerRequest, b.CacheMisses)
	}
}

// Past a crash jump hash is overloaded. The timeout has to turn that into
// errors, not into a queue that grows to the end of the run.
func TestTheTimeoutBoundsTheQueue(t *testing.T) {
	r := Run(short("jump", ""))
	limit := float64(Base().Timeout / time.Millisecond)
	if r.ErrorRatePct < 1 || r.P99Ms > 1.2*limit {
		t.Fatalf("errors %v%%, p99 %v ms with a timeout of %v ms", r.ErrorRatePct, r.P99Ms, limit)
	}
}
