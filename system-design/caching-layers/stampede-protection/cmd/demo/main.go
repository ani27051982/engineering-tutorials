// Command demo walks through every worked example of the lesson and prints
// what happens, then runs the HTTP service on loopback and reproduces a
// stampede in each mode.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples run on a virtual clock and are the same scripts as the
// golden files in tests/regression/golden, so the output never changes. The
// HTTP part uses a manual clock for the TTLs and holds the fake database at
// a gate until every request of a burst has arrived, so the counts are
// exact; it checks itself and exits with status 1 if the service does not
// behave as described.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"sort"
	"strings"
	"sync"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
	"tutorials/system-design/caching-layers/stampede-protection/internal/scenarios"
	"tutorials/system-design/caching-layers/stampede-protection/internal/sim"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
}

// view turns a scenario result into generic JSON values for printing.
func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func list(v any) []map[string]any {
	var out []map[string]any
	for _, x := range v.([]any) {
		out = append(out, x.(map[string]any))
	}
	return out
}

func run() error {
	reproduced()
	leases()
	staleWhileRevalidate()
	xfetch()
	jitterAndHotKeys()
	warmUp()
	return httpWalkthrough()
}

func reproduced() {
	g := view(scenarios.StampedeReproduced())
	fmt.Println("== 1. The stampede, reproduced")
	fmt.Println(g["setup"])
	for _, m := range list(g["modes"]) {
		fmt.Printf("  %-13s db queries %3.0f, waited %3.0f, stale answers %3.0f, p50 %5.1f ms, max %5.1f ms, answers %v\n",
			m["mode"], m["db_queries"], m["waited_for_recompute"], m["stale_answers"], m["p50_ms"], m["max_ms"], m["answers"])
	}
	fmt.Println()
}

func leases() {
	g := view(scenarios.LeaseFencing())
	fmt.Println("== 2. Leases: a crashed holder, a paused holder and fencing tokens")
	fmt.Println(g["setup"])
	for _, s := range list(g["steps"]) {
		fmt.Printf("  t=%4.1fs %-7s %-58s %s\n", s["at_s"], s["who"], s["action"], s["result"])
	}
	fmt.Println("  cache at the end:", g["cache_at_end"], "; without the guards:", g["cache_at_end_without_guards"])
	fmt.Println()
}

func staleWhileRevalidate() {
	g := view(scenarios.StaleWhileRevalidate())
	fmt.Println("== 3. Stale-while-revalidate and stale-if-error")
	fmt.Println(g["setup"])
	for _, r := range list(g["rows"]) {
		refresh := ""
		if r["refresh"] != nil {
			refresh = " [" + r["refresh"].(string) + "]"
		}
		fmt.Printf("  t=%5.1fs %-10s %-40v age %5.1f s%s  (%s)\n", r["at_s"], r["answer"], r["value"], r["age_s"], refresh, r["note"])
	}
	fmt.Println()
}

func xfetch() {
	g := view(scenarios.XFetchBeta())
	fmt.Println("== 4. XFetch: probabilistic early recompute")
	fmt.Println(g["setup"])
	for _, r := range list(g["cycles"]) {
		fmt.Printf("  %5.0f req/s, beta %.1f: %4.2f recomputes per cycle, %5.1f%% before expiry, %5.0f ms early on average, %3.0f requests found it expired\n",
			r["rate_per_s"], r["beta"], r["recomputes_per_cycle"], r["refreshed_before_expiry_pct"], r["mean_lead_ms"],
			r["requests_that_found_it_expired"])
	}
	fmt.Println()
}

