// Unit tests for cluster_http.go: status codes and the 421 redirect body.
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

func shardCall(h http.Handler, method, path, version, body string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, path, strings.NewReader(body))
	if version != "" {
		req.Header.Set(RingVersionHeader, version)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestShardHandlerStatusCodes(t *testing.T) {
	c := NewCluster(NewMembership(50, Nodes("a")...), 1, true)
	h := NewShardHandler(c, "a")
	if rec := shardCall(h, "PUT", "/kv/k", "1", `{"value":"v","seq":1}`); rec.Code != 204 || rec.Header().Get(RingVersionHeader) != "1" {
		t.Fatalf("put: %d %v", rec.Code, rec.Header())
	}
	rec := shardCall(h, "GET", "/kv/k", "1", "")
	var it Item
	if rec.Code != 200 || json.Unmarshal(rec.Body.Bytes(), &it) != nil || it.Value != "v" {
		t.Fatalf("get: %d %s", rec.Code, rec.Body)
	}
	if rec := shardCall(h, "GET", "/kv/missing", "1", ""); rec.Code != 404 {
		t.Fatalf("missing: %d", rec.Code)
	}
	for _, bad := range []string{`nope`, `{"value":"v"}`} {
		if rec := shardCall(h, "PUT", "/kv/k", "1", bad); rec.Code != 400 {
			t.Fatalf("bad body %q: %d", bad, rec.Code)
		}
	}
	c.Kill("a")
	if rec := shardCall(h, "GET", "/kv/k", "1", ""); rec.Code != 503 {
		t.Fatalf("down: %d", rec.Code)
	}
}

func TestShardHandlerRedirectsAStaleWrite(t *testing.T) {
	c := NewCluster(NewMembership(50, Nodes("a", "b")...), 1, true)
	_, _ = c.Membership().BeginJoin(Node{Name: "c"})
	// No version header means version 0: a write is always refused.
	rec := shardCall(NewShardHandler(c, "a"), "PUT", "/kv/user-1", "", `{"value":"v","seq":1}`)
	var body MisdirectedResponse
	if rec.Code != http.StatusMisdirectedRequest || json.Unmarshal(rec.Body.Bytes(), &body) != nil ||
		body.RingVersion != 2 || len(body.Owners) == 0 || rec.Header().Get(RingVersionHeader) != "2" {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
}

func TestShardHandlerRefusesAKeyOfAnotherNode(t *testing.T) {
	c := NewCluster(NewMembership(50, Nodes("a", "b")...), 1, true)
	owners, _ := c.Membership().View().ReadOwners("user-1", 1)
	other := map[string]string{"a": "b", "b": "a"}[owners[0]]
	h := NewShardHandler(c, other)
	for _, method := range []string{"GET", "PUT"} { // version 1 is current
		rec := shardCall(h, method, "/kv/user-1", "1", `{"value":"v","seq":1}`)
		var body MisdirectedResponse
		if rec.Code != http.StatusMisdirectedRequest || json.Unmarshal(rec.Body.Bytes(), &body) != nil ||
			len(body.Owners) != 1 || body.Owners[0] != owners[0] {
			t.Fatalf("%s: %d %s", method, rec.Code, rec.Body)
		}
	}
}

func TestShardHandlerRefusesBigAndTrailingBodies(t *testing.T) {
	h := NewShardHandler(NewCluster(NewMembership(50, Nodes("a")...), 1, true), "a")
	big := `{"value":"` + strings.Repeat("x", 1<<16) + `","seq":1}`
	if rec := shardCall(h, "PUT", "/kv/k", "1", big); rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("big: %d", rec.Code)
	}
	if rec := shardCall(h, "PUT", "/kv/k", "1", `{"value":"v","seq":1} {"value":"w","seq":2}`); rec.Code != 400 {
		t.Fatalf("two values: %d", rec.Code)
	}
}
