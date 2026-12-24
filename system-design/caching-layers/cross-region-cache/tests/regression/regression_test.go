//go:build regression

// Package regression holds the golden-file tests (the worked examples, the
// simulations and the capacity plan), a check that the README prints the
// same tables, and the named bug regressions of the cross-region cache
// lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/scenarios"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// TestREADMETablesMatchTheGoldenFiles keeps the README honest: its three
// simulation tables are the output of the code, line by line.
func TestREADMETablesMatchTheGoldenFiles(t *testing.T) {
	readme, err := os.ReadFile(filepath.Join("..", "..", "README.md"))
	if err != nil {
		t.Fatal(err)
	}
	results := func(name string) []sim.Result {
		raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
		if err != nil {
			t.Fatal(err)
		}
		var g struct{ Results []sim.Result }
		if err := json.Unmarshal(raw, &g); err != nil || len(g.Results) == 0 {
			t.Fatalf("%s: %d results, %v", name, len(g.Results), err)
		}
		return g.Results
	}
	for name, table := range map[string]string{
		"lag_simulation":         sim.LagTable(results("lag_simulation")),
		"marker_loss_simulation": sim.FaultTable(results("marker_loss_simulation")),
		"region_cut_simulation":  sim.FaultTable(results("region_cut_simulation")),
	} {
		for _, line := range strings.Split(strings.TrimSpace(table), "\n") {
			if !strings.Contains(string(readme), line) {
				t.Errorf("%s: the README lacks this line:\n%s", name, line)
			}
		}
	}
}

func at(d time.Duration) time.Time { return cr.Epoch.Add(d) }

// region is a main database with row k at version 1 and a region 80 ms away.
func region(change func(*cr.RegionConfig)) (*cr.Main, *cr.Region) {
	m := cr.NewMain()
	m.Write("k", "old", cr.Epoch)
	cfg := cr.RegionConfig{Name: "eu-west", RTT: 80 * time.Millisecond, Lag: time.Second}
	change(&cfg)
	return m, cr.NewRegion(cfg, m, cr.Epoch)
}

func plain(*cr.RegionConfig) {}

// Bug (found while writing this lesson, by the randomised test in
// region_test.go): the cache node restarted just after a local write and
// forgot the delete. A read that had started before the write then stored
// the old value, and because markers are only asked on a miss, the writer
// was served the old value although the marker was there.
func TestRegression_RestartedCacheNodeRefusesFillsOlderThanTheMarker(t *testing.T) {
	m, r := region(plain)
	p := cr.Protection{Marker: true}
	row, asOf := r.ReadLocal("k") // a slow read begins
	peer := cr.Entry{Row: row, AsOf: asOf}
	w := r.BeginWrite(p, "k", at(0))
	c := m.Write("k", "new", at(40*time.Millisecond))
	r.FinishWrite(w, c.Pos, at(80*time.Millisecond))
	r.Flush()
	if got := r.Fill(row, asOf, at(90*time.Millisecond)); got != cr.TooOld {
		t.Errorf("the slow read stored the old value: %s", got)
	}
	if got := r.AddFromPeer(peer, at(90*time.Millisecond)); got != cr.TooOld {
		t.Errorf("a copy from another region stored the old value: %s", got)
	}
	if d := r.Lookup(p, "k", 0, 0, at(100*time.Millisecond)); d.Action != cr.ActMain {
		t.Errorf("the next read is answered from %s", d.Action)
	}
}

// Bug: a marker was cleared by the replicated delete of another write to
// the same key, while the write it stood for was still on its way.
func TestRegression_MarkerIsNotClearedByAnotherWritersDelete(t *testing.T) {
	for _, unsafe := range []bool{true, false} {
		m, r := region(func(c *cr.RegionConfig) { c.UnsafeMarkers = unsafe })
		p := cr.Protection{Marker: true}
		write := func(when time.Duration) int64 {
			w := r.BeginWrite(p, "k", at(when))
			pos := m.Write("k", "new", at(when)).Pos
			r.FinishWrite(w, pos, at(when))
			return pos
		}
		write(0)
		write(500 * time.Millisecond)
		r.Pump(at(1100 * time.Millisecond)) // only the first has arrived
		want := cr.ActMain
		if unsafe {
			want = cr.ActLocal // the bug: the replica lacks the second write
		}
		if d := r.Lookup(p, "k", 0, 0, at(1100*time.Millisecond)); d.Action != want {
			t.Errorf("unsafe %v: read answered from %s, want %s", unsafe, d.Action, want)
		}
	}
}

// Bug: the marker was set only after the write had been answered, so a read
// between the commit and the answer refilled the cache from the replica.
func TestRegression_MarkerIsSetBeforeTheWriteLeaves(t *testing.T) {
	_, r := region(plain)
	p := cr.Protection{Marker: true}
	r.BeginWrite(p, "k", at(0))
	if d := r.Lookup(p, "k", 0, 0, at(0)); d.Action != cr.ActMain || d.Why != cr.WhyMarker {
		t.Fatalf("a read during the write: %+v", d)
	}
}

// Bug: a value read from the replica before the stream's delete and stored
// after it stayed for a whole TTL.
func TestRegression_FillFromBeforeTheStreamDeleteIsRefused(t *testing.T) {
	m, r := region(plain)
	row, asOf := r.ReadLocal("k")
	m.Write("k", "new", at(0))
	r.Pump(at(time.Second))
	if got := r.Fill(row, asOf, at(time.Second)); got != cr.TooOld {
		t.Fatalf("%s", got)
	}
}