func jitterAndHotKeys() {
	g := view(scenarios.JitterAndHotKeys())
	fmt.Println("== 5. TTL jitter and hot keys")
	fmt.Println(g["jitter_setup"])
	for _, r := range list(g["jitter"]) {
		fmt.Printf("  jitter %2.0f%%: expiries from %6.3f s to %6.3f s, busiest second %4.0f keys, busiest 100 ms %4.0f keys\n",
			r["jitter_pct"], r["first_expiry_s"], r["last_expiry_s"], r["keys_expiring_in_busiest_second"], r["keys_expiring_in_busiest_100ms"])
	}
	h := g["hot_keys"].(map[string]any)
	fmt.Println(h["setup"])
	fmt.Printf("  true top 10 found: %v, true top 50 found: %v; the hottest key gets %v of requests, the top 100 %v\n",
		h["true_top10_found"], h["true_top50_found"], h["hottest_key_share"], h["requests_to_top_100"])
	fmt.Println()
}

func warmUp() {
	g := view(scenarios.WarmUp())
	fmt.Println("== 6. Warming a cold cluster")
	fmt.Println(g["setup"])
	for _, r := range list(g["runs"]) {
		fmt.Printf("  %-58s db queries/s by second %v, peak %v/s, max queue %v, p99 %v ms\n", r["name"], r["db_qps_per_second"],
			r["peak_db_qps"], r["max_db_queue"], r["p99_ms"])
	}
	fmt.Println()
}

// ---------------------------------------------------------------------------
// The HTTP walkthrough.

type walk struct {
	svc   *sp.Service
	clock *sp.ManualClock
	db    *sp.DB
	url   string
}

func (w *walk) get(path string) (sp.Item, error) {
	resp, err := http.Get(w.url + path)
	if err != nil {
		return sp.Item{}, err
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != http.StatusOK {
		return sp.Item{}, fmt.Errorf("GET %s: %d %s", path, resp.StatusCode, data)
	}
	var it sp.Item
	return it, json.Unmarshal(data, &it)
}

func (w *walk) metric(name, filter string) float64 {
	resp, err := http.Get(w.url + "/metrics")
	if err != nil {
		return -1
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return sim.SumMetricWhere(string(data), name, filter)
}

// until polls cond for up to 5 s.
func until(what string, cond func() bool) error {
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return nil
		}
		time.Sleep(2 * time.Millisecond)
	}
	return fmt.Errorf("timed out waiting for %s", what)
}

// burst expires the key, holds the database, sends n requests spread over
// the instances, waits until they are all where the mode puts them, then
// lets the database answer.
func (w *walk) burst(mode string, n int, wantQueries int) (map[string]int, error) {
	key := "item-1"
	if _, err := w.get("/items/" + key + "?mode=" + mode); err != nil { // make sure it is cached in this mode
		return nil, err
	}
	w.svc.Close()
	w.svc.Store().Expire(key, w.clock.Now())
	before := w.db.Queries()
	release := w.db.Hold()
	defer release()
	var mu sync.Mutex
	var wg sync.WaitGroup
	sources := map[string]int{}
	var firstErr error
	answered := 0
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			it, err := w.get(fmt.Sprintf("/items/%s?mode=%s&instance=%d", key, mode, i%4))
			mu.Lock()
			defer mu.Unlock()
			answered++
			if err != nil && firstErr == nil {
				firstErr = err
			}
			sources[it.Source]++
		}(i)
	}
	stale := mode == sp.ModeStale || mode == sp.ModeAll
	err := until(fmt.Sprintf("%s: %d database reads in flight", mode, wantQueries), func() bool {
		if w.db.Inflight() != wantQueries {
			return false
		}
		if stale {
			mu.Lock()
			defer mu.Unlock()
			return answered == n // stale answers do not wait for the database
		}
		waiting := w.metric("cache_waiters", `kind="singleflight"`) + w.metric("cache_waiters", `kind="lease"`)
		return int(waiting)+wantQueries >= n || mode == sp.ModeNone
	})
	release()
	wg.Wait()
	w.svc.Close()
	if err != nil {
		return nil, err
	}
	if firstErr != nil {
		return nil, firstErr
	}
	if got := int(w.db.Queries() - before); got != wantQueries {
		return nil, fmt.Errorf("%s: %d database reads, want %d", mode, got, wantQueries)
	}
	return sources, nil
}

