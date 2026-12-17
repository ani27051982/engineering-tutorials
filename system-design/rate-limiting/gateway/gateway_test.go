// Unit tests for the gateway handler: headers, levels, request ids and
// structured logs, /metrics, and the fail modes.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func newGateway(mode distributed.FailMode) (*Gateway, *ratelimit.FakeClock, *bytes.Buffer, *distributed.Switch) {
	clk := ratelimit.NewFakeClock(t0)
	logs := &bytes.Buffer{}
	cfg := DefaultConfig(clk, mode, logs)
	return New(cfg), clk, logs, cfg.Net.(*distributed.Switch)
}

func call(g http.Handler, path, tenant, user, id string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(http.MethodGet, path, nil)
	if tenant != "" {
		r.Header.Set("X-Tenant", tenant)
	}
	if user != "" {
		r.Header.Set("X-User", user)
	}
	if id != "" {
		r.Header.Set("X-Request-Id", id)
	}
	w := httptest.NewRecorder()
	g.ServeHTTP(w, r)
	return w
}

func metricsText(g http.Handler) string {
	w := httptest.NewRecorder()
	g.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	return w.Body.String()
}

func TestAllowedThenUserLimitWithHeadersAndLevel(t *testing.T) {
	g, _, _, _ := newGateway(distributed.FailOpen)
	w := call(g, "/api/orders", "acme", "u1", "")
	if w.Code != 200 || w.Header().Get("RateLimit-Limit") != "10" || w.Header().Get("RateLimit-Remaining") != "9" {
		t.Fatalf("first call: %d %v", w.Code, w.Header())
	}
	for i := 0; i < 9; i++ {
		call(g, "/api/orders", "acme", "u1", "")
	}
	w = call(g, "/api/orders", "acme", "u1", "")
	if w.Code != http.StatusTooManyRequests || w.Header().Get("Retry-After") != "1" {
		t.Fatalf("11th call: %d %v", w.Code, w.Header())
	}
	var body map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &body)
	if body["level"] != "user" {
		t.Fatalf("body %v", body)
	}
	if w := call(g, "/api/orders", "acme", "u2", ""); w.Code != 200 {
		t.Fatal("another user of the same tenant was limited")
	}
}

func TestRequestIDIsEchoedAndLogged(t *testing.T) {
	g, _, logs, _ := newGateway(distributed.FailOpen)
	w := call(g, "/api/search", "acme", "u1", "abc-123")
	if w.Header().Get("X-Request-Id") != "abc-123" {
		t.Fatal("request id not echoed")
	}
	w = call(g, "/api/search", "acme", "u1", "")
	if w.Header().Get("X-Request-Id") != "req-1" {
		t.Fatalf("generated id %q", w.Header().Get("X-Request-Id"))
	}
	lines := strings.Split(strings.TrimSpace(logs.String()), "\n")
	if len(lines) != 2 {
		t.Fatalf("%d log lines", len(lines))
	}
	var entry map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &entry); err != nil {
		t.Fatalf("log line is not JSON: %v", err)
	}
	if entry["request_id"] != "abc-123" || entry["tenant"] != "acme" || entry["allowed"] != true || entry["outcome"] != "store" ||
		entry["level"] != "INFO" || entry["rejected_by"] != "" {
		t.Fatalf("log entry %v", entry)
	}
}

func TestMetricsCountDecisionsByTenantAndLevel(t *testing.T) {
	g, _, _, _ := newGateway(distributed.FailOpen)
	for i := 0; i < 12; i++ {
		call(g, "/api/x", "acme", "u1", "")
	}
	call(g, "/api/x", "beta", "u1", "")
	text := metricsText(g)
	for _, line := range []string{
		`ratelimit_requests_total{tenant="acme",decision="allowed"} 10`,
		`ratelimit_requests_total{tenant="acme",decision="limited"} 2`,
		`ratelimit_requests_total{tenant="beta",decision="allowed"} 1`,
		`ratelimit_limited_total{level="user"} 2`,
		`ratelimit_store_errors_total 0`,
		`ratelimit_fail_open_total 0`,
		`ratelimit_decision_latency_seconds_count 13`,
		`ratelimit_breaker_state 0`,
		"# TYPE ratelimit_decision_latency_seconds histogram",
	} {
		if !strings.Contains(text, line) {
			t.Fatalf("missing %q in\n%s", line, text)
		}
	}
	if g.Registry().Counter("ratelimit_requests_total", "", "tenant", "acme", "decision", "allowed").Value() != 10 {
		t.Fatal("registry and text disagree")
	}
}

func TestFailOpenWhenTheStoreIsDownThenBreakerShortCircuits(t *testing.T) {
	g, _, _, sw := newGateway(distributed.FailOpen)
	sw.SetDown(true)
	for i := 0; i < 8; i++ {
		if w := call(g, "/api/x", "acme", "u1", ""); w.Code != 200 {
			t.Fatalf("fail-open answered %d", w.Code)
		} else if w.Header().Get("RateLimit-Limit") != "" {
			t.Fatal("a fail-open answer must not claim a limit it did not check")
		}
	}
	text := metricsText(g)
	for _, line := range []string{
		`ratelimit_fail_open_total 8`, `ratelimit_store_errors_total 5`,
		`ratelimit_breaker_short_circuits_total 3`, `ratelimit_breaker_state 1`,
		`ratelimit_limited_total`,
	} {
		if line == `ratelimit_limited_total` {
			if strings.Contains(text, line) {
				t.Fatalf("nothing should be limited while failing open:\n%s", text)
			}
			continue
		}
		if !strings.Contains(text, line) {
			t.Fatalf("missing %q in\n%s", line, text)
		}
	}
}

func TestFailClosedRejectsWhenTheStoreIsDown(t *testing.T) {
	g, _, _, sw := newGateway(distributed.FailClosed)
	sw.SetDown(true)
	w := call(g, "/api/x", "acme", "u1", "")
	if w.Code != http.StatusTooManyRequests || w.Header().Get("Retry-After") != "1" {
		t.Fatalf("fail-closed: %d %v", w.Code, w.Header())
	}
	if !strings.Contains(metricsText(g), `ratelimit_limited_total{level="store-unavailable"} 1`) {
		t.Fatal("rejection not attributed to the store being unavailable")
	}
}

func TestAdminStoreTogglesTheSwitch(t *testing.T) {
	g, _, _, sw := newGateway(distributed.FailOpen)
	w := httptest.NewRecorder()
	g.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/admin/store?down=true", nil))
	if w.Code != 200 || !sw.Down() {
		t.Fatalf("%d down=%v", w.Code, sw.Down())
	}
	w = httptest.NewRecorder()
	g.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/admin/store?down=false", nil))
	if w.Code != http.StatusBadRequest {
		t.Fatal("GET must not change the store")
	}
}

func TestParseFailMode(t *testing.T) {
	for s, want := range map[string]distributed.FailMode{"open": distributed.FailOpen, "closed": distributed.FailClosed,
		"local": distributed.FailLocal} {
		if got, err := ParseFailMode(s); err != nil || got != want {
			t.Fatalf("%s: %v %v", s, got, err)
		}
	}
	if _, err := ParseFailMode("maybe"); err == nil {
		t.Fatal("accepted nonsense")
	}
}
