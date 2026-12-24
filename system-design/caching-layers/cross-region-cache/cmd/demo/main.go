// Command demo walks through every worked example of the lesson and prints
// what happens, then uses the real HTTP service on loopback: a write in one
// region, reads in the others, the marker node lost, a region cut off.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples are the same scripts as the golden files. The HTTP part runs
// on a manual clock, so the output never changes; it checks itself and
// exits with status 1 if the service does not behave as described.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/scenarios"
)

// exit is os.Exit, replaced by a test that checks the failure path.
var exit = os.Exit

func main() {
	examples()
	fmt.Println("== 6. The same over HTTP")
	if err := walkthrough(httpSteps()); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		exit(1)
	}
}

func title(n int, name string, setup any) {
	fmt.Printf("== %d. %s\n%s\n", n, name, setup)
}

func trace(steps []scenarios.Step) {
	for _, s := range steps {
		old := ""
		if s.Stale {
			old = "   <- old value"
		}
		fmt.Printf("  t=%6.0f ms %-8s %-46s %s%s\n", s.AtMs, s.Where, s.Action, s.Result, old)
	}
}

func traces(ts []scenarios.Trace) {
	for _, t := range ts {
		fmt.Printf(" %s: last old answer at %g ms\n", t.Name, t.StaleUntilMs)
		trace(t.Steps)
	}
}

func examples() {
	g := scenarios.StaleRefill()
	title(1, "The stale refill", g["setup"])
	traces(g["runs"].([]scenarios.Trace))

	g = scenarios.InvalidationOrder()
	title(2, "The delete before, or with, the row change", g["setup"])
	traces(g["runs"].([]scenarios.Trace))

	g = scenarios.RemoteMarker()
	title(3, "Remote markers", g["setup"])
	trace(g["steps"].([]scenarios.Step))
	fmt.Println(g["two_writers_setup"])
	traces(g["two_writers"].([]scenarios.Trace))

	g = scenarios.FreshnessToken()
	title(4, "Freshness tokens", g["setup"])
	trace(g["steps"].([]scenarios.Step))
	short := g["short_lag"].(map[string]any)
	fmt.Println(short["setup"])
	trace(short["steps"].([]scenarios.Step))
	bogus := g["bogus_token"].(map[string]any)
	trace(bogus["steps"].([]scenarios.Step))
	fmt.Printf("  token sent %v, token returned %v\n", bogus["token_sent"], bogus["token_returned"])

	g = scenarios.ColdRegionWarmup()
	title(5, "Warming a cold region from a warm one", g["setup"])
	for _, r := range g["runs"].([]map[string]any) {
		fmt.Printf("  %-24s eu-west's delete after %4g ms, read at %4g ms: copy %s, ap-south caches version %v, wrong for %g s\n",
			r["name"], r["eu_west_delete_after_ms"], r["read_at_ms"], r["copy_from_eu_west"], r["cached_version"], r["wrong_for_s"])
	}
	fmt.Println(g["sweep_setup"])
	for _, r := range g["sweep"].([]map[string]any) {
		fmt.Printf("  %-15s wrong entries %5d, old copies refused %5d, good copies refused %5d\n",
			r["guard"], r["wrong_entries"], r["refused_old"], r["refused_good"])
	}
}

// step is one request of the HTTP walkthrough, or a jump of the clock.
type step struct {
	method, path, body string
	useToken           bool
	advance            time.Duration
	want, say          string
}

func httpSteps() []step {
	const eu, ap = "/regions/eu-west/items/item-1", "/regions/ap-south/items/item-1"
	return []step{
		{method: "GET", path: ap, want: `"source":"local"`, say: "ap-south caches the old value"},
		{method: "PUT", path: eu, body: "v2", want: `"token":3`, say: "a user writes from eu-west and gets token 3"},
		{method: "GET", path: eu, want: `"source":"main","why":"marker"`, say: "a read in eu-west without the token: the marker sends it to us-east"},
		{method: "GET", path: ap, want: `"stale":true`, say: "a read in ap-south without the token: old value, no marker there"},
		{method: "GET", path: ap, useToken: true, want: `"source":"main","why":"token"`, say: "the writer in ap-south: the token sends the read to us-east"},
		{method: "POST", path: "/admin/lose-markers?region=eu-west", want: "lost 1 markers", say: "the marker node of eu-west dies"},
		{method: "POST", path: "/admin/flush?region=eu-west", want: "flushed 1 entries", say: "and its cache entries with it"},
		{method: "GET", path: eu, want: `"stale":true`, say: "eu-west without a marker: the old value from the replica"},
		{method: "GET", path: eu, useToken: true, want: `"stale":false`, say: "the writer's token still gets the new one"},
		{advance: 3 * time.Second, say: "3 s pass: the change has reached every region"},
		{method: "GET", path: eu, want: `"source":"cache"`, say: "eu-west still caches what it read from us-east: the delete was not newer"},
		{method: "POST", path: "/admin/link?region=eu-west&down=true", want: "updated", say: "eu-west loses its link to us-east"},
		{method: "PUT", path: eu, body: "v3", want: "cannot be reached", say: "a write is refused"},
		{method: "GET", path: eu, want: `"source":"cache"`, say: "reads go on from the cache"},
	}
}

// defaultMode is the mode of the walkthrough's requests; a test sets a bad one.
var defaultMode = cr.ModeBoth

// walkthrough sends the steps to the real service and checks every answer.
func walkthrough(steps []step) error {
	clock := cr.NewManualClock(cr.Epoch)
	var svc *cr.Service
	svc, err := cr.NewService(cr.ServiceConfig{Mode: defaultMode, Clock: clock, Items: 2, Sleep: func(_ context.Context, d time.Duration) {
		clock.Advance(d)
		svc.Pump()
	}})
	if err != nil {
		return err
	}
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	token := ""
	for _, st := range steps {
		if st.advance > 0 {
			clock.Advance(st.advance)
			svc.Pump()
			fmt.Printf("  %s\n", st.say)
			continue
		}
		req, err := http.NewRequest(st.method, front.URL+st.path, strings.NewReader(st.body))
		if err != nil {
			return err
		}
		if st.useToken {
			req.Header.Set("X-Freshness-Token", token)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			return err
		}
		data, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		text := strings.TrimSpace(string(data))
		if !strings.Contains(text, st.want) {
			return fmt.Errorf("%s %s: answered %d %s, want %s", st.method, st.path, resp.StatusCode, text, st.want)
		}
		if st.method == "PUT" && resp.StatusCode == http.StatusOK {
			token = resp.Header.Get("X-Freshness-Token")
		}
		var a cr.Answer
		if json.Unmarshal(data, &a) == nil && a.Source != "" {
			text = fmt.Sprintf("version %d from %s", a.Version, a.Source)
		}
		fmt.Printf("  %-4s %-40s -> %s\n       %s\n", st.method, st.path, text, st.say)
	}
	return nil
}
