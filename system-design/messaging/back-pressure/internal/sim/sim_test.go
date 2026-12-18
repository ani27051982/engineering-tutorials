// Tests for the virtual-clock simulation: it is deterministic, and the
// effects the lesson claims hold. Plus a small real HTTP run that checks
// correctness only (never speed).
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"strings"
	"testing"
)

func TestSimulationIsDeterministic(t *testing.T) {
	cfg := Overload("edge", EdgeLimit) // the one with jittered retries
	a, b := Run(cfg), Run(cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
	if a.Offered < 32000 || a.Offered > 33500 {
		t.Fatalf("%d messages offered; the workload is about 32,500", a.Offered)
	}
}

func TestStrategiesShowTheClaimedEffects(t *testing.T) {
	rs := RunAll(StrategyComparison())
	by := map[Strategy]Result{}
	for _, r := range rs {
		by[r.Strategy] = r
	}
	for _, s := range []Strategy{Unbounded, Block, Credits, AIMD} {
		if r := by[s]; r.Lost != 0 || r.Duplicates != 0 || r.Delivered != r.Offered {
			t.Errorf("%s: lost %d dup %d delivered %d of %d", s, r.Lost, r.Duplicates, r.Delivered, r.Offered)
		}
	}
	if r := by[UnboundedRetries]; r.Crashes == 0 || r.Duplicates == 0 || r.Lost == 0 || r.GoodputPerS >= by[Unbounded].GoodputPerS {
		t.Errorf("retries into unbounded queues should crash, duplicate and lose goodput: %+v", r)
	}
	for _, s := range []Strategy{Block, Credits, AIMD, DropNewest, DropOldest, Sample, Spill, EdgeLimit} {
		if by[s].PeakMemoryMB >= by[Unbounded].PeakMemoryMB/3 {
			t.Errorf("%s: peak memory %.1f MB is not bounded (unbounded %.1f MB)", s, by[s].PeakMemoryMB, by[Unbounded].PeakMemoryMB)
		}
	}
	if by[Block].PeakSource == 0 || by[DropNewest].PeakSource != 0 {
		t.Errorf("block keeps the backlog at the source, drops do not")
	}
	for _, s := range []Strategy{DropNewest, DropOldest, Sample} {
		r := by[s]
		if r.Lost == 0 || r.P99Ms >= by[Block].P99Ms/2 {
			t.Errorf("%s should trade loss for latency: lost %d p99 %.0f", s, r.Lost, r.P99Ms)
		}
	}
	if by[Spill].Lost >= by[DropNewest].Lost || by[Spill].PeakDiskMB == 0 {
		t.Errorf("spill should lose less than drop newest by using the disk")
	}
	if by[EdgeLimit].Reordered == 0 {
		t.Errorf("client retries after 429 should reorder messages")
	}
}

func TestConsistencyTableIsDerivedFromTheRuns(t *testing.T) {
	rs := RunAll(StrategyComparison())
	cs := ConsistencyTable(rs)
	for i, c := range cs {
		if c.LosesData != (rs[i].Lost > 0) || c.Reorders != (rs[i].Reordered > 0) || c.Where == "" {
			t.Fatalf("row %d: %+v", i, c)
		}
	}
	if !strings.Contains(ConsistencyMarkdown(cs), "| bounded, block (pull) | no | no | no |") {
		t.Fatal(ConsistencyMarkdown(cs))
	}
}

func TestStaticLimitTooHighCollapsesAndTooLowStarves(t *testing.T) {
	rs := RunAll(ConcurrencyComparison())
	by := map[string]Result{}
	for _, r := range rs {
		by[r.Name] = r
	}
	right, low, high, vegas := by["static 20"], by["static 5"], by["static 100"], by["vegas"]
	if high.GoodputPerS >= right.GoodputPerS/2 || low.GoodputPerS >= right.GoodputPerS/2 {
		t.Errorf("goodput: static 5 %.0f, static 20 %.0f, static 100 %.0f", low.GoodputPerS, right.GoodputPerS, high.GoodputPerS)
	}
	if vegas.GoodputPerS < 0.9*right.GoodputPerS || vegas.LimitMin >= 20 || vegas.RecoveredAtS < 0 {
		t.Errorf("vegas should find a limit near the right one and lower it while the sink is slow: %+v", vegas)
	}
}

func TestFairQueueProtectsQuietTenants(t *testing.T) {
	rs := RunAll(FairnessComparison())
	shared, fair := rs[0], rs[2]
	for i := 1; i < 4; i++ {
		if fair.Tenants[i].DeliveredPct != 100 || shared.Tenants[i].DeliveredPct >= 95 {
			t.Errorf("tenant %s: shared %.0f%%, fair %.0f%%", fair.Tenants[i].Tenant, shared.Tenants[i].DeliveredPct, fair.Tenants[i].DeliveredPct)
		}
		if fair.Tenants[i].P99Ms >= shared.Tenants[i].P99Ms/2 {
			t.Errorf("tenant %s: fair p99 %.0f, shared %.0f", fair.Tenants[i].Tenant, fair.Tenants[i].P99Ms, shared.Tenants[i].P99Ms)
		}
	}
}

func TestSmallRealHTTPRunIsCorrect(t *testing.T) {
	res, err := RunHTTP(4, 400)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}

func TestSumMetricWhere(t *testing.T) {
	text := "# HELP x X.\nx_total{a=\"1\"} 2\nx_total{a=\"2\"} 3\nx_total_other 9\n"
	if SumMetricWhere(text, "x_total", "") != 5 || SumMetricWhere(text, "x_total", `a="2"`) != 3 {
		t.Fatal("sum")
	}
}
