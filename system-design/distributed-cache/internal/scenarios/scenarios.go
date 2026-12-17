// Package scenarios holds the deterministic experiments behind the
// regression golden files. The generator (cmd/golden) writes their output to
// tests/regression/golden, and the regression tests run them again and
// compare. Keeping the scripts in one place guarantees that the generator
// and the tests can never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math/rand/v2"
	"net/http/httptest"
	"strings"
	"time"

	dcache "tutorials/system-design/distributed-cache"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Start is the fixed start time of every scenario.
var Start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// All runs every scenario.
func All() Golden {
	return Golden{
		"store_lru_ttl":    StoreLRUTTL(),
		"node_http_script": NodeHTTPScript(),
		"sharding":         Sharding(),
		"failover":         Failover(),
		"near_cache":       NearCache(),
		"cache_aside":      CacheAside(),
		// The advanced scenarios (advanced.go).
		"load_test_simulation": LoadTestSimulation(),
		"memory_eviction":      MemoryEviction(),
		"failure_detection":    FailureDetection(),
		"replication_failover": ReplicationFailover(),
	}
}

// Cluster is a set of in-process nodes and a client over them.
type Cluster struct {
	Clock  *dcache.FakeClock
	Nodes  map[string]*dcache.Node
	Client *dcache.Client
}

// NewCluster builds nodes a, b, c (capacity entries each) on a fake clock
// and a client with replication factor 2 and the given near cache.
func NewCluster(capacity int, near *dcache.NearConfig) *Cluster {
	clk := dcache.NewFakeClock(Start)
	c := &Cluster{Clock: clk, Nodes: map[string]*dcache.Node{}}
	for _, n := range []string{"a", "b", "c"} {
		c.Nodes[n] = dcache.NewNode(n, capacity, clk)
	}
	c.Client = c.NewClient(near, dcache.NewCounter(0))
	return c
}

// NewClient adds another client to the same nodes (sharing versions).
func (c *Cluster) NewClient(near *dcache.NearConfig, versions *dcache.Counter) *dcache.Client {
	apis := map[string]dcache.NodeAPI{}
	for n, node := range c.Nodes {
		apis[n] = node
	}
	cl, err := dcache.NewClient(dcache.Config{Nodes: apis, Replication: 2, Versions: versions, Clock: c.Clock, Near: near})
	if err != nil {
		panic(err)
	}
	return cl
}

// StoreLRUTTL drives one store (capacity 3) through sets, reads, a TTL
// expiry, an LRU eviction, a stale write and a delete with a tombstone.
func StoreLRUTTL() map[string]any {
	clk := dcache.NewFakeClock(Start)
	s := dcache.NewStore(3, clk)
	type step struct {
		AtMs   int    `json:"at_ms"`
		Op     string `json:"op"`
		Result string `json:"result"`
		Keys   string `json:"keys_mru_first"`
	}
	var out []step
	at := 0
	do := func(ms int, op string, f func() string) {
		clk.Advance(time.Duration(ms-at) * time.Millisecond)
		at = ms
		r := f()
		out = append(out, step{ms, op, r, strings.Join(s.Keys(), ",")})
	}
	get := func(k string) func() string {
		return func() string {
			e, ok := s.Get(k)
			if !ok {
				return "miss"
			}
			return fmt.Sprintf("hit %s v%d", e.Value, e.Version)
		}
	}
	set := func(k, v string, ver uint64, ttl time.Duration) func() string {
		return func() string { return fmt.Sprint("applied=", s.Set(k, v, ver, ttl)) }
	}
	do(0, "set a=1 v1 ttl 10s", set("a", "1", 1, 10*time.Second))
	do(0, "set b=2 v2 no ttl", set("b", "2", 2, 0))
	do(0, "set c=3 v3 no ttl", set("c", "3", 3, 0))
	do(1000, "get a", get("a"))
	do(2000, "set d=4 v4 (evicts LRU b)", set("d", "4", 4, 0))
	do(2000, "get b", get("b"))
	do(9999, "get a", get("a"))
	do(10000, "get a (ttl over)", get("a"))
	do(11000, "set c=old v2 (stale)", set("c", "old", 2, 0))
	do(11000, "get c", get("c"))
	do(12000, "delete c v5 (tombstone 30s)", func() string { return fmt.Sprint("applied=", s.Delete("c", 5, 30*time.Second)) })
	do(12000, "set c=late v4 (older than delete)", set("c", "late", 4, 0))
	do(12000, "get c", get("c"))
	do(42000, "set c=new v6 (after tombstone)", set("c", "new", 6, 0))
	do(42000, "get c", get("c"))
	return map[string]any{"capacity": 3, "steps": out, "stats": s.Stats()}
}

