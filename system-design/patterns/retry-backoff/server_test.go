// Unit tests for server.go and client.go without a network: the server's
// handlers through httptest.NewRecorder, and the client through an
// in-memory RoundTripper.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"
)

func serve(s *Server, method, path string, body string, hdr http.Header) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	for k, v := range hdr {
		r.Header[k] = v
	}
	w := httptest.NewRecorder()
	s.Handler().ServeHTTP(w, r)
	return w
}

func TestServerHealthAndMetrics(t *testing.T) {
	s := NewServer(ServerConfig{})
	if w := serve(s, "GET", "/health", "", nil); w.Code != 200 || !strings.Contains(w.Body.String(), "ok") {
		t.Fatal(w.Code, w.Body.String())
	}
	serve(s, "GET", "/work", "", header(AttemptHeader, "2"))
	w := serve(s, "GET", "/metrics", "", nil)
	for _, want := range []string{
		`retry_server_requests_total{route="/work",code="200"} 1`,
		`retry_server_retried_requests_total{route="/work"} 1`,
		"retry_server_in_flight_requests 0",
		"# TYPE retry_server_request_duration_seconds histogram",
	} {
		if !strings.Contains(w.Body.String(), want) {
			t.Fatalf("missing %q in\n%s", want, w.Body.String())
		}
	}
	if ct := w.Header().Get("Content-Type"); !strings.HasPrefix(ct, "text/plain") {
		t.Fatal(ct)
	}
}

func TestServerFaultCountEveryAndWindow(t *testing.T) {
	now := t0
	s := NewServer(ServerConfig{Now: func() time.Time { return now }})
	s.Inject(Fault{Mode: "503", Count: 2, RetryAfter: 3})
	codes := []int{}
	for i := 0; i < 3; i++ {
		w := serve(s, "GET", "/work", "", nil)
		codes = append(codes, w.Code)
		if i == 0 && w.Header().Get("Retry-After") != "3" {
			t.Fatal("no Retry-After")
		}
	}
	if codes[0] != 503 || codes[1] != 503 || codes[2] != 200 {
		t.Fatal(codes)
	}
	s.Inject(Fault{Mode: "429", Every: 3})
	codes = codes[:0]
	for i := 0; i < 6; i++ {
		codes = append(codes, serve(s, "GET", "/work", "", nil).Code)
	}
	if codes[2] != 429 || codes[5] != 429 || codes[0] != 200 {
		t.Fatal(codes)
	}
	s.Inject(Fault{Mode: "500", For: 10 * time.Second})
	if serve(s, "GET", "/work", "", nil).Code != 500 {
		t.Fatal("inside the window")
	}
	now = now.Add(11 * time.Second)
	if serve(s, "GET", "/work", "", nil).Code != 200 {
		t.Fatal("after the window")
	}
	s.Inject(Fault{Mode: "503", Pushback: true})
	if w := serve(s, "GET", "/work", "", nil); w.Header().Get(PushbackHeader) != "-1" {
		t.Fatal("no push-back header")
	}
	s.Clear()
	if serve(s, "GET", "/work", "", nil).Code != 200 {
		t.Fatal("cleared")
	}
}

func TestServerAdminFault(t *testing.T) {
	s := NewServer(ServerConfig{})
	if w := serve(s, "POST", "/admin/fault?mode=503&count=1&retry_after=2", "", nil); w.Code != 200 {
		t.Fatal(w.Code)
	}
	if w := serve(s, "GET", "/work", "", nil); w.Code != 503 || w.Header().Get("Retry-After") != "2" {
		t.Fatal(w.Code)
	}
	if w := serve(s, "POST", "/admin/fault?for=banana", "", nil); w.Code != 400 {
		t.Fatal("bad duration accepted")
	}
}

func TestServerOrdersWithAndWithoutKey(t *testing.T) {
	s := NewServer(ServerConfig{})
	serve(s, "POST", "/orders", `{"item":"book"}`, nil)
	serve(s, "POST", "/orders", `{"item":"book"}`, nil)
	if s.Orders() != 2 {
		t.Fatal("two POSTs without a key are two orders")
	}
	k := header(IdempotencyKeyHeader, "order-1")
	a := serve(s, "POST", "/orders", `{"item":"book"}`, k)
	b := serve(s, "POST", "/orders", `{"item":"book"}`, k)
	if s.Orders() != 3 || a.Body.String() != b.Body.String() || b.Header().Get("Idempotent-Replayed") != "true" {
		t.Fatalf("orders %d, %q vs %q", s.Orders(), a.Body.String(), b.Body.String())
	}
	if w := serve(s, "POST", "/orders", `{"item":"car"}`, k); w.Code != 422 {
		t.Fatalf("reused key: %d", w.Code)
	}
}

