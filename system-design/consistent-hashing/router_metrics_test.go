// Unit tests for the router's observability: GET /metrics, the ring
// version header and the stale-view counter, request ids in responses and
// JSON log lines, GET /hotkeys, weighted and zoned nodes, zone-aware routes.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestRouterMetricsCountRequestsAndLookups(t *testing.T) {
	rt := NewRouter(NewRing(160, "a", "b", "c"), 2)
	for i := 0; i < 10; i++ {
		call(t, rt, "GET", "/route/user-42", "")
	}
	call(t, rt, "GET", "/route/k?replicas=9", "")
	call(t, rt, "POST", "/nodes", `{"name":"d"}`)
	call(t, rt, "DELETE", "/nodes/a", "")
	code, body := call(t, rt, "GET", "/metrics", "")
	if code != 200 {
		t.Fatal(code)
	}
	owner, _ := NewRing(160, "a", "b", "c").Get("user-42")
	for _, line := range []string{
		`chash_http_requests_total{handler="route",code="200"} 10`,
		`chash_http_requests_total{handler="route",code="400"} 1`,
		`chash_http_requests_total{handler="nodes_add",code="201"} 1`,
		`chash_http_requests_total{handler="nodes_remove",code="204"} 1`,
		`chash_route_lookups_total{node="` + owner + `"} 10`,
		`chash_membership_changes_total{op="add"} 1`,
		`chash_membership_changes_total{op="remove"} 1`,
		`chash_http_request_duration_seconds_count 13`,
		`chash_ring_version 3`,
		`chash_ring_nodes 3`,
		`# TYPE chash_http_request_duration_seconds histogram`,
	} {
		if !strings.Contains(body, line+"\n") {
			t.Fatalf("missing %q in\n%s", line, body)
		}
	}
	if rt.Metrics().Duration.Quantile(0.99) <= 0 {
		t.Fatal("no latency recorded")
	}
}

func TestRouterVersionHeaderAndStaleViews(t *testing.T) {
	rt := NewRouter(NewRing(50, "a", "b"), 1)
	rec := httptest.NewRecorder()
	rt.ServeHTTP(rec, httptest.NewRequest("POST", "/nodes", strings.NewReader(`{"name":"c"}`)))
	if rec.Header().Get(RingVersionHeader) != "2" {
		t.Fatalf("after add: %q", rec.Header().Get(RingVersionHeader))
	}
	req := httptest.NewRequest("GET", "/route/k", nil)
	req.Header.Set(RingVersionHeader, "1") // a client that cached version 1
	rec = httptest.NewRecorder()
	rt.ServeHTTP(rec, req)
	if rec.Code != 200 || rec.Header().Get(RingVersionHeader) != "2" {
		t.Fatalf("%d %q", rec.Code, rec.Header().Get(RingVersionHeader))
	}
	if rt.Metrics().StaleViews.Value("route") != 1 {
		t.Fatal("stale view not counted")
	}
}

func TestRouterRequestIDsAndJSONLogs(t *testing.T) {
	var buf bytes.Buffer
	rt := NewRouterWith(NewRing(50, "a"), RouterConfig{Logger: slog.New(slog.NewJSONHandler(&buf, nil))})
	req := httptest.NewRequest("GET", "/route/k", nil)
	req.Header.Set("X-Request-Id", "trace-7")
	rec := httptest.NewRecorder()
	rt.ServeHTTP(rec, req)
	if rec.Header().Get("X-Request-Id") != "trace-7" {
		t.Fatalf("id not echoed: %v", rec.Header())
	}
	rec = httptest.NewRecorder()
	rt.ServeHTTP(rec, httptest.NewRequest("GET", "/nodes", nil))
	if rec.Header().Get("X-Request-Id") != "ch-00000001" {
		t.Fatalf("generated id %q", rec.Header().Get("X-Request-Id"))
	}
	lines := strings.Split(strings.TrimSpace(buf.String()), "\n")
	if len(lines) != 2 {
		t.Fatalf("%d log lines", len(lines))
	}
	var first map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &first); err != nil {
		t.Fatal(err)
	}
	if first["request_id"] != "trace-7" || first["handler"] != "route" || first["status"] != float64(200) || first["ring_version"] != float64(1) {
		t.Fatalf("log line %v", first)
	}
}

func TestRouterHotKeys(t *testing.T) {
	rt := NewRouterWith(NewRing(50, "a", "b"), RouterConfig{HotKeyCounters: 4})
	for i := 0; i < 50; i++ {
		call(t, rt, "GET", "/route/celebrity", "")
		call(t, rt, "GET", "/route/user-"+string(rune('a'+i%26)), "")
	}
	code, body := call(t, rt, "GET", "/hotkeys?n=1", "")
	var got HotKeysResponse
	if code != 200 || json.Unmarshal([]byte(body), &got) != nil || got.Lookups != 100 ||
		len(got.Top) != 1 || got.Top[0].Key != "celebrity" {
		t.Fatalf("%d %s", code, body)
	}
	if code, _ := call(t, rt, "GET", "/hotkeys?n=0", ""); code != 400 {
		t.Fatalf("n=0: %d", code)
	}
}