// NodeHTTPScript sends a fixed script to one node's HTTP handler in memory
// (httptest.NewRecorder, no sockets).
func NodeHTTPScript() []map[string]any {
	clk := dcache.NewFakeClock(Start)
	node := dcache.NewNode("a", 10, clk)
	script := []struct{ method, path, ifNoneMatch, body string }{
		{"GET", "/cache/user:1", "", ""},
		{"PUT", "/cache/user:1?version=5&ttl_ms=60000", "", "Ada"},
		{"GET", "/cache/user:1", "", ""},
		{"GET", "/cache/user:1", `"v5"`, ""},
		{"GET", "/cache/user:1", `"v4"`, ""},
		{"PUT", "/cache/user:1?version=4", "", "stale"},
		{"PUT", "/cache/user:1", "", "no version"},
		{"PUT", "/cache/user:1?version=6&ttl_ms=-1", "", "bad ttl"},
		{"DELETE", "/cache/user:1?version=7", "", ""},
		{"GET", "/cache/user:1", "", ""},
		{"GET", "/stats", "", ""},
		{"GET", "/healthz", "", ""},
	}
	out := make([]map[string]any, 0, len(script))
	for _, s := range script {
		req := httptest.NewRequest(s.method, s.path, strings.NewReader(s.body))
		if s.ifNoneMatch != "" {
			req.Header.Set("If-None-Match", s.ifNoneMatch)
		}
		rec := httptest.NewRecorder()
		node.ServeHTTP(rec, req)
		out = append(out, map[string]any{
			"request":       s.method + " " + s.path,
			"if_none_match": s.ifNoneMatch,
			"body":          s.body,
			"status":        rec.Code,
			"etag":          rec.Header().Get("ETag"),
			"response":      strings.TrimSpace(rec.Body.String()),
		})
	}
	return out
}

// Sharding writes 3,000 keys through a replication-factor-2 client and
// records the replicas of the first ten keys and the load per node.
func Sharding() map[string]any {
	c := NewCluster(10000, nil)
	owners := map[string][]string{}
	primaries := map[string]int{"a": 0, "b": 0, "c": 0}
	for i := 0; i < 3000; i++ {
		k := fmt.Sprintf("key-%d", i)
		_ = c.Client.Set(k, "v", 0)
		o := c.Client.Owners(k)
		primaries[o[0]]++
		if i < 10 {
			owners[k] = o
		}
	}
	stored := map[string]int{}
	for n, node := range c.Nodes {
		stored[n] = node.Store().Stats().Keys
	}
	return map[string]any{
		"replication":       2,
		"keys":              3000,
		"replicas_first_10": owners,
		"primary_counts":    primaries,
		"stored_per_node":   stored,
	}
}

// Failover writes 300 keys, then reads them all with b down, then with b
// and c down, and finally writes with b down and brings it back.
func Failover() map[string]any {
	c := NewCluster(1000, nil)
	keys := make([]string, 300)
	for i := range keys {
		keys[i] = fmt.Sprintf("key-%d", i)
		_ = c.Client.Set(keys[i], "v"+keys[i], 0)
	}
	readAll := func() map[string]int {
		before := c.Client.Stats()
		hits, errs := 0, 0
		for _, k := range keys {
			_, ok, err := c.Client.Get(k)
			if err != nil {
				errs++
			} else if ok {
				hits++
			}
		}
		after := c.Client.Stats()
		return map[string]int{"hits": hits, "errors": errs, "failovers": after.Failovers - before.Failovers}
	}
	bothBC := 0
	for _, k := range keys {
		o := c.Client.Owners(k)
		if (o[0] == "b" || o[0] == "c") && (o[1] == "b" || o[1] == "c") {
			bothBC++
		}
	}
	healthy := readAll()
	c.Nodes["b"].SetDown(true)
	bDown := readAll()
	c.Nodes["c"].SetDown(true)
	bcDown := readAll()
	c.Nodes["c"].SetDown(false)
	// Writes while b is down reach only the other replica.
	before := c.Client.Stats()
	for _, k := range keys[:100] {
		_ = c.Client.Set(k, "new", 0)
	}
	partial := c.Client.Stats().PartialWrites - before.PartialWrites
	c.Nodes["b"].SetDown(false)
	// b is back with its old data: for keys whose primary is b, a read now
	// returns b's stale copy. This is the price of W=1 without hinted
	// handoff or read repair, and why caches keep TTLs short.
	stale := 0
	for _, k := range keys[:100] {
		if v, _, _ := c.Client.Get(k); v != "new" {
			stale++
		}
	}
	return map[string]any{
		"keys":                           len(keys),
		"keys_with_both_replicas_on_b_c": bothBC,
		"read_all_healthy":               healthy,
		"read_all_b_down":                bDown,
		"read_all_b_and_c_down":          bcDown,
		"writes_while_b_down":            100,
		"partial_writes_while_b_down":    partial,
		"stale_reads_after_b_returns":    stale,
	}
}

