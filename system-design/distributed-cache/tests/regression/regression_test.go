//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the distributed-cache lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
)

// TestGoldenFiles re-runs every scenario and compares with the committed
// JSON. A failure means behaviour changed; if that was intended, run
// `make golden` and review the diff.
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
			// Round-trip through JSON so both sides use the same types.
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: expiry compared now.After(expiresAt), so an entry with a 10 s TTL
// was still served at exactly t = 10 s, one tick past its lifetime.
func TestRegression_EntryIsNotServedAtItsExpiryInstant(t *testing.T) {
	clk := dcache.NewFakeClock(scenarios.Start)
	s := dcache.NewStore(10, clk)
	s.Set("k", "v", 1, 10*time.Second)
	clk.Advance(10 * time.Second)
	if _, ok := s.Get("k"); ok {
		t.Fatal("served at its expiry instant")
	}
}

// Bug: Delete removed the entry outright. A replica write that was
// delayed in flight, carrying an older version, then arrived and brought
// the deleted value back to life.
func TestRegression_DelayedOlderWriteCannotResurrectADeletedKey(t *testing.T) {
	s := dcache.NewStore(10, dcache.NewFakeClock(scenarios.Start))
	s.Set("k", "v1", 1, 0)
	s.Delete("k", 3, time.Minute)
	s.Set("k", "v2", 2, 0) // the delayed write
	if e, ok := s.Get("k"); ok {
		t.Fatalf("deleted key came back as %+v", e)
	}
}

// Bug: re-setting a key that was already cached in a full LRU pushed a
// new list element and evicted an unrelated key.
func TestRegression_UpdatingAnExistingKeyDoesNotEvictAnother(t *testing.T) {
	s := dcache.NewStore(2, dcache.NewFakeClock(scenarios.Start))
	s.Set("a", "1", 1, 0)
	s.Set("b", "2", 1, 0)
	s.Set("a", "1b", 2, 0)
	if _, ok := s.Get("b"); !ok || s.Stats().Evictions != 0 {
		t.Fatalf("b evicted by an update of a: %+v", s.Stats())
	}
}

// Bug: HTTPNode sent ttl.Milliseconds(), which truncates 500 µs to 0, and
// a TTL of 0 means "never expires", the opposite of what was asked.
func TestRegression_SubMillisecondTTLStillExpiresOverHTTP(t *testing.T) {
	clk := dcache.NewFakeClock(scenarios.Start)
	n := dcache.NewNode("a", 10, clk)
	url, err := n.Start("")
	if err != nil {
		t.Fatal(err)
	}
	defer n.Stop()
	h := dcache.NewHTTPNode(url, nil)
	if _, err := h.Set("k", "v", 1, 500*time.Microsecond); err != nil {
		t.Fatal(err)
	}
	clk.Advance(time.Millisecond)
	if r, _ := h.Get("k", 0); r.Status != dcache.Miss {
		t.Fatalf("entry with a 500 µs TTL still served after 1 ms: %+v", r)
	}
}

// Bug: on a miss at the primary the client also asked the secondary,
// doubling the network cost of every cache miss (the common case on a
// cold cache). Failover is for a node that is down, not for a miss.
func TestRegression_AMissAtThePrimaryDoesNotAskTheSecondary(t *testing.T) {
	c := scenarios.NewCluster(100, nil)
	owners := c.Client.Owners("absent")
	before := c.Nodes[owners[1]].Store().Stats()
	if _, ok, err := c.Client.Get("absent"); ok || err != nil {
		t.Fatalf("got %v %v", ok, err)
	}
	if after := c.Nodes[owners[1]].Store().Stats(); after != before {
		t.Fatalf("secondary was asked: %+v -> %+v", before, after)
	}
}

