// Unit tests for router.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"encoding/json"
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
