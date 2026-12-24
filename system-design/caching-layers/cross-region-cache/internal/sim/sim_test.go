// Unit tests for the simulation: it is deterministic, every mode does what
// it promises, the faults have the effect their names say, and the checks
// of the real HTTP run catch a wrong run.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"net/http"
	"reflect"
	"strings"
	"testing"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

func short(mode string, lag time.Duration) Config {
	c := base()
	c.Mode, c.Lag, c.Duration, c.Keys = mode, lag, 8*time.Second, 1000
	return c
}

func TestSameSeedSameResultOtherSeedOther(t *testing.T) {
	a, b := Run(short(cr.ModeBoth, time.Second)), Run(short(cr.ModeBoth, time.Second))
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
	c := short(cr.ModeBoth, time.Second)
	c.Seed++
	if reflect.DeepEqual(a, Run(c)) {
		t.Fatal("the seed changes nothing")
	}
}

func TestModesKeepTheirPromises(t *testing.T) {
	res := map[string]Result{}
	for _, mode := range cr.Modes {
		r := Run(short(mode, time.Second))
		res[mode] = r
		if r.WrongAtEnd != 0 || r.Stuck != 0 || r.RefusedReads != 0 || r.RefusedWrites != 0 {
			t.Errorf("%s: a healthy run left %d wrong entries, %d stuck reads, %d and %d refusals", mode, r.WrongAtEnd, r.Stuck, r.RefusedReads, r.RefusedWrites)
		}
		if r.OwnReads == 0 || r.Series != nil {
			t.Errorf("%s: %d own reads, series %v", mode, r.OwnReads, r.Series)
		}
	}
	none, marker, token, both, always := res[cr.ModeNone], res[cr.ModeMarker], res[cr.ModeToken], res[cr.ModeBoth], res[cr.ModeMain]
	if none.OwnStale == 0 || none.FarReads != 0 {
		t.Errorf("none: %d own stale, %d far reads", none.OwnStale, none.FarReads)
	}
	// Markers know only their own region: what is left is exactly the moved writers.
	if marker.OwnStale == 0 || marker.OwnStale != marker.OwnStaleMoved || marker.OwnStale >= none.OwnStale || marker.MarkersPeak == 0 {
		t.Errorf("marker: %d own stale, %d after moving, none has %d", marker.OwnStale, marker.OwnStaleMoved, none.OwnStale)
	}
	if token.OwnStale != 0 || both.OwnStale != 0 || token.MarkersPeak != 0 {
		t.Errorf("token %d and both %d own stale", token.OwnStale, both.OwnStale)
	}
	if !(always.StaleReads == 0 && both.StaleReads < token.StaleReads && token.StaleReads < none.StaleReads && marker.StaleReads < none.StaleReads) {
		t.Errorf("stale reads: none %d, marker %d, token %d, both %d, main %d", none.StaleReads, marker.StaleReads, token.StaleReads, both.StaleReads, always.StaleReads)
	}
	if always.FarReads != always.Reads || always.P50Ms < 80 || both.P50Ms > 10 || both.FarReads*5 > both.Reads {
		t.Errorf("main: %d of %d far, p50 %v; both: %d far, p50 %v", always.FarReads, always.Reads, always.P50Ms, both.FarReads, both.P50Ms)
	}
}

func TestReadsWaitForTheReplicaWhenTheLagIsShorterThanTheTrip(t *testing.T) {
	c := short(cr.ModeToken, 180*time.Millisecond) // less than ap-south's 190 ms, more than eu-west's 80 ms
	r := Run(c)
	if r.Waited == 0 || r.OwnStale != 0 {
		t.Fatalf("%d reads waited, %d own stale", r.Waited, r.OwnStale)
	}
}

func TestMarkerLossRuns(t *testing.T) {
	rs := RunAll(MarkerLoss())
	kept, lost, both, tokens, tokensBoth := rs[0], rs[1], rs[2], rs[3], rs[4]
	if kept.OwnStale != 0 || kept.MarkersLost != 0 || lost.MarkersLost == 0 {
		t.Errorf("kept: %d own stale; lost: %d markers lost", kept.OwnStale, lost.MarkersLost)
	}
	if lost.OwnStale == 0 || lost.StaleReads <= kept.StaleReads || lost.Stuck != 0 {
		t.Errorf("lost: %d own stale, %d stale (kept %d), %d stuck", lost.OwnStale, lost.StaleReads, kept.StaleReads, lost.Stuck)
	}
	bound := (SpikeTo + LossTTL).Seconds() + 1
	if both.Stuck == 0 || both.LastStuckS <= SpikeTo.Seconds() || both.LastStuckS > bound {
		t.Errorf("deletes lost too: %d stuck reads, the last at %v s; the TTL ends them by %v s", both.Stuck, both.LastStuckS, bound)
	}
	if tokens.OwnStale != 0 || tokensBoth.OwnStale != 0 {
		t.Errorf("with tokens: %d and %d own stale", tokens.OwnStale, tokensBoth.OwnStale)
	}
	if kept.CaughtUpS < SpikeTo.Seconds() || kept.CaughtUpS > SpikeTo.Seconds()+2 || len(kept.Series) != 50 {
		t.Errorf("caught up at %v s, %d seconds of series", kept.CaughtUpS, len(kept.Series))
	}
}