func TestServerRefusesNewKeysWhenTheIdempotencyStoreIsFull(t *testing.T) {
	s := NewServer(ServerConfig{})
	s.idem.MaxKeys = 1
	serve(s, "POST", "/orders", `{}`, header(IdempotencyKeyHeader, "k1"))
	if w := serve(s, "POST", "/orders", `{}`, header(IdempotencyKeyHeader, "k2")); w.Code != 503 || w.Header().Get("Retry-After") != "60" {
		t.Fatalf("new key: status %d", w.Code)
	}
	if w := serve(s, "POST", "/orders", `{}`, header(IdempotencyKeyHeader, "k1")); w.Code != 201 || s.Orders() != 1 {
		t.Fatalf("known key: status %d, %d orders", w.Code, s.Orders())
	}
}

func TestServerAfterCommitLosesTheReplyNotTheOrder(t *testing.T) {
	s := NewServer(ServerConfig{})
	s.Inject(Fault{Mode: "after-commit", Count: 1})
	if w := serve(s, "POST", "/orders", `{}`, nil); w.Code != 503 {
		t.Fatal(w.Code)
	}
	if s.Orders() != 1 {
		t.Fatal("the order must exist although the reply said 503")
	}
}

// fakeTransport answers from a script and records every request.
type fakeTransport struct {
	mu     sync.Mutex
	script []func() (*http.Response, error)
	seen   []*http.Request
	bodies []string
}

func (f *fakeTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	body, _ := io.ReadAll(r.Body)
	f.seen = append(f.seen, r)
	f.bodies = append(f.bodies, string(body))
	i := len(f.seen) - 1
	if i >= len(f.script) {
		i = len(f.script) - 1
	}
	return f.script[i]()
}

func answer(code int, hdr http.Header) func() (*http.Response, error) {
	return func() (*http.Response, error) {
		if hdr == nil {
			hdr = http.Header{}
		}
		return &http.Response{StatusCode: code, Header: hdr, Body: io.NopCloser(strings.NewReader("{}"))}, nil
	}
}

func TestClientRetriesKeepsTheRequestIDAndReplaysTheBody(t *testing.T) {
	ft := &fakeTransport{script: []func() (*http.Response, error){
		answer(503, nil),
		func() (*http.Response, error) { return nil, syscall.ECONNRESET },
		answer(200, nil),
	}}
	r := NewRegistry()
	var logs bytes.Buffer
	c := &Client{HTTP: &http.Client{Transport: ft}, Metrics: NewClientMetrics(r, nil),
		Logger: slog.New(slog.NewJSONHandler(&logs, nil)),
		Policy: &Policy{MaxAttempts: 4, Backoff: Fixed{D: ms}, Sleep: NoSleep}}
	resp, err := c.Do(context.Background(), nil, "PUT", "http://svc/item/1", []byte("payload"), http.Header{})
	if err != nil || resp.Status != 200 || resp.Result.Attempts != 3 {
		t.Fatalf("%v %+v", err, resp)
	}
	for i, req := range ft.seen {
		if req.Header.Get(RequestIDHeader) != resp.RequestID {
			t.Fatal("request id changed between attempts")
		}
		if req.Header.Get(AttemptHeader) != string(rune('1'+i)) {
			t.Fatalf("attempt header %q", req.Header.Get(AttemptHeader))
		}
		if ft.bodies[i] != "payload" {
			t.Fatalf("attempt %d body %q", i+1, ft.bodies[i])
		}
	}
	m := r.String()
	for _, want := range []string{
		`retry_client_attempts_total{result="503"} 1`,
		`retry_client_attempts_total{result="connection_reset"} 1`,
		`retry_client_attempts_total{result="200"} 1`,
		`retry_client_retries_total{reason="status_503"} 1`,
		`retry_client_retries_total{reason="connection_reset"} 1`,
		`retry_client_requests_total{outcome="ok"} 1`,
	} {
		if !strings.Contains(m, want) {
			t.Fatalf("missing %q in\n%s", want, m)
		}
	}
	// One JSON line per attempt and one per request, all with the id.
	lines := strings.Split(strings.TrimSpace(logs.String()), "\n")
	if len(lines) != 4 {
		t.Fatalf("%d log lines:\n%s", len(lines), logs.String())
	}
	for _, l := range lines {
		var rec map[string]any
		if err := json.Unmarshal([]byte(l), &rec); err != nil || rec["request_id"] != resp.RequestID {
			t.Fatalf("bad log line %s", l)
		}
	}
}

func TestClientReturnsTheTransportErrorWhenNoAttemptGotAnAnswer(t *testing.T) {
	ft := &fakeTransport{script: []func() (*http.Response, error){
		func() (*http.Response, error) { return nil, syscall.ECONNRESET },
	}}
	c := &Client{HTTP: &http.Client{Transport: ft}, Policy: &Policy{MaxAttempts: 2, Sleep: NoSleep}}
	resp, err := c.Do(context.Background(), nil, "GET", "http://svc/", nil, http.Header{})
	if !errors.Is(err, syscall.ECONNRESET) || resp.Result.StopReason != StopMaxAttempts || resp.Status != 0 {
		t.Fatalf("%v %+v", err, resp)
	}
}