func httpWalkthrough() error {
	fmt.Println("== HTTP walkthrough: 4 app instances, a manual clock for TTLs, the database held at a gate")
	clock := sp.NewManualClock(sp.Epoch)
	db := sp.NewDB(time.Millisecond)
	svc, err := sp.NewService(sp.ServiceConfig{Instances: 4, Clock: clock, DB: db, DBLatency: time.Millisecond,
		LeaseRetry: 2 * time.Millisecond})
	if err != nil {
		return err
	}
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	w := &walk{svc: svc, clock: clock, db: db, url: srv.URL}

	cases := []struct {
		mode    string
		queries int
		why     string
	}{
		{sp.ModeNone, 20, "every request recomputes"},
		{sp.ModeSingleFlight, 4, "one recompute per app instance"},
		{sp.ModeLease, 1, "one recompute in the whole fleet"},
		{sp.ModeStale, 4, "everyone gets the old value at once; one background refresh per instance"},
		{sp.ModeAll, 1, "old value at once; one background refresh in the fleet"},
	}
	for _, c := range cases {
		src, err := w.burst(c.mode, 20, c.queries)
		if err != nil {
			return err
		}
		keys := make([]string, 0, len(src))
		for k, v := range src {
			keys = append(keys, fmt.Sprintf("%s=%d", k, v))
		}
		sort.Strings(keys)
		reads := "reads"
		if c.queries == 1 {
			reads = "read "
		}
		fmt.Printf("  20 requests on an expired key, mode %-12s -> %2d database %s (%s); answers %s\n", c.mode, c.queries, reads, c.why,
			strings.Join(keys, " "))
	}

	// A write invalidates the key; the next read loads the new version.
	if _, err := http.Post(srv.URL+"/admin/write?key=item-1", "text/plain", nil); err != nil {
		return err
	}
	it, err := w.get("/items/item-1?mode=lease")
	if err != nil {
		return err
	}
	if it.Version != 2 || it.Source != "recomputed" {
		return fmt.Errorf("after the write: got version %d from %s, want version 2 recomputed", it.Version, it.Source)
	}
	fmt.Printf("  POST /admin/write?key=item-1 -> next read is %s, version %d\n", it.Source, it.Version)

	// The database fails after the soft TTL: an entry written with a stale
	// window is still served (stale-if-error) instead of a 503.
	if _, err := http.Post(srv.URL+"/admin/write?key=item-2", "text/plain", nil); err != nil {
		return err
	}
	if _, err := w.get("/items/item-2?mode=stale"); err != nil { // cached with a 30 s stale window
		return err
	}
	w.clock.Advance(31 * time.Second) // past its soft TTL, inside its hard TTL
	db.SetFailing(true)
	it, err = w.get("/items/item-2?mode=lease")
	svc.Close()
	db.SetFailing(false)
	if err != nil {
		return err
	}
	if it.Source != "stale_if_error" {
		return fmt.Errorf("database down: answered from %s, want stale_if_error", it.Source)
	}
	fmt.Printf("  database down after the soft TTL -> answered %s with version %d instead of a 503\n", it.Source, it.Version)

	fmt.Println("  /metrics after the walkthrough:")
	resp, err := http.Get(srv.URL + "/metrics")
	if err != nil {
		return err
	}
	data, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	for _, line := range strings.Split(string(data), "\n") {
		for _, p := range []string{"cache_recomputes_total{", "cache_waiters_total{", `lease_requests_total{result="granted"`,
			`lease_requests_total{result="busy"`, "db_queries_total{"} {
			if strings.HasPrefix(line, p) {
				fmt.Println("    " + line)
			}
		}
	}
	if sim.SumMetricWhere(string(data), "cache_recomputes_total", "") != float64(db.Queries())-sim.SumMetricWhere(string(data), "db_queries_total", `result="error"`) {
		return fmt.Errorf("recomputes in /metrics do not match the database's count")
	}
	fmt.Println("OK: the HTTP service behaved as described")
	return nil
}
