// Tests for the virtual-clock simulation: it is deterministic, and the
// effects the lesson claims hold on the configurations it prints.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"strings"
	"testing"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
)

func small(name, mode string) Config {
	c := MainWorkload(name, mode)
	c.Instances, c.Rate, c.Keys, c.Duration, c.DBConnections = 10, 2000, 100, 12*time.Second, 50
	return c
}

func TestSimulationIsDeterministic(t *testing.T) {
	cfg := small("all", sp.ModeAll)
	a, b := Run(cfg), Run(cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
	if a.Requests < 23000 || a.Requests > 25000 {
		t.Fatalf("%d requests for 2,000/s over 12 s", a.Requests)
	}
}

func TestEveryRequestIsAnsweredOnce(t *testing.T) {
	for _, mode := range sp.Modes {
		c := small(mode, mode)
		c.Record = true
		r := Run(c)
		if len(r.Trace) != r.Requests {
			t.Fatalf("%s: %d answers for %d requests", mode, len(r.Trace), r.Requests)
		}
		if r.Requests == 0 || r.P50Ms <= 0 || r.MaxMs < r.P99Ms || r.P99Ms < r.P95Ms || r.P95Ms < r.P50Ms {
			t.Fatalf("%s: implausible result %+v", mode, r)
		}
	}
}

func TestModeComparisonClaims(t *testing.T) {
	rows := RunAll(ModeComparison())
	by := map[string]Result{}
	for _, r := range rows {
		by[r.Name] = r
		// The comparison is fair only if every row refilled every key in
		// both expiry waves. (With jitter a third wave has begun.)
		if r.Refills < 2000 {
			t.Errorf("%s: only %d key refills in two waves of 1,000 keys", r.Name, r.Refills)
		}
	}
	none, sf, lease, xf, swr, refresh, all := by["none"], by["singleflight"], by["lease"], by["xfetch (beta 1)"],
		by["stale-while-revalidate"], by["lease + refresh-ahead (top 100)"], by["all + jitter"]
	// The stampede: many recomputes per expiry, a saturated database.
	if none.RecomputesPer < 5 || none.MaxRecomputes < 100 || none.MaxDBQueue < 1000 {
		t.Errorf("no stampede without protection: %+v", none)
	}
	// Singleflight caps one key at one recompute per instance (100 here).
	if sf.MaxRecomputes > 100 || sf.DBQueries >= none.DBQueries {
		t.Errorf("singleflight: max %d queries %d (none %d)", sf.MaxRecomputes, sf.DBQueries, none.DBQueries)
	}
	// The lease: exactly one recompute per expiry across the fleet.
	for _, r := range []Result{lease, refresh, all} {
		if r.MaxRecomputes != 1 || r.RecomputesPer != 1 {
			t.Errorf("%s: %v recomputes per expiry, max %d", r.Name, r.RecomputesPer, r.MaxRecomputes)
		}
	}
	// SWR answers stale instead of waiting, so the tail is flat.
	if swr.StaleResponses == 0 || swr.P99Ms > 5 || none.StaleResponses != 0 || lease.StaleResponses != 0 {
		t.Errorf("stale counts: swr %d none %d lease %d, swr p99 %v", swr.StaleResponses, none.StaleResponses, lease.StaleResponses, swr.P99Ms)
	}
	// XFetch spreads the recomputes so the queue stays short.
	if xf.MaxDBQueue >= sf.MaxDBQueue/10 || xf.PeakDBQPS >= sf.PeakDBQPS/2 {
		t.Errorf("xfetch queue %d peak %v vs singleflight %d %v", xf.MaxDBQueue, xf.PeakDBQPS, sf.MaxDBQueue, sf.PeakDBQPS)
	}
	// Refresh-ahead hides the hot keys' misses: no queue, flat tail.
	if refresh.MaxDBQueue != 0 || refresh.P99Ms >= lease.P99Ms {
		t.Errorf("refresh-ahead queue %d p99 %v (lease %v)", refresh.MaxDBQueue, refresh.P99Ms, lease.P99Ms)
	}
	// All protections with jitter give the lowest peak of all.
	for _, r := range rows {
		if r.Name != all.Name && r.PeakDBQPS <= all.PeakDBQPS {
			t.Errorf("%s peak %v not above all + jitter %v", r.Name, r.PeakDBQPS, all.PeakDBQPS)
		}
	}
	if !strings.Contains(Table(rows, "main"), "all + jitter") {
		t.Error("table misses a row")
	}
}

func TestSingleflightLetsOneRecomputePerInstanceThrough(t *testing.T) {
	rows := RunAll(InstanceComparison())
	one, ten, hundred, lease, slow, slowTO := rows[0], rows[1], rows[2], rows[3], rows[4], rows[5]
	if one.MaxRecomputes != 1 || ten.MaxRecomputes > 10 || hundred.MaxRecomputes > 100 {
		t.Errorf("max recomputes per expiry %d %d %d", one.MaxRecomputes, ten.MaxRecomputes, hundred.MaxRecomputes)
	}
	if !(one.RecomputesPer < ten.RecomputesPer && ten.RecomputesPer < hundred.RecomputesPer) {
		t.Errorf("recomputes per expiry should grow with instances: %v %v %v", one.RecomputesPer, ten.RecomputesPer, hundred.RecomputesPer)
	}
	if lease.MaxRecomputes != 1 || lease.FailOpen != 0 {
		t.Errorf("lease: max %d fail-open %d", lease.MaxRecomputes, lease.FailOpen)
	}
	// A slow lock service keeps one recompute but slows every waiter.
	if slow.MaxRecomputes != 1 || slow.P99Ms <= 2*lease.P99Ms {
		t.Errorf("slow lock: max %d p99 %v (fast %v)", slow.MaxRecomputes, slow.P99Ms, lease.P99Ms)
	}
	// A short timeout fails open: the stampede is back.
	if slowTO.FailOpen == 0 || slowTO.MaxRecomputes < 50 {
		t.Errorf("timeout: fail-open %d max %d", slowTO.FailOpen, slowTO.MaxRecomputes)
	}
}

func TestFlushAndWarmUp(t *testing.T) {
	rows := RunAll(FlushComparison())
	none, sf, lease, all, cold, warm := rows[0], rows[1], rows[2], rows[3], rows[4], rows[5]
	if !(none.DBQueries > sf.DBQueries && sf.DBQueries > lease.DBQueries) || lease.DBQueries != 1000 {
		t.Errorf("flush queries none %d sf %d lease %d", none.DBQueries, sf.DBQueries, lease.DBQueries)
	}
	if all.DBQueries != 1000 || cold.DBQueries != 1000 || warm.DBQueries != 1000 {
		t.Errorf("each key should be loaded once: %d %d %d", all.DBQueries, cold.DBQueries, warm.DBQueries)
	}
	// Warming first and ramping traffic: the database never queues and
	// no request waits.
	if warm.MaxDBQueue != 0 || warm.P99Ms > 2 || warm.PeakDBQPS > 600 {
		t.Errorf("warm-up: queue %d p99 %v peak %v", warm.MaxDBQueue, warm.P99Ms, warm.PeakDBQPS)
	}
	if cold.MaxDBQueue == 0 || cold.P99Ms <= warm.P99Ms {
		t.Errorf("cold cut-over should queue: %+v", cold)
	}
	if none.RecoverS <= lease.RecoverS {
		t.Errorf("recovery none %v lease %v", none.RecoverS, lease.RecoverS)
	}
}

func TestScriptedArrivalsAreTraced(t *testing.T) {
	c := small("trace", sp.ModeSingleFlight)
	c.Instances, c.Keys, c.Duration, c.Record, c.NoSeed = 2, 1, time.Second, true, true
	c.Arrivals = []Arrival{{0, KeyName(0), 0}, {time.Millisecond, KeyName(0), 0}, {time.Millisecond, KeyName(0), 1}}
	r := Run(c)
	if r.Requests != 3 || len(r.Trace) != 3 || r.DBQueries != 2 {
		t.Fatalf("requests %d trace %d queries %d", r.Requests, len(r.Trace), r.DBQueries)
	}
}
