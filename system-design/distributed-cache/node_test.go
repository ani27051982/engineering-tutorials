// Unit tests for node.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func serve(t *testing.T, n *Node, method, path, ifNoneMatch, body string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(method, path, strings.NewReader(body))
	if ifNoneMatch != "" {
		req.Header.Set("If-None-Match", ifNoneMatch)
	}
	rec := httptest.NewRecorder()
	n.ServeHTTP(rec, req)
	return rec
}

func TestNodeInProcessAPI(t *testing.T) {
	n := NewNode("a", 10, NewFakeClock(t0))
	if r, _ := n.Get("k", 0); r.Status != Miss {
		t.Fatalf("got %v", r.Status)
	}
	if ok, _ := n.Set("k", "v", 3, 0); !ok {
		t.Fatal("set")
	}
	if r, _ := n.Get("k", 0); r.Status != Hit || r.Value != "v" || r.Version != 3 {
		t.Fatalf("got %+v", r)
	}
	if r, _ := n.Get("k", 3); r.Status != NotModified || r.Value != "" {
		t.Fatalf("conditional get: %+v", r)
	}
	if r, _ := n.Get("k", 2); r.Status != Hit {
		t.Fatalf("older version must get the value: %+v", r)
	}
	if ok, _ := n.Delete("k", 4); !ok {
		t.Fatal("delete")
	}
	n.SetDown(true)
	for _, err := range []error{
		func() error { _, err := n.Get("k", 0); return err }(),
		func() error { _, err := n.Set("k", "v", 9, 0); return err }(),
		func() error { _, err := n.Delete("k", 9); return err }(),
	} {
		if !errors.Is(err, ErrNodeDown) {
			t.Fatalf("down node: %v", err)
		}
	}
	if Hit.String() != "hit" || NotModified.String() != "not-modified" || Miss.String() != "miss" {
		t.Fatal("Status strings")
	}
}

func TestNodeHTTPHandler(t *testing.T) {
	n := NewNode("a", 10, NewFakeClock(t0))
	if rec := serve(t, n, "PUT", "/cache/k?version=2&ttl_ms=1000", "", "hello"); rec.Code != 204 {
		t.Fatalf("put %d", rec.Code)
	}
	rec := serve(t, n, "GET", "/cache/k", "", "")
	if rec.Code != 200 || rec.Body.String() != "hello" || rec.Header().Get("ETag") != `"v2"` {
		t.Fatalf("get %d %q %q", rec.Code, rec.Body, rec.Header().Get("ETag"))
	}
	if rec := serve(t, n, "GET", "/cache/k", `"v2"`, ""); rec.Code != 304 || rec.Body.Len() != 0 {
		t.Fatalf("conditional %d", rec.Code)
	}
	if rec := serve(t, n, "PUT", "/cache/k?version=1", "", "x"); rec.Code != 409 {
		t.Fatalf("stale put %d", rec.Code)
	}
	for _, p := range []string{"/cache/k", "/cache/k?version=0", "/cache/k?version=x", "/cache/k?version=3&ttl_ms=x"} {
		if rec := serve(t, n, "PUT", p, "", "x"); rec.Code != 400 {
			t.Fatalf("PUT %s: %d", p, rec.Code)
		}
	}
	if rec := serve(t, n, "DELETE", "/cache/k", "", ""); rec.Code != 400 {
		t.Fatalf("unversioned delete %d", rec.Code)
	}
	if rec := serve(t, n, "DELETE", "/cache/k?version=1", "", ""); rec.Code != 409 {
		t.Fatalf("stale delete %d", rec.Code)
	}
	if rec := serve(t, n, "DELETE", "/cache/k?version=5", "", ""); rec.Code != 204 {
		t.Fatalf("delete %d", rec.Code)
	}
	if rec := serve(t, n, "GET", "/cache/k", "", ""); rec.Code != 404 {
		t.Fatalf("after delete %d", rec.Code)
	}
	if rec := serve(t, n, "PUT", "/cache/big?version=1", "", strings.Repeat("x", MaxValueBytes+1)); rec.Code != 413 {
		t.Fatalf("oversized value %d", rec.Code)
	}
	if rec := serve(t, n, "GET", "/stats", "", ""); rec.Code != 200 || !strings.Contains(rec.Body.String(), `"stale_writes":2`) {
		t.Fatalf("stats %d %s", rec.Code, rec.Body)
	}
	if rec := serve(t, n, "GET", "/healthz", "", ""); rec.Code != 200 {
		t.Fatalf("healthz %d", rec.Code)
	}
	n.SetDown(true)
	if rec := serve(t, n, "GET", "/healthz", "", ""); rec.Code != 503 {
		t.Fatalf("down healthz %d", rec.Code)
	}
}