func TestLostDeletesLeaveWrongEntriesWhenTheTTLIsLong(t *testing.T) {
	c := short(cr.ModeNone, 200*time.Millisecond)
	c.TTL = time.Hour
	c.Faults = []Fault{{At: time.Second, Region: "eu-west", Name: "deletes lost", Do: func(r *cr.Region, _ *cr.Link, _ time.Time) { r.DropDeletes(true) }}}
	if r := Run(c); r.WrongAtEnd == 0 || r.Stuck == 0 {
		t.Fatalf("%d wrong entries at the end, %d stuck reads", r.WrongAtEnd, r.Stuck)
	}
}

func TestRegionCutRuns(t *testing.T) {
	rs := RunAll(RegionCut())
	open, limited := rs[0], rs[1]
	if open.RefusedReads != 0 || open.RefusedWrites == 0 || open.WrongAtEnd != 0 || limited.WrongAtEnd != 0 {
		t.Errorf("no limit: %d refused reads, %d refused writes, %d and %d wrong entries at the end", open.RefusedReads, open.RefusedWrites, open.WrongAtEnd, limited.WrongAtEnd)
	}
	if limited.RefusedReads == 0 || limited.StaleReads >= open.StaleReads {
		t.Errorf("limit: %d refused reads, %d stale (no limit %d)", limited.RefusedReads, limited.StaleReads, open.StaleReads)
	}
	at := int((CutFrom + StaleLimit).Seconds())
	if before, after := limited.Series[at-2], limited.Series[at+2]; before.Refused != 0 || after.Stale != 0 || after.Refused == 0 {
		t.Errorf("around the limit: before %+v, after %+v", before, after)
	}
}

func TestTables(t *testing.T) {
	r := Result{Name: "n", Mode: "token", LagMs: 200, StaleReads: 7, StalePct: 1.5, FarReads: 9, HitPct: 80, P50Ms: 1, P99Ms: 86, LastStuckS: 35.28}
	if got := LagTable([]Result{r}); !strings.Contains(got, "| 200ms | token | 7 (1.50%) | 0 (0.0%) | 0 | 9 (0.00%) | 0 | 80.0% | 1 | 86 |\n") {
		t.Error(got)
	}
	if got := FaultTable([]Result{r}); !strings.Contains(got, "| n | 7 | 0 | 0 | none | 0.00 s | 9 | 0 | 0 | 0 |\n") {
		t.Error(got)
	}
	r.Stuck = 3
	if got := FaultTable([]Result{r}); !strings.Contains(got, "| 3 | 35.28 s |") {
		t.Error(got)
	}
	if w := Describe(base()); w["writes_per_s"] != 30.0 || w["ttl_s"] != 20.0 {
		t.Error(w)
	}
}

func TestAnUnknownModeIsABug(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Fatal("no panic")
		}
	}()
	Run(Config{Mode: "maybe"})
}

func TestCheckCatchesAWrongHTTPRun(t *testing.T) {
	good := HTTPResult{Mode: cr.ModeToken, Requests: 10, Reads: 8, Writes: 2, ReadsMetric: 8, WritesMetric: 2, HTTPMetric: 10}
	if err := good.Check(); err != nil {
		t.Fatal(err)
	}
	for want, breakIt := range map[string]func(*HTTPResult){
		"failed":               func(r *HTTPResult) { r.Failed = 1 },
		"want 10 in all":       func(r *HTTPResult) { r.Reads = 7 },
		"/metrics counts":      func(r *HTTPResult) { r.ReadsMetric = 9 },
		"reader's own write":   func(r *HTTPResult) { r.OwnStale = 1 },
		"differ from the main": func(r *HTTPResult) { r.Different = 1 },
		"markers left":         func(r *HTTPResult) { r.MarkersLeft = 1 },
	} {
		r := good
		breakIt(&r)
		if err := r.Check(); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("want %q, got %v", want, err)
		}
	}
	none := good
	none.Mode, none.OwnStale = cr.ModeNone, 3 // promised by no one
	if err := none.Check(); err != nil {
		t.Error(err)
	}
}

func TestRunHTTPAndItsClient(t *testing.T) {
	r, err := RunHTTP(cr.ModeBoth, 4, 200)
	if err != nil || r.Check() != nil {
		t.Fatalf("%v %v", err, r.Check())
	}
	if _, err := RunHTTP("maybe", 1, 1); err == nil {
		t.Error("an unknown mode ran")
	}
	c := &httpClient{base: "http://127.0.0.1:1", http: &http.Client{Timeout: time.Second}}
	if _, token, err := c.do("GET", "eu-west", "k", "", "5"); err == nil || token != "5" {
		t.Errorf("no server: token %q, %v", token, err)
	}
	if _, _, err := c.do("BAD METHOD", "eu-west", "k", "", ""); err == nil {
		t.Error("a bad method was sent")
	}
}

func TestSumMetricWhere(t *testing.T) {
	text := "# HELP a_total A.\na_total{x=\"1\"} 2\na_total{x=\"2\"} 3\na_total_more 7\na_total broken\n"
	if got := SumMetricWhere(text, "a_total", ""); got != 5 {
		t.Errorf("sum %v", got)
	}
	if got := SumMetricWhere(text, "a_total", `x="2"`); got != 3 {
		t.Errorf("filtered %v", got)
	}
}