// Bug: a replica that answered "stale version" (it already holds a newer
// value) was counted as a failed write, so a late write failed with
// ErrAllReplicasDown although every replica was up and correct.
func TestRegression_StaleVersionAnswerIsNotAFailedWrite(t *testing.T) {
	c := scenarios.NewCluster(100, nil)
	_ = c.Client.SetAt("k", "new", 10, 0)
	if err := c.Client.SetAt("k", "old", 5, 0); err != nil {
		t.Fatalf("late write reported as failure: %v", err)
	}
	if v, _, _ := c.Client.Get("k"); v != "new" {
		t.Fatalf("got %s", v)
	}
}

// Bug: when the cluster answered "miss" for a key the near cache held, the
// near entry was kept, so a deleted key was served locally forever.
func TestRegression_NearCacheEntryDiesWithTheClusterCopy(t *testing.T) {
	c := scenarios.NewCluster(100, nil)
	versions := dcache.NewCounter(100)
	reader := c.NewClient(&dcache.NearConfig{Capacity: 4, HotAfter: 1, RevalidateAfter: time.Second}, versions)
	writer := c.NewClient(nil, versions)
	_ = writer.Set("k", "v", 0)
	_, _, _ = reader.Get("k")
	_ = writer.Delete("k")
	for i := 0; i < 3; i++ {
		c.Clock.Advance(time.Second)
		if _, ok, _ := reader.Get("k"); ok {
			t.Fatalf("read %d served a deleted key from the near cache", i)
		}
	}
}

// Bug: the near cache admitted every key on its first read, so a scan of
// cold keys evicted the hot ones it exists for.
func TestRegression_ColdScanDoesNotFlushHotKeysFromTheNearCache(t *testing.T) {
	c := scenarios.NewCluster(1000, nil)
	cl := c.NewClient(&dcache.NearConfig{Capacity: 2, HotAfter: 3, RevalidateAfter: time.Hour}, dcache.NewCounter(0))
	_ = cl.Set("hot", "h", 0)
	for i := 0; i < 3; i++ {
		_, _, _ = cl.Get("hot")
	}
	for _, k := range scenarios.SkewedKeys(1, 2, 500, 50) {
		_, _, _ = cl.Get("cold-" + k)
	}
	before := cl.Stats().NearHits
	_, _, _ = cl.Get("hot")
	if cl.Stats().NearHits != before+1 {
		t.Fatal("hot key was flushed from the near cache by a cold scan")
	}
}

// Bug (classic cache-aside race): a reader loaded row version 1, a writer
// committed version 2 and deleted the cache entry, then the slow reader
// filled the cache with version 1, which was served until its TTL. Fills
// and deletes now carry the row version, so the late fill is rejected.
func TestRegression_SlowReaderCannotFillTheCacheWithAnOldRow(t *testing.T) {
	c := scenarios.NewCluster(100, nil)
	db := dcache.NewSlowDB(map[string]string{"k": "v1"}, 0, nil)
	aside := dcache.NewCacheAside(c.Client, db, time.Hour)
	value, version, _ := db.Get("k") // the slow reader's database read
	if err := aside.Update("k", "v2"); err != nil {
		t.Fatal(err)
	}
	_ = c.Client.SetAt("k", value, version, time.Hour) // its late fill
	if got, _ := aside.Get("k"); got != "v2" {
		t.Fatalf("cache serves %q after the update", got)
	}
}

// Bug: when every cache node was unreachable, CacheAside returned the
// cache error instead of reading the database, turning a cache outage
// into a full outage.
func TestRegression_CacheOutageFallsBackToTheDatabase(t *testing.T) {
	c := scenarios.NewCluster(100, nil)
	for _, n := range c.Nodes {
		n.SetDown(true)
	}
	aside := dcache.NewCacheAside(c.Client, dcache.NewSlowDB(map[string]string{"k": "v"}, 0, nil), time.Minute)
	v, err := aside.Get("k")
	if err != nil || v != "v" {
		t.Fatalf("got %q %v", v, err)
	}
	if _, _, err := c.Client.Get("k"); !errors.Is(err, dcache.ErrAllReplicasDown) {
		t.Fatalf("client error %v", err)
	}
}
