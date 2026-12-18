// Command demo prints every worked example of the lesson (deterministic,
// virtual clock, the same numbers as the golden files), then walks through
// the HTTP service on a random loopback port: a quorum write, a session
// read, a stale read from a delayed replica that the session token avoids,
// and a primary crash with automatic failover. It checks itself and exits
// with status 1 if anything is not as the lesson says.
//
//	go run ./cmd/demo     # or: make demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/scenarios"
)

var failures int

func check(ok bool, what string) {
	if !ok {
		failures++
		fmt.Println("  CHECK FAILED:", what)
	}
}

func main() {
	fmt.Println("== 1. Commit modes: latency, acks, and what survives a crash at the ack")
	cm := scenarios.CommitModes()
	for _, r := range cm["modes"].([]scenarios.ModeRow) {
		fmt.Printf("  %-9s needs %d ack(s): committed in %.2f ms with %d; primary killed at the ack -> on %s after failover: %v\n",
			r.Mode, r.AcksNeeded, r.LatencyMs, r.Acks, r.NewPrimary, r.SurvivesCrash)
		check(r.SurvivesCrash == (r.Mode != "async"), r.Mode+" durability at the ack")
	}
	for _, line := range cm["semisync_trace"].([]string) {
		fmt.Println("   ", line)
	}

	fmt.Println("\n== 2. Read anomalies (replica-2 applies 1 s late)")
	ra := scenarios.ReadAnomalies()
	for _, part := range []string{"read_your_writes", "monotonic_reads"} {
		fmt.Println("  " + strings.ReplaceAll(part, "_", " ") + ":")
		for _, pt := range ra[part].([]scenarios.PolicyTrace) {
			var reads []string
			for _, s := range pt.Reads {
				reads = append(reads, fmt.Sprintf("%s@%s", s.Value, s.Node))
			}
			fmt.Printf("    %-12s %-70s anomaly: %s\n", pt.Policy, strings.Join(reads, ", "), pt.Anomaly)
			check((pt.Policy == "any-replica") == (pt.Anomaly != "none"), pt.Policy+" anomaly")
		}
	}

	fmt.Println("\n== 3. A partitioned primary, with and without fencing")
	pp := scenarios.PartitionedPrimary()
	for _, r := range pp["rows"].([]scenarios.PartitionRow) {
		fmt.Printf("  %-9s fencing %-5v: old primary acked %3d (lost %3d, after the new one was up %3d), refused %3d, timed out %3d\n",
			r.Mode, r.Fencing, r.OldAcked, r.Lost, r.SplitBrain, r.OldRefused, r.OldTimedOut)
		check((r.SplitBrain > 0) == (!r.Fencing && r.Mode != "quorum"), "split brain only without fencing")
		check(r.Mode != "quorum" || r.Lost == 0, "quorum never loses an acknowledged write")
	}
	for _, line := range pp["trace_async"].([]string) {
		fmt.Println("   ", line)
	}

	fmt.Println("\n== 4. Catch-up after an outage (WAL kept: 4 MB)")
	for _, r := range scenarios.CatchUp()["rows"].([]scenarios.CatchUpRow) {
		fmt.Printf("  %-28s %-15s WAL %9d B, snapshot %9d B, caught up in %6.1f ms (primary kept %d B of WAL)\n",
			r.Case, r.Method, r.WALBytes, r.SnapshotBytes, r.CatchUpMs, r.PrimaryWALBytes)
	}

	fmt.Println("\n== 5. Cascading and cross-region replicas")
	cr := scenarios.CascadingRegions()
	for _, r := range cr["rows"].([]scenarios.RegionRow) {
		fmt.Printf("  %-42s cross-region %8d B, primary sent %8d B, p99 lag eu-1 %.1f ms, eu-3 %.1f ms\n",
			r.Topology, r.CrossRegionBytes, r.PrimaryOutBytes, r.LagMs["eu-1"], r.LagMs["eu-3"])
	}
	for _, q := range cr["quorum"].([]map[string]any) {
		fmt.Printf("  quorum with %s: commit p50 %.2f ms\n", q["replicas"], q["commit_p50_ms"])
	}

	fmt.Println("\n== 6. Partitioning: 4 shards of 1 primary + 2 replicas")
	pa := scenarios.Partitioning()
	b, _ := json.Marshal(pa["shards"])
	fmt.Printf("  shards: %s\n", b)
	fmt.Printf("  hot key %v (%.1f%% of traffic) on %v; adding shard-4 moved %v keys (%.1f%%), hash mod N would move %.1f%%\n",
		pa["hot_key"], pa["hot_key_share_pct"], pa["hot_key_shard"], pa["add_shard_moved_keys"], pa["add_shard_moved_pct"],
		pa["mod_n_would_move_pct"])

	fmt.Println("\n== HTTP walkthrough (real time, 127.0.0.1, random port)")
	walkthrough()
	if failures > 0 {
		fmt.Printf("\n%d check(s) failed\n", failures)
		os.Exit(1)
	}
	fmt.Println("\nOK: every example and the HTTP walkthrough behaved as described")
}