// Bug: the stream's delete of a write also removed the value that a read
// had just fetched from the main region, although it contained that write.
// Every write then cost a second long-distance read.
func TestRegression_StreamDeleteKeepsAnEntryThatAlreadyHasTheWrite(t *testing.T) {
	m, r := region(plain)
	m.Write("k", "new", at(0))
	row, asOf := m.Read("k")
	r.Fill(row, asOf, at(100*time.Millisecond))
	r.Pump(at(2 * time.Second))
	if e, ok := r.Peek("k", at(2*time.Second)); !ok || e.Value != "new" {
		t.Fatalf("entry %+v, cached %v", e, ok)
	}
}

// Bug: after a delete was lost, the region went on counting its cache as
// "applied up to here", so an old entry passed the check against a token.
func TestRegression_LostDeleteStopsTheCacheFromProvingFreshness(t *testing.T) {
	m, r := region(plain)
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	lost := m.Write("k", "new", at(0))
	r.DropDeletes(true)
	r.Pump(at(time.Second))
	r.DropDeletes(false)
	m.Write("other", "x", at(time.Second)) // its delete arrives and must not hide the gap
	r.Pump(at(2 * time.Second))
	if d := r.Lookup(cr.Protection{Token: true}, "k", lost.Pos, 0, at(2*time.Second)); d.Action != cr.ActLocal {
		t.Fatalf("answered from %s with version %d", d.Action, d.Entry.Version)
	}
}

// Bug: forgetting an old per-key delete raised the floor of every key to
// its position. When that delete was a local write the stream had not
// brought yet, the region refused every fill from its own replica.
func TestRegression_ForgottenFloorAheadOfTheStreamDoesNotBlockTheCache(t *testing.T) {
	c := cr.NewCache(time.Hour, 10*time.Second, 0, 5)
	c.Delete("k", 100, at(0)) // a local write; the stream is at 5
	c.Delete("x", 6, at(11*time.Second))
	if got := c.Put(cr.Row{Key: "y", Version: 3}, 5, at(11*time.Second)); got != cr.Stored {
		t.Fatalf("an unrelated key read at the stream's position: %s", got)
	}
}

// Bug: a token newer than anything the main region has (made up, or from
// before a failover that lost writes) sent every later read of that user
// over the long distance for ever.
func TestRegression_ImpossibleTokenIsLoweredByTheMainRegion(t *testing.T) {
	clock := cr.NewManualClock(cr.Epoch)
	svc, err := cr.NewService(cr.ServiceConfig{Items: 2, Clock: clock, Sleep: func(_ context.Context, d time.Duration) { clock.Advance(d) }})
	if err != nil {
		t.Fatal(err)
	}
	p := cr.Protection{Token: true}
	a, err := svc.Get(context.Background(), svc.Region("eu-west"), p, "item-0", 1<<40, false)
	if err != nil || a.Source != cr.SourceMain || a.Token != 2 {
		t.Fatalf("%+v %v", a, err)
	}
	if a, err = svc.Get(context.Background(), svc.Region("eu-west"), p, "item-1", a.Token, false); err != nil || a.Source != cr.SourceLocal {
		t.Fatalf("the next read: %+v %v", a, err)
	}
}

// Bug: in the main region, two writes finished in the other order than they
// had committed. The later one marked the cache as applied up to its own
// position while the earlier one's key was still cached with its old value.
func TestRegression_MainRegionAppliesDeletesInCommitOrder(t *testing.T) {
	m := cr.NewMain()
	m.Write("a", "old", cr.Epoch)
	r := cr.NewRegion(cr.RegionConfig{Name: "us-east", IsMain: true}, m, cr.Epoch)
	row, asOf := r.ReadLocal("a")
	r.Fill(row, asOf, at(0))
	first := m.Write("a", "new", at(0))
	second := m.Write("b", "x", at(0))
	r.Pump(at(0)) // done by whoever finishes first
	r.FinishWrite(r.BeginWrite(cr.Protection{}, "b", at(0)), second.Pos, at(0))
	if d := r.Lookup(cr.Protection{Token: true}, "a", first.Pos, 0, at(0)); d.Action != cr.ActLocal {
		t.Fatalf("answered from %s with %q", d.Action, d.Entry.Value)
	}
}

// Bug: a hold-off time was taken for a guarantee. A delete that reaches the
// warm region later than the hold-off lets the old value in; comparing
// positions does not depend on how late it is.
func TestRegression_HoldOffAloneLetsAVeryLateDeleteThrough(t *testing.T) {
	old := cr.Row{Key: "k", Value: "old", Version: 1}
	byTime := cr.NewCache(time.Hour, time.Hour, 2*time.Second, 1)
	byTime.Delete("k", 0, at(0))
	if got := byTime.Add(old, 1, at(1900*time.Millisecond)); got != cr.HeldOff {
		t.Fatalf("inside the hold-off: %s", got)
	}
	if got := byTime.Add(old, 1, at(2100*time.Millisecond)); got != cr.Stored {
		t.Fatalf("after the hold-off the old value is expected to get in: %s", got)
	}
	byVersion := cr.NewCache(time.Hour, time.Hour, 0, 1)
	byVersion.Delete("k", 2, at(0))
	if got := byVersion.Add(old, 1, at(30*time.Minute)); got != cr.TooOld {
		t.Fatalf("with versions: %s", got)
	}
}
