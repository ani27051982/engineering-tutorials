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
	"errors"
	"net/http"
	"net/http/httptest"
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

// shop is the three-region service with two items on a manual clock. hook,
// if set, runs after every wait, which is where a test can cut a link.
func shop(t *testing.T, hook func(*cr.Service)) (*cr.Service, *cr.ManualClock) {
	t.Helper()
	clock := cr.NewManualClock(cr.Epoch)
	var svc *cr.Service
	svc, err := cr.NewService(cr.ServiceConfig{Items: 2, Clock: clock, Sleep: func(_ context.Context, d time.Duration) {
		clock.Advance(d)
		svc.Pump()
		if hook != nil {
			hook(svc)
		}
	}})
	if err != nil {
		t.Fatal(err)
	}
	return svc, clock
}

var both = cr.Protection{Marker: true, Token: true}

// Bug: the router sends HEAD to the GET route, and everything that was not
// a GET was taken for a write. One `curl -I` replaced the item with an
// empty value in every region.
func TestRegression_HeadNeverWrites(t *testing.T) {
	svc, _ := shop(t, nil)
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	resp, err := http.Head(srv.URL + "/regions/eu-west/items/item-0")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || resp.Header.Get("X-Source") != cr.SourceLocal {
		t.Errorf("HEAD: %d from %q", resp.StatusCode, resp.Header.Get("X-Source"))
	}
	if row, pos := svc.Main().Read("item-0"); pos != 2 || row.Value != "value of item-0" {
		t.Fatalf("after a HEAD the log is at %d and the item holds %q", pos, row.Value)
	}
}

// Bug: a write whose answer was lost kept its marker, but left the old
// value in the cache. Markers are asked only on a miss, so every reader in
// the region, the writer included, went on getting the old value.
func TestRegression_LostAnswerAlsoDropsTheCachedEntry(t *testing.T) {
	committed := func(s *cr.Service) {
		if s.Main().Pos() > 2 {
			s.Link("eu-west").SetDown(true) // the write is there, its answer never comes back
		}
	}
	svc, _ := shop(t, committed)
	eu := svc.Region("eu-west")
	if a, err := svc.Get(context.Background(), eu, both, "item-0", 0, false); err != nil || a.Source != cr.SourceLocal {
		t.Fatalf("%+v %v", a, err)
	}
	if _, err := svc.Put(context.Background(), eu, both, "item-0", "new", 0); !errors.Is(err, cr.ErrUnknownOutcome) {
		t.Fatalf("the write: %v", err)
	}
	a, err := svc.Get(context.Background(), eu, both, "item-0", 0, true)
	if !errors.Is(err, cr.ErrMainUnreachable) {
		t.Fatalf("a strict read must ask us-east and fail: %+v %v", a, err)
	}
}

// Bug: the marker of a write with an unknown outcome was given up only when
// somebody read its key. Without a reader it stayed in the pool for ever.
func TestRegression_MarkerOfAnUnknownWriteEndsWithoutAReader(t *testing.T) {
	_, r := region(func(c *cr.RegionConfig) { c.MarkerTTL = 10 * time.Second })
	r.BeginWrite(cr.Protection{Marker: true}, "k", at(0)) // its server crashes
	r.Pump(at(9 * time.Second))
	if n := r.Stats(at(9 * time.Second)).Markers; n != 1 {
		t.Fatalf("%d markers inside the TTL", n)
	}
	r.Pump(at(10 * time.Second))
	if n := r.Stats(at(10 * time.Second)).Markers; n != 0 {
		t.Fatalf("%d markers after the TTL, and nobody reads the key", n)
	}
}

// Bug: only a far read lowered an impossible token. A user who stayed in the
// main region kept it, and none of their reads could use the cache.
func TestRegression_ImpossibleTokenIsLoweredInTheMainRegionToo(t *testing.T) {
	svc, _ := shop(t, nil)
	us := svc.Region("us-east")
	a, err := svc.Get(context.Background(), us, both, "item-0", 999, false)
	if err != nil || a.Token != 2 {
		t.Fatalf("%+v %v, want token 2", a, err)
	}
	if a, err = svc.Get(context.Background(), us, both, "item-0", a.Token, false); err != nil || a.Source != cr.SourceCache {
		t.Fatalf("the next read: %+v %v", a, err)
	}
}

