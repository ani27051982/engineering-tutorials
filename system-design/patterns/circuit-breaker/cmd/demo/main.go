// Command demo walks through every worked example of the lesson and prints
// what happens, then runs the HTTP service against its fake downstream on
// loopback and breaks the downstream on purpose.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples run on a virtual clock and are the same scripts as the
// golden files in tests/regression/golden, so the output never changes. The
// HTTP part uses a virtual clock for the breakers too, and checks itself:
// it exits with status 1 if the service does not behave as described.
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
	"strings"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
	"tutorials/system-design/patterns/circuit-breaker/internal/scenarios"
	"tutorials/system-design/patterns/circuit-breaker/internal/sim"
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

func run() error {
	stateMachine()
	windows()
	partitioning()
	fallbacks()
	sharedVsLocal()
	outlier()
	return httpWalkthrough()
}

// outcome formats a scenarios.FleetOutcome viewed as JSON.
func outcome(v any) string {
	m := v.(map[string]any)
	return fmt.Sprintf("ok %4.0f, failed %3.0f, rejected %3.0f (of which the path was healthy: %3.0f)",
		m["ok"], m["failed"], m["rejected"], m["rejected_but_path_was_healthy"])
}

// counts formats a map of outcome counts in a stable order.
func counts(v any) string {
	m := v.(map[string]any)
	var parts []string
	for _, k := range sim.SortedKeys(m) {
		parts = append(parts, fmt.Sprintf("%s %v", k, m[k]))
	}
	return strings.Join(parts, ", ")
}

func header(n int, title string) {
	fmt.Printf("\n== %d. %s\n", n, title)
}

func stateMachine() {
	g := view(scenarios.StateMachine())
	header(1, "state machine ("+g["config"].(string)+")")
	for _, s := range g["steps"].([]any) {
		st := s.(map[string]any)
		extra := ""
		if ra, ok := st["retry_after_ms"]; ok {
			extra = fmt.Sprintf(", retry after %v ms", ra)
		}
		fmt.Printf("  t=%5.2fs %-46s %-16s -> %s%s\n", st["at_s"], st["action"], st["result"], st["state"], extra)
	}
	for _, t := range g["transitions"].([]any) {
		tr := t.(map[string]any)
		open := ""
		if d, ok := tr["open_for_ms"]; ok {
			open = fmt.Sprintf(" for %v ms", d)
		}
		fmt.Printf("  transition t=%.2fs %s -> %s (%s)%s\n", tr["at_s"], tr["from"], tr["to"], tr["reason"], open)
	}
}

func windows() {
	g := view(scenarios.SlidingWindows())
	header(2, "count window (last 20 calls) versus time window (10 x 1 s)")
	low := g["low_traffic"].(map[string]any)
	fmt.Println("  low traffic:", low["traffic"])
	for _, r := range low["rows"].([]any) {
		row := r.(map[string]any)
		fmt.Printf("    t=%4.0fs  count window %2.0f calls, %6.2f%% failed   time window %2.0f calls, %6.2f%% failed\n",
			row["at_s"], row["count_window_calls"], row["count_window_failure_pct"], row["time_window_calls"], row["time_window_failure_pct"])
	}
	high := g["high_traffic"].(map[string]any)
	fmt.Println("  high traffic:", high["traffic"])
	fmt.Printf("    count window (last 50) opens %.3f s after the outage starts, time window (10 s) after %.3f s\n",
		high["count_window_last_50_opens_after_s"], high["time_window_10s_opens_after_s"])
}

func partitioning() {
	g := view(scenarios.PerEndpointVsPerHost())
	header(3, "per-endpoint versus per-host breakers")
	iso := g["isolation"].(map[string]any)
	fmt.Println("  ", iso["traffic"])
	for _, scope := range []string{"per_host", "per_endpoint"} {
		s := iso[scope].(map[string]any)
		calls := s["calls"].(map[string]any)
		fmt.Printf("    %-12s %d breaker(s): /search %s; /profile %s\n", scope, len(s["breakers"].([]any)), counts(calls["/search"]), counts(calls["/profile"]))
	}
	sk := g["skew"].(map[string]any)
	fmt.Printf("   skew (%s):\n    first rejected call at (s): %s; failed calls before the breaker opened: %s\n", sk["traffic"], counts(sk["first_rejection_at_s"]), counts(sk["failed_calls_before_open"]))
	rt := g["route_templates"].(map[string]any)
	fmt.Printf("   %s: %v breakers keyed by raw path, %v keyed by route %s\n", rt["paths"], rt["breakers_keyed_by_raw_path"], rt["breakers_keyed_by_route"], rt["route"])
}

