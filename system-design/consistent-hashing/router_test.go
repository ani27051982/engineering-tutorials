// Unit tests for router.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func call(t *testing.T, h http.Handler, method, path, body string) (int, string) {
	t.Helper()
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(method, path, strings.NewReader(body)))
	return rec.Code, rec.Body.String()
}

func TestRouterRoutesWithDefaultAndExplicitReplicas(t *testing.T) {
	ring := NewRing(160, "a", "b", "c")
	rt := NewRouter(ring, 2)
	code, body := call(t, rt, "GET", "/route/user-42", "")
	if code != 200 {
		t.Fatalf("%d %s", code, body)
	}
	var got RouteResponse
	if err := json.Unmarshal([]byte(body), &got); err != nil {
		t.Fatal(err)
	}
	want, _ := ring.Replicas("user-42", 2)
	if got.Node != want[0] || len(got.Replicas) != 2 || got.Replicas[1] != want[1] || got.Hash != Hash32("user-42") {
		t.Fatalf("got %+v want %v", got, want)
	}
	if code, _ := call(t, rt, "GET", "/route/user-42?replicas=3", ""); code != 200 {
		t.Fatalf("3 replicas: %d", code)
	}
	for _, q := range []string{"0", "-1", "x"} {
		if code, _ := call(t, rt, "GET", "/route/k?replicas="+q, ""); code != 400 {
			t.Fatalf("replicas=%s: %d", q, code)
		}
	}
	if code, _ := call(t, rt, "GET", "/route/k?replicas=4", ""); code != 400 {
		t.Fatalf("too many replicas: %d", code)
	}
}

func TestRouterManagesNodes(t *testing.T) {
	rt := NewRouter(NewRing(10, "a"), 3)
	if code, body := call(t, rt, "POST", "/nodes", `{"name":"b"}`); code != 201 || !strings.Contains(body, `"b"`) {
		t.Fatalf("add: %d %s", code, body)
	}
	if code, _ := call(t, rt, "POST", "/nodes", `{"name":"b"}`); code != 409 {
		t.Fatalf("duplicate: %d", code)
	}
	for _, bad := range []string{`{}`, `not json`, `{"name":""}`} {
		if code, _ := call(t, rt, "POST", "/nodes", bad); code != 400 {
			t.Fatalf("bad body %q: %d", bad, code)
		}
	}
	// The default of 3 replicas is clamped to the 2 nodes that exist.
	code, body := call(t, rt, "GET", "/route/x", "")
	if code != 200 || strings.Count(body, `"a"`)+strings.Count(body, `"b"`) < 2 {
		t.Fatalf("clamped default: %d %s", code, body)
	}
	if code, _ := call(t, rt, "DELETE", "/nodes/a", ""); code != 204 {
		t.Fatalf("delete: %d", code)
	}
	if code, _ := call(t, rt, "DELETE", "/nodes/a", ""); code != 404 {
		t.Fatalf("delete twice: %d", code)
	}
	code, body = call(t, rt, "GET", "/nodes", "")
	var nodes NodesResponse
	_ = json.Unmarshal([]byte(body), &nodes)
	if code != 200 || len(nodes.Nodes) != 1 || nodes.SharePPM["b"] != 1_000_000 || nodes.VNodes != 10 {
		t.Fatalf("nodes: %d %+v", code, nodes)
	}
}

func TestRouterEmptyRingIs503AndHealthz(t *testing.T) {
	rt := NewRouter(NewRing(10), 0)
	if code, body := call(t, rt, "GET", "/route/x", ""); code != 503 || !strings.Contains(body, "error") {
		t.Fatalf("empty ring: %d %s", code, body)
	}
	if code, body := call(t, rt, "GET", "/healthz", ""); code != 200 || body != "ok\n" {
		t.Fatalf("healthz: %d %q", code, body)
	}
	if code, _ := call(t, rt, "PUT", "/nodes", ""); code != http.StatusMethodNotAllowed {
		t.Fatalf("wrong method: %d", code)
	}
}