// NearCache follows a hot key through a near-cache client (A) while a
// second client (B) updates it, then measures how many reads of the hot
// key reach its owner node with and without the near cache.
func NearCache() map[string]any {
	near := &dcache.NearConfig{Capacity: 4, HotAfter: 3, RevalidateAfter: 5 * time.Second}
	c := NewCluster(100, nil)
	versions := dcache.NewCounter(100)
	a := c.NewClient(near, versions)
	b := c.NewClient(nil, versions)
	_ = b.Set("hot", "v1", 0)

	type event struct {
		AtMs   int    `json:"at_ms"`
		Who    string `json:"who"`
		Op     string `json:"op"`
		Value  string `json:"value"`
		Source string `json:"source"`
	}
	var events []event
	at := 0
	read := func(ms int) {
		c.Clock.Advance(time.Duration(ms-at) * time.Millisecond)
		at = ms
		before := a.Stats()
		v, _, _ := a.Get("hot")
		after := a.Stats()
		src := "cluster"
		switch {
		case after.NearHits > before.NearHits:
			src = "near cache"
		case after.NotModified > before.NotModified:
			src = "revalidated: 304 not modified"
		case after.Revalidations > before.Revalidations:
			src = "revalidated: new version"
		}
		events = append(events, event{ms, "A", "get hot", v, src})
	}
	write := func(ms int, v string) {
		c.Clock.Advance(time.Duration(ms-at) * time.Millisecond)
		at = ms
		_ = b.Set("hot", v, 0)
		events = append(events, event{ms, "B", "set hot", v, "cluster"})
	}
	read(0)
	read(100)
	read(200) // third read: hot, now kept locally
	read(300)
	read(1000)
	write(2000, "v2")
	read(3000)  // still v1 from the near cache: bounded staleness
	read(5200)  // 5 s after it was cached: revalidate, new version
	read(5300)  // fresh again
	read(10300) // revalidate: unchanged, 304
	read(10400)

	// Load on the owner: 100 reads of one key, 100 ms apart.
	ownerReads := func(cfg *dcache.NearConfig) int {
		cl := NewCluster(100, nil)
		w := cl.NewClient(nil, dcache.NewCounter(0))
		r := cl.NewClient(cfg, dcache.NewCounter(1_000_000))
		_ = w.Set("hot", "x", 0)
		owner := cl.Nodes[r.Owners("hot")[0]]
		before := owner.Store().Stats()
		for i := 0; i < 100; i++ {
			_, _, _ = r.Get("hot")
			cl.Clock.Advance(100 * time.Millisecond)
		}
		after := owner.Store().Stats()
		return (after.Hits + after.Misses) - (before.Hits + before.Misses)
	}
	return map[string]any{
		"config":                map[string]any{"capacity": near.Capacity, "hot_after": near.HotAfter, "revalidate_after_ms": near.RevalidateAfter.Milliseconds()},
		"timeline":              events,
		"client_a_stats":        a.Stats(),
		"owner_reads_without":   ownerReads(nil),
		"owner_reads_with_near": ownerReads(near),
		"reads_of_hot_key":      100,
		"read_interval_ms":      100,
	}
}

// SkewedKeys returns n reads over keys key-0..key-(universe-1) where small
// indexes are much more popular (index = universe * u^3 for uniform u), a
// simple, reproducible stand-in for a Zipf-like workload.
func SkewedKeys(seed1, seed2 uint64, universe, n int) []string {
	r := rand.New(rand.NewPCG(seed1, seed2))
	out := make([]string, n)
	for i := range out {
		u := r.Float64()
		out[i] = fmt.Sprintf("key-%d", int(float64(universe)*u*u*u))
	}
	return out
}

// CacheAside reads 2,000 skewed keys over 200 rows through cache-aside
// with three cache sizes, and once with no cache at all.
func CacheAside() map[string]any {
	const universe, reads = 200, 2000
	const dbLatency = 5 * time.Millisecond
	workload := SkewedKeys(42, 7, universe, reads)
	data := map[string]string{}
	for i := 0; i < universe; i++ {
		data[fmt.Sprintf("key-%d", i)] = fmt.Sprintf("row-%d", i)
	}
	rows := []map[string]any{}
	for _, capacity := range []int{5, 20, 100} {
		c := NewCluster(capacity, nil)
		db := dcache.NewSlowDB(data, dbLatency, c.Clock.Advance)
		aside := dcache.NewCacheAside(c.Client, db, time.Minute)
		start := c.Clock.Now()
		for _, k := range workload {
			_, _ = aside.Get(k)
		}
		st := aside.Stats()
		rows = append(rows, map[string]any{
			"node_capacity": capacity,
			"hits":          st.Hits,
			"misses":        st.Misses,
			"hit_permille":  st.HitPermille,
			"db_reads":      db.Reads(),
			"db_time_ms":    c.Clock.Now().Sub(start).Milliseconds(),
		})
	}
	distinct := map[string]bool{}
	for _, k := range workload {
		distinct[k] = true
	}
	return map[string]any{
		"rows_in_db":          universe,
		"reads":               reads,
		"distinct_keys_read":  len(distinct),
		"db_latency_ms":       dbLatency.Milliseconds(),
		"nodes":               3,
		"replication":         2,
		"ttl_ms":              60000,
		"no_cache_db_time_ms": int64(reads) * dbLatency.Milliseconds(),
		"with_cache":          rows,
	}
}