func fallbacks() {
	g := view(scenarios.Fallbacks())
	header(4, fmt.Sprintf("fallbacks (cache refuses values older than %v s)", g["max_stale_s"]))
	for _, r := range g["rows"].([]any) {
		row := r.(map[string]any)
		age := ""
		if a, ok := row["age_s"]; ok {
			age = fmt.Sprintf(" (age %v s)", a)
		}
		fmt.Printf("  t=%3.0fs %-22s %-8s %s%s  [%s]\n", row["at_s"], row["route"], row["source"], row["value"], age, row["note"])
	}
}

func sharedVsLocal() {
	g := view(scenarios.SharedVsLocal())
	header(5, "one breaker per client instance versus one shared breaker")
	fmt.Println("  ", g["traffic"])
	for _, c := range []string{"one_bad_path", "dependency_down"} {
		m := g[c].(map[string]any)
		for _, k := range sim.SortedKeys(m) {
			fmt.Printf("    %-16s %-28s %s\n", c, k, outcome(m[k]))
		}
	}
}

func outlier() {
	g := view(scenarios.OutlierEjection())
	header(6, "outlier ejection at the load balancer versus a client breaker")
	fmt.Println("  ", g["traffic"])
	for _, k := range []string{"client_breaker_threshold_50", "client_breaker_threshold_20", "load_balancer_outlier_ejection"} {
		fmt.Printf("    %-31s %s\n", k, outcome(g[k]))
	}
	fmt.Printf("    host-3 ejected at %v s (%s)\n", g["ejected_at_s"], g["ejection_rule"])
}

// httpWalkthrough runs the real service and checks what it answers.
func httpWalkthrough() error {
	header(7, "the HTTP service against its fake downstream (loopback, virtual clock for the breakers)")
	clock := cb.NewManualClock(cb.Epoch)
	down := cb.NewDownstream(2 * time.Second)
	ds := httptest.NewServer(down.Handler())
	defer ds.Close()
	svc, err := cb.NewService(cb.ServiceConfig{DownstreamURL: ds.URL, Scope: cb.PerEndpoint, Breaker: cb.DefaultConfig(""), Clock: clock, Timeout: time.Second})
	if err != nil {
		return err
	}
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	get := func(path string) (int, string, string, error) {
		resp, err := http.Get(front.URL + path)
		if err != nil {
			return 0, "", "", err
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, resp.Header.Get("X-Fallback"), strings.TrimSpace(string(body)), nil
	}
	expect := func(path string, wantCode int, wantSource string) error {
		code, src, body, err := get(path)
		if err != nil {
			return err
		}
		fmt.Printf("  GET %-15s %d %-8s %s\n", path, code, src, strings.ReplaceAll(body, strings.TrimPrefix(ds.URL, "http://"), "<downstream>"))
		if code != wantCode || src != wantSource {
			return fmt.Errorf("GET %s: got %d %s, want %d %s", path, code, src, wantCode, wantSource)
		}
		return nil
	}
	if err := expect("/price/sku-1", 200, "primary"); err != nil {
		return err
	}
	_ = down.SetMode("price", cb.ModeFail)
	fmt.Println("  downstream /price now answers 503; 25 requests later:")
	for i := 0; i < 25; i++ {
		if _, _, _, err := get("/price/sku-1"); err != nil {
			return err
		}
	}
	before := down.Calls("price")
	if err := expect("/price/sku-1", 200, "cache"); err != nil {
		return err
	}
	if err := expect("/price/sku-7", 503, "none"); err != nil {
		return err
	}
	if err := expect("/stock/sku-1", 200, "primary"); err != nil {
		return err
	}
	if down.Calls("price") != before {
		return fmt.Errorf("the open breaker still let calls through")
	}
	fmt.Printf("  the open breaker sent nothing to /price (still %d calls); /stock has its own breaker and is untouched\n", before)
	_ = down.SetMode("price", cb.ModeOK)
	clock.Advance(1100 * time.Millisecond)
	fmt.Println("  downstream healthy again and 1.1 s later (virtual): 3 probes close the breaker")
	for i := 0; i < 3; i++ {
		if err := expect("/price/sku-1", 200, "primary"); err != nil {
			return err
		}
	}
	for _, s := range svc.Breakers().Snapshots() {
		fmt.Printf("  breaker %-40s %-9s opens=%d rejected=%d\n", s.Name[strings.Index(s.Name, " ")+1:], s.State, s.Counters.Opens, s.Counters.Rejected)
	}
	if st := svc.Breakers().Snapshots()[0].State; st != cb.Closed {
		return fmt.Errorf("price breaker is %s, want closed", st)
	}
	fmt.Println("  OK")
	return nil
}
