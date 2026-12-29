// Unit tests of the parts of service.go that need no real cluster traffic:
// a panic in a handler, and a slow reader of /metrics.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"bytes"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestAPanicInAHandlerIsALogged500(t *testing.T) {
	var logs bytes.Buffer
	s := NewService(ServiceConfig{Logger: slog.New(slog.NewJSONHandler(&logs, nil))})
	defer s.Close()
	w := httptest.NewRecorder()
	s.recovered(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { panic("boom") })).
		ServeHTTP(w, httptest.NewRequest("GET", "/kv/a", nil))
	if w.Code != 500 || !strings.Contains(w.Body.String(), `"error"`) || !strings.Contains(logs.String(), `"panic":"boom"`) {
		t.Fatalf("%d %s, logs %s", w.Code, w.Body, logs.String())
	}
}

// stuckWriter runs a check while /metrics is being written to its client.
type stuckWriter struct {
	*httptest.ResponseRecorder
	during func()
}

func (w stuckWriter) Write(p []byte) (int, error) {
	w.during()
	return w.ResponseRecorder.Write(p)
}

func TestASlowScraperHoldsNoLock(t *testing.T) {
	s := NewService(ServiceConfig{})
	defer s.Close()
	s.httpReqs.Inc("/kv/{key}", "200")
	free := true
	w := stuckWriter{httptest.NewRecorder(), func() {
		if !s.httpReqs.mu.TryLock() {
			free = false
			return
		}
		s.httpReqs.mu.Unlock()
	}}
	s.Handler().ServeHTTP(w, httptest.NewRequest("GET", "/metrics", nil))
	if !free || !strings.Contains(w.Body.String(), "http_requests_total") {
		t.Fatal("a scraper that reads slowly blocks every request that wants to count itself")
	}
}
