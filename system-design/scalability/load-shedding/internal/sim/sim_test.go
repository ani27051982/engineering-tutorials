// Unit tests for the discrete-event simulation: it must be deterministic
// (same seed, same numbers) and show the behaviour the lesson describes on
// short runs.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"math"
	"reflect"
	"testing"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

func short(strategy string, load float64, client ClientConfig) Config {
	return Config{
		Name: "short", Strategy: strategy, Seed: 42,
		Phases: []Phase{{0, load * NodeCapacity}}, Tenants: EqualTenants, Client: client,
		Nodes:         []NodeConfig{Node("A", strategy)},
		ArrivalsUntil: 6 * time.Second, MeasureFrom: 3 * time.Second, MeasureTo: 6 * time.Second, End: 8 * time.Second,
	}
}

func TestMixMeanCostGivesOneThousandPerSecond(t *testing.T) {
	if m := MeanCost(Mix); math.Abs(m-1.6) > 1e-9 {
		t.Fatalf("mean cost %v, want 1.6", m)
	}
	c := short(ls.StrategyInflight, 1, NaiveClient)
	if cap := c.Capacity(); math.Abs(cap-NodeCapacity) > 1e-6 {
		t.Fatalf("capacity %v, want %v", cap, NodeCapacity)
	}
}

func TestRunIsDeterministic(t *testing.T) {
	cfg := short(ls.StrategyFull, 2, SmartClient)
	a, b := Run(cfg), Run(cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs with seed 42 differ:\n%+v\n%+v", a, b)
	}
	cfg.Seed = 43
	if c := Run(cfg); reflect.DeepEqual(a, c) {
		t.Fatal("another seed should give other numbers")
	}
}

func TestNoSheddingCollapsesAndPriorityProtectsCheckout(t *testing.T) {
	none := Run(short(ls.StrategyNone, 2, NaiveClient))
	if none.GoodputRPS > 0.2*NodeCapacity {
		t.Fatalf("no shedding at 2x: goodput %v, want collapse", none.GoodputRPS)
	}
	if none.WastedWorkPct < 50 {
		t.Fatalf("no shedding at 2x: wasted %v%%, want most work wasted", none.WastedWorkPct)
	}
	full := Run(short(ls.StrategyFull, 2, NaiveClient))
	if full.GoodputRPS < 0.9*NodeCapacity {
		t.Fatalf("full at 2x: goodput %v", full.GoodputRPS)
	}
	if full.CriticalSuccessPct < 99 {
		t.Fatalf("full at 2x: critical %v%%", full.CriticalSuccessPct)
	}
	if full.P99Ms > 200 {
		t.Fatalf("full at 2x: p99 %v ms", full.P99Ms)
	}
}

func TestClientsCutAttemptsAtFiveTimesLoad(t *testing.T) {
	naive := Run(short(ls.StrategyInflight, 5, NaiveClient))
	smart := Run(short(ls.StrategyInflight, 5, SmartClient))
	if smart.AttemptRPS > naive.AttemptRPS/3 {
		t.Fatalf("attempts: naive %v smart %v, want a big cut", naive.AttemptRPS, smart.AttemptRPS)
	}
	if math.Abs(smart.GoodputRPS-naive.GoodputRPS) > 0.2*NodeCapacity {
		t.Fatalf("goodput should stay about the same: %v vs %v", naive.GoodputRPS, smart.GoodputRPS)
	}
}

func TestPerShardLimitsProtectColdShards(t *testing.T) {
	cfgs := PartitionComparison()
	for i := range cfgs {
		cfgs[i].Duration = 6 * time.Second
	}
	rs := RunPartitions(cfgs)
	if len(rs) != 2 {
		t.Fatalf("want 2 results, got %d", len(rs))
	}
	global, per := rs[0], rs[1]
	if global.PerShard || !per.PerShard {
		t.Fatal("first run is the global limit, second per shard")
	}
	for i := 1; i < len(per.Shards); i++ { // shards 1..3 are cold
		g, p := global.Shards[i].SuccessPct, per.Shards[i].SuccessPct
		if p < 99 || p <= g {
			t.Fatalf("cold shard %d: global %v%% per-shard %v%%", i, g, p)
		}
	}
}

// Panic mode is why at most one of three nodes may be skipped. Without it
// the weak node's traffic makes the next one shed, that one is skipped too,
// and the fleet is left with too few nodes.
func TestWithoutPanicModeReadinessTakesTheFleetDown(t *testing.T) {
	run := func(maxEjected int) float64 {
		c := Fleet(FleetRow{"round robin + readiness", RoundRobin, health(true, false)})
		c.Health.MaxEjected = maxEjected
		return Run(c).SuccessPct
	}
	if with, without := run(1), run(3); with < 95 || without > 60 {
		t.Fatalf("success with panic mode %v%%, without %v%%", with, without)
	}
}

func TestTablesRender(t *testing.T) {
	r := Run(short(ls.StrategyInflight, 1.5, NaiveClient))
	for _, s := range []string{Table([]Result{r}), ClientTable([]Result{r}), FleetTable([]Result{r}), GroupTable([]Result{r}, true)} {
		if len(s) == 0 {
			t.Fatal("empty table")
		}
	}
	if got := SortedKeys(map[string]int{"b": 1, "a": 2}); !reflect.DeepEqual(got, []string{"a", "b"}) {
		t.Fatalf("sorted keys %v", got)
	}
}