func TestETagParsing(t *testing.T) {
	for in, want := range map[string]uint64{`"v12"`: 12, `v7`: 7, `"garbage"`: 0, "": 0} {
		if got := parseETag(in); got != want {
			t.Fatalf("parseETag(%q) = %d", in, got)
		}
	}
	if etag(9) != `"v9"` {
		t.Fatal(etag(9))
	}
}

// A node on a real socket, used through HTTPNode, then stopped.
func TestNodeStartStopAndHTTPNode(t *testing.T) {
	n := NewNode("a", 10, NewFakeClock(t0))
	url, err := n.Start("")
	if err != nil {
		t.Fatal(err)
	}
	defer n.Stop()
	if _, err := n.Start(""); err == nil {
		t.Fatal("double start")
	}
	if !strings.HasPrefix(url, "http://127.0.0.1:") || n.Addr() == "" {
		t.Fatalf("url %s", url)
	}
	h := NewHTTPNode(url+"/", nil)
	if ok, err := h.Set("a key/with spaces", "v", 1, 1500*time.Microsecond); !ok || err != nil {
		t.Fatalf("set %v %v", ok, err)
	}
	if r, err := h.Get("a key/with spaces", 0); err != nil || r.Status != Hit || r.Version != 1 {
		t.Fatalf("get %+v %v", r, err)
	}
	if r, _ := h.Get("a key/with spaces", 1); r.Status != NotModified || r.Version != 1 {
		t.Fatalf("revalidate %+v", r)
	}
	if ok, err := h.Set("a key/with spaces", "old", 0, 0); ok || err == nil {
		t.Fatalf("version 0 must be refused: %v %v", ok, err)
	}
	if ok, _ := h.Delete("a key/with spaces", 2); !ok {
		t.Fatal("delete")
	}
	if ok, err := h.Delete("a key/with spaces", 1); ok || err != nil {
		t.Fatalf("stale delete %v %v", ok, err)
	}
	if r, _ := h.Get("a key/with spaces", 0); r.Status != Miss {
		t.Fatalf("after delete %+v", r)
	}
	n.SetDown(true)
	if _, err := h.Get("x", 0); !errors.Is(err, ErrNodeDown) {
		t.Fatalf("503 must map to ErrNodeDown: %v", err)
	}
	n.SetDown(false)
	_ = n.Stop()
	_ = n.Stop() // idempotent
	if _, err := h.Get("x", 0); !errors.Is(err, ErrNodeDown) {
		t.Fatalf("stopped node: %v", err)
	}
	resp, err := http.Get(url + "/healthz")
	if err == nil {
		_, _ = io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		t.Fatal("stopped node still answers")
	}
}

// brokenBody ends after two bytes, as when a client goes away.
type brokenBody struct{ sent bool }

func (b *brokenBody) Read(p []byte) (int, error) {
	if b.sent {
		return 0, io.ErrUnexpectedEOF
	}
	b.sent = true
	return copy(p, "ab"), nil
}

func TestBodyThatEndsEarlyIsNotAValue(t *testing.T) {
	n := NewNode("a", 10, nil)
	rec := httptest.NewRecorder()
	n.ServeHTTP(rec, httptest.NewRequest("PUT", "/cache/k?version=1", &brokenBody{}))
	if rec.Code != 400 || n.Store().Stats().Keys != 0 {
		t.Fatalf("%d %s, %d keys", rec.Code, rec.Body, n.Store().Stats().Keys)
	}
}

func TestServerHasTimeouts(t *testing.T) {
	n := NewNode("a", 10, nil)
	if _, err := n.Start(""); err != nil {
		t.Fatal(err)
	}
	defer n.Stop()
	if s := n.srv; s.ReadHeaderTimeout == 0 || s.ReadTimeout == 0 || s.WriteTimeout == 0 || s.IdleTimeout == 0 {
		t.Fatalf("a timeout is missing: %+v", s)
	}
}

func TestHTTPNodeRefusesKeysThatAreNotAPathSegment(t *testing.T) {
	h := NewHTTPNode("http://127.0.0.1:1", nil)
	for _, k := range []string{"", ".", ".."} {
		_, getErr := h.Get(k, 0)
		_, setErr := h.Set(k, "v", 1, 0)
		if !errors.Is(getErr, ErrBadKey) || !errors.Is(setErr, ErrBadKey) {
			t.Fatalf("%q: get %v, set %v", k, getErr, setErr)
		}
	}
}