// Every answer has the JSON error shape and both headers, also when no
// route matches, and unknown paths share one metric label.
func TestRouterAnswersUnknownPathsAndMethodsLikeTheRest(t *testing.T) {
	rt := NewRouter(NewRing(10, "a"), 1)
	for _, c := range []struct {
		method, path string
		code         int
		allow        string
	}{
		{"GET", "/nope", 404, ""}, {"GET", "/", 404, ""}, {"GET", "/route/", 404, ""}, {"GET", "/route/a/b", 404, ""},
		{"PUT", "/nodes", 405, "GET, POST"}, {"POST", "/route/k", 405, "GET"}, {"GET", "/nodes/a", 405, "DELETE"},
		{"GET", "/route//x", 400, ""}, {"GET", "/route/..", 400, ""}, {"GET", "/route/./x", 400, ""},
	} {
		rec := httptest.NewRecorder()
		rt.ServeHTTP(rec, httptest.NewRequest(c.method, c.path, nil))
		var body map[string]string
		if rec.Code != c.code || json.Unmarshal(rec.Body.Bytes(), &body) != nil || body["error"] == "" ||
			rec.Header().Get(RingVersionHeader) != "1" || rec.Header().Get("X-Request-Id") == "" || rec.Header().Get("Allow") != c.allow {
			t.Fatalf("%s %s: %d %v %s", c.method, c.path, rec.Code, rec.Header(), rec.Body)
		}
	}
	// A percent-encoded key is taken as it is.
	for path, key := range map[string]string{"/route/%2Fx": "/x", "/route/%2e%2e": "..", "/route/a%2Fb": "a/b"} {
		_, body := call(t, rt, "GET", path, "")
		var got RouteResponse
		if _ = json.Unmarshal([]byte(body), &got); got.Key != key || got.Hash != Hash32(key) {
			t.Fatalf("%s: %s", path, body)
		}
	}
	for i := 0; i < 300; i++ {
		call(t, rt, "GET", fmt.Sprintf("/unknown-%d", i), "")
	}
	if got := rt.Metrics().Requests.Value("other", "404"); got != 304 {
		t.Fatalf("other/404 = %v", got)
	}
	if _, body := call(t, rt, "GET", "/metrics", ""); strings.Contains(body, "unknown-") {
		t.Fatal("a path became a label")
	}
}

// Nobody asked for copies, so a cluster with fewer zones than the default
// answers with what it has.
func TestRouterDefaultReplicasClampToTheZones(t *testing.T) {
	rt := NewRouter(NewRing(20), 2)
	for _, n := range []string{"a", "b", "c"} {
		call(t, rt, "POST", "/nodes", `{"name":"`+n+`","zone":"z1"}`)
	}
	code, body := call(t, rt, "GET", "/route/k?spread=zone", "")
	var got RouteResponse
	if _ = json.Unmarshal([]byte(body), &got); code != 200 || len(got.Replicas) != 1 {
		t.Fatalf("default: %d %s", code, body)
	}
	if code, _ := call(t, rt, "GET", "/route/k?spread=zone&replicas=2", ""); code != 400 {
		t.Fatalf("asked for 2: %d", code)
	}
}

// With b coming and going, a lookup that asks for no copies must never fail
// and GET /nodes must never mix two memberships.
func TestRouterAnswersFromOneMembershipWhileNodesFlap(t *testing.T) {
	ring := NewRing(20, "a", "b")
	rt := NewRouter(ring, 2)
	stop, stopped := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(stopped)
		for {
			select {
			case <-stop:
				return
			default:
				ring.Remove("b")
				_ = ring.Add("b")
			}
		}
	}()
	defer func() { close(stop); <-stopped }()
	for i := 0; i < 5000; i++ {
		if code, body := call(t, rt, "GET", "/route/k", ""); code != 200 {
			t.Fatalf("lookup %d: %d %s", i, code, body)
		}
		_, body := call(t, rt, "GET", "/nodes", "")
		var n NodesResponse
		if _ = json.Unmarshal([]byte(body), &n); len(n.Nodes) != len(n.SharePPM) {
			t.Fatalf("answer %d mixes two memberships: %s", i, body)
		}
	}
}

func TestRouterLimitsTheRingAndTheBody(t *testing.T) {
	rt := NewRouterWith(NewRing(10, "a"), RouterConfig{MaxPoints: 50})
	if code, body := call(t, rt, "POST", "/nodes", `{"name":"big","weight":5}`); code != 409 || !strings.Contains(body, "no room") {
		t.Fatalf("60 points: %d %s", code, body)
	}
	if code, _ := call(t, rt, "POST", "/nodes", `{"name":"big","weight":4}`); code != 201 {
		t.Fatalf("50 points: %d", code)
	}
	// Taken, not full: the ring is at its limit now.
	if code, body := call(t, rt, "POST", "/nodes", `{"name":"a"}`); code != 409 || !strings.Contains(body, "already present") {
		t.Fatalf("duplicate: %d %s", code, body)
	}
	big := `{"name":"b","zone":"` + strings.Repeat("z", 5000) + `"}`
	if code, _ := call(t, rt, "POST", "/nodes", big); code != http.StatusRequestEntityTooLarge {
		t.Fatalf("big body: %d", code)
	}
	for _, bad := range []string{`{"name":"b"} x`, `{"name":"b"`, `{"name":"b\u0000"}`} {
		if code, _ := call(t, rt, "POST", "/nodes", bad); code != 400 {
			t.Fatalf("%s: %d", bad, code)
		}
	}
}