func TestRouterWeightsZonesAndSpread(t *testing.T) {
	rt := NewRouter(NewRing(50), 1)
	for _, b := range []string{
		`{"name":"a","zone":"z1"}`, `{"name":"b","zone":"z1","weight":2}`, `{"name":"c","zone":"z2"}`,
	} {
		if code, body := call(t, rt, "POST", "/nodes", b); code != 201 {
			t.Fatalf("%s: %d %s", b, code, body)
		}
	}
	if code, _ := call(t, rt, "POST", "/nodes", `{"name":"x","weight":99}`); code != 400 {
		t.Fatalf("weight 99: %d", code)
	}
	_, body := call(t, rt, "GET", "/nodes", "")
	var nodes NodesResponse
	_ = json.Unmarshal([]byte(body), &nodes)
	if nodes.Weights["b"] != 2 || len(nodes.Weights) != 1 || nodes.Zones["c"] != "z2" {
		t.Fatalf("%s", body)
	}
	for i := 0; i < 50; i++ {
		_, body := call(t, rt, "GET", "/route/k"+string(rune('a'+i%26))+"?replicas=2&spread=zone", "")
		var got RouteResponse
		_ = json.Unmarshal([]byte(body), &got)
		if len(got.Replicas) != 2 || (got.Replicas[0] != "c" && got.Replicas[1] != "c") {
			t.Fatalf("two zones but no copy in z2: %s", body)
		}
	}
	if code, _ := call(t, rt, "GET", "/route/k?replicas=3&spread=zone", ""); code != 400 {
		t.Fatalf("3 copies over 2 zones: %d", code)
	}
	if code, _ := call(t, rt, "GET", "/route/k?spread=planet", ""); code != 400 {
		t.Fatalf("bad spread: %d", code)
	}
}

// A client can rebuild the ring only if it learns the racks, too.
func TestRouterNodesShowRacks(t *testing.T) {
	rt := NewRouter(NewRing(10), 1)
	call(t, rt, "POST", "/nodes", `{"name":"a","rack":"r1"}`)
	_, body := call(t, rt, "GET", "/nodes", "")
	var nodes NodesResponse
	if _ = json.Unmarshal([]byte(body), &nodes); nodes.Racks["a"] != "r1" {
		t.Fatal(body)
	}
}

// The series of a removed node stayed at its last value for ever and pulled
// down the average that the load-balance alert divides by.
func TestRouterDropsTheLookupsOfARemovedNode(t *testing.T) {
	ring := NewRing(50, "a", "b")
	rt := NewRouter(ring, 1)
	for _, k := range keys(50) {
		call(t, rt, "GET", "/route/"+k, "")
	}
	if rt.Metrics().Lookups.Value("b") == 0 {
		t.Fatal("no lookup went to b")
	}
	call(t, rt, "DELETE", "/nodes/b", "")
	if v := rt.Metrics().Lookups.Value("b"); v != 0 {
		t.Fatalf("b still counts %v lookups", v)
	}
	// A lookup that found b just before the removal is counted after it.
	rt.Metrics().Lookups.Inc("b")
	_, body := call(t, rt, "GET", "/metrics", "")
	if strings.Contains(body, `chash_route_lookups_total{node="b"}`) || !strings.Contains(body, `chash_route_lookups_total{node="a"}`) {
		t.Fatal(body)
	}
}

func TestRouterReplacesALongRequestID(t *testing.T) {
	rt := NewRouter(NewRing(10, "a"), 1)
	req := httptest.NewRequest("GET", "/healthz", nil)
	req.Header.Set("X-Request-Id", strings.Repeat("x", maxRequestID+1))
	rec := httptest.NewRecorder()
	rt.ServeHTTP(rec, req)
	if got := rec.Header().Get("X-Request-Id"); got != "ch-00000001" {
		t.Fatalf("id %q", got)
	}
}

func TestRouterAnswers500WhenAHandlerPanics(t *testing.T) {
	var buf bytes.Buffer
	rt := NewRouterWith(NewRing(10, "a"), RouterConfig{Logger: slog.New(slog.NewJSONHandler(&buf, nil))})
	rec := httptest.NewRecorder()
	rt.observe("route", func(http.ResponseWriter, *http.Request) { panic("boom") })(rec, httptest.NewRequest("GET", "/route/k", nil))
	if rec.Code != 500 || !strings.Contains(rec.Body.String(), `"error":"internal error"`) {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	if rt.Metrics().Requests.Value("route", "500") != 1 || !strings.Contains(buf.String(), "boom") {
		t.Fatalf("not counted or not logged: %s", buf.String())
	}
}