// Bug: a copy from a warm region got a new full TTL. When the deletes were
// lost in both regions, an old value lived for two TTLs, and for ever when
// two regions warmed up from each other.
func TestRegression_WarmCopyLivesOnlyForTheRestOfItsTTL(t *testing.T) {
	m, warm := region(plain) // the TTL is the default, 60 s
	cold := cr.NewRegion(cr.RegionConfig{Name: "ap-south"}, m, cr.Epoch)
	row, asOf := warm.ReadLocal("k")
	warm.Fill(row, asOf, at(0))
	e, _ := warm.Peek("k", at(50*time.Second))
	if got := cold.AddFromPeer(e, at(50*time.Second)); got != cr.Stored {
		t.Fatal(got)
	}
	if _, ok := cold.Peek("k", at(59*time.Second)); !ok {
		t.Fatal("gone before the original's time")
	}
	if _, ok := cold.Peek("k", at(60*time.Second)); ok {
		t.Fatal("the copy outlives the original")
	}
}

// Bug: a new region starts from a snapshot and has no floors for the
// deletes before it. A warm region that lagged behind could then hand it a
// value from before the snapshot, and the new cache vouched for it.
func TestRegression_NewRegionRefusesCopiesFromBeforeItsSnapshot(t *testing.T) {
	m, warm := region(plain)
	row, asOf := warm.ReadLocal("k")
	warm.Fill(row, asOf, at(0))
	c := m.Write("k", "new", at(0)) // has not reached the warm region yet
	cold := cr.NewRegion(cr.RegionConfig{Name: "ap-south", RTT: 190 * time.Millisecond, Lag: time.Second}, m, at(0))
	e, _ := warm.Peek("k", at(500*time.Millisecond))
	if got := cold.AddFromPeer(e, at(500*time.Millisecond)); got != cr.TooOld {
		t.Errorf("the copy from before the snapshot: %s", got)
	}
	if d := cold.Lookup(cr.Protection{Token: true}, "k", c.Pos, 0, at(500*time.Millisecond)); d.Action != cr.ActLocal {
		t.Errorf("token %d answered from %s with version %d", c.Pos, d.Action, d.Entry.Version)
	}
}

// Bug: mode main promises the main database, but in the main region itself
// it was answered from the cache. Between a commit and the delete of the
// entry that was the old value.
func TestRegression_ModeMainInTheMainRegionReadsTheDatabase(t *testing.T) {
	m := cr.NewMain()
	m.Write("k", "old", cr.Epoch)
	r := cr.NewRegion(cr.RegionConfig{Name: "us-east", IsMain: true}, m, cr.Epoch)
	row, asOf := r.ReadLocal("k")
	r.Fill(row, asOf, at(0))
	m.Write("k", "new", at(0)) // committed, its delete not applied yet
	if d := r.Lookup(cr.Protection{AlwaysMain: true}, "k", 0, 0, at(0)); d.Action != cr.ActLocal {
		t.Fatalf("answered from %s with %q", d.Action, d.Entry.Value)
	}
}

// Bug: a 404 for an item that us-east already had was an old answer that
// nobody counted.
func TestRegression_MissingRowThatUsEastHasCountsAsStale(t *testing.T) {
	svc, _ := shop(t, nil)
	if _, err := svc.Put(context.Background(), svc.Region("us-east"), cr.Protection{}, "item-9", "x", 0); err != nil {
		t.Fatal(err)
	}
	for _, key := range []string{"item-9", "never-written"} { // only the first is an old answer
		if _, err := svc.Get(context.Background(), svc.Region("eu-west"), cr.Protection{}, key, 0, false); !errors.Is(err, cr.ErrNotFound) {
			t.Fatalf("%s: %v", key, err)
		}
	}
	if n := sim.SumMetricWhere(svc.Registry().String(), "cache_stale_reads_total", `source="local"`); n != 1 {
		t.Fatalf("%v stale answers counted, want 1", n)
	}
}

// stuckWriter is a client that has stopped reading its answer.
type stuckWriter struct{ reached, release chan struct{} }

func (w *stuckWriter) Write(p []byte) (int, error) {
	select {
	case w.reached <- struct{}{}:
	default:
	}
	<-w.release
	return len(p), nil
}

// Bug: /metrics was written to the client while a metric's lock was held.
// One client that did not read its answer stopped every request of the
// service at the next counter.
func TestRegression_SlowMetricsReaderStopsNobody(t *testing.T) {
	reg := cr.NewRegistry()
	c := reg.NewCounterVec("reads_total", "Reads.")
	c.Inc()
	w := &stuckWriter{reached: make(chan struct{}, 1), release: make(chan struct{})}
	defer close(w.release)
	go reg.WritePrometheus(w)
	<-w.reached
	counted := make(chan struct{})
	go func() {
		c.Inc()
		close(counted)
	}()
	select {
	case <-counted:
	case <-time.After(10 * time.Second):
		t.Fatal("a request waits for somebody else's scrape")
	}
}