type answer struct {
	code   int
	header http.Header
	body   map[string]any
}

func do(method, url, body string, hdr map[string]string) answer {
	req, _ := http.NewRequest(method, url, strings.NewReader(body))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		check(false, err.Error())
		return answer{}
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	a := answer{code: resp.StatusCode, header: resp.Header}
	_ = json.Unmarshal(raw, &a.body)
	return a
}

func walkthrough() {
	svc := repl.NewService(repl.ServiceConfig{Replicas: 3, LeaseTTL: 500 * time.Millisecond, LagThreshold: 5 * time.Second})
	defer svc.Close()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		check(false, err.Error())
		return
	}
	srv := &http.Server{Handler: svc.Handler()}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	base := "http://" + ln.Addr().String()

	a := do("PUT", base+"/kv/cart:7?mode=quorum", "1 book", nil)
	token := a.header.Get("X-Session-LSN")
	fmt.Printf("  PUT /kv/cart:7?mode=quorum -> %d, LSN %v, %v acks, X-Session-LSN %s\n", a.code, a.body["lsn"], a.body["acks"], token)
	check(a.code == 200 && a.body["acks"].(float64) >= 2, "quorum write")

	do("POST", base+"/admin/delay?node=replica-2&apply_delay_ms=60000", "", nil)
	do("POST", base+"/admin/delay?node=replica-3&apply_delay_ms=60000", "", nil)
	a = do("PUT", base+"/kv/cart:7", "2 books", map[string]string{"X-Session-LSN": token})
	token = a.header.Get("X-Session-LSN")
	time.Sleep(20 * time.Millisecond)
	fmt.Printf("  replica-2 and replica-3 now apply 60 s late; PUT 2 books -> LSN %v\n", a.body["lsn"])
	stale := 0
	for i := 0; i < 3; i++ {
		g := do("GET", base+"/kv/cart:7?consistency=any", "", nil)
		fmt.Printf("  GET consistency=any     -> %-8v from %-9v stale %v\n", g.body["value"], g.body["node"], g.body["stale"])
		if g.body["stale"] == true {
			stale++
		}
	}
	check(stale >= 1, "a lag-blind read is stale")
	for i := 0; i < 3; i++ {
		g := do("GET", base+"/kv/cart:7?consistency=session", "", map[string]string{"X-Session-LSN": token})
		fmt.Printf("  GET consistency=session -> %-8v from %-9v (token %s)\n", g.body["value"], g.body["node"], token)
		check(g.body["value"] == "2 books", "session read sees its own write")
	}
	do("POST", base+"/admin/delay?node=replica-2&apply_delay_ms=0", "", nil)
	do("POST", base+"/admin/delay?node=replica-3&apply_delay_ms=0", "", nil)

	do("POST", base+"/admin/crash?node=primary", "", nil)
	fmt.Println("  POST /admin/crash?node=primary; writes are refused until the 500 ms lease runs out")
	start := time.Now()
	var w answer
	refused := 0
	for time.Since(start) < 5*time.Second {
		w = do("PUT", base+"/kv/cart:7", "3 books", nil)
		if w.code == 200 {
			break
		}
		refused++
		time.Sleep(20 * time.Millisecond)
	}
	fmt.Printf("  after %d refused attempt(s) (503, Retry-After), PUT -> %d on %v, epoch %v, %.0f ms after the crash\n",
		refused, w.code, w.body["node"], w.body["epoch"], float64(time.Since(start).Milliseconds()))
	check(w.code == 200 && w.body["epoch"].(float64) == 2, "write after failover")
	r := do("GET", base+"/replicas", "", nil)
	fmt.Printf("  GET /replicas -> primary %v, epoch %v\n", r.body["primary"], r.body["epoch"])
}
