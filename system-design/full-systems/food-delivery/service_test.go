// Unit tests for the request wrapper: what happens to a request that panics,
// sends too much, sends too slowly or asks for nothing we have.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func smallService(cfg ServiceConfig) *Service {
	cfg.Clock = NewManualClock(Epoch)
	cfg.Platform = NewPlatform(PlatformConfig{Engine: DefaultEngineConfig(), Cache: DefaultCacheConfig(), Clock: cfg.Clock, Metrics: NewMetrics()})
	for _, c := range DefaultCities() {
		c.Restaurants, c.Riders = 20, 5
		cfg.Platform.LaunchCity(c)
	}
	return NewService(cfg)
}

func TestPanicAnswers500AndGivesTheSlotBack(t *testing.T) {
	s := smallService(ServiceConfig{})
	h := s.wrap("quote", Normal, func(http.ResponseWriter, *http.Request) { panic("a bug") })
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest("POST", "/v1/quote", strings.NewReader("{}")))
	if rec.Code != 500 || !strings.Contains(rec.Body.String(), `"code":"internal"`) {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	if n := s.Shed.InFlight(); n != 0 {
		t.Fatalf("%d slots lost", n)
	}
	if s.M.HTTPRequests.Value("quote", "500") != 1 {
		t.Fatal("counted")
	}
}

func TestBodyThatNeverArrivesGets408(t *testing.T) {
	s := smallService(ServiceConfig{BodyTimeout: 50 * time.Millisecond})
	srv := httptest.NewServer(s.Handler())
	defer srv.Close()
	conn, err := net.Dial("tcp", srv.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprint(conn, "POST /v1/quote HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{")
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	answer, err := io.ReadAll(conn) // to the end: the server closes the connection
	if err != nil || !strings.HasPrefix(string(answer), "HTTP/1.1 408 ") || !strings.Contains(string(answer), `"code":"body_timeout"`) {
		t.Fatalf("%v %q", err, answer)
	}
}

func TestUnknownPathsShareOneMetricLabel(t *testing.T) {
	s := smallService(ServiceConfig{})
	h := s.Handler()
	get := func(method, path string) *httptest.ResponseRecorder {
		rec := httptest.NewRecorder()
		req := httptest.NewRequest(method, "/", nil)
		req.URL.Path = path
		h.ServeHTTP(rec, req)
		return rec
	}
	for i := 0; i < 300; i++ {
		rec := get("GET", fmt.Sprintf("/v1/nope-%d", i))
		if rec.Code != 404 || !strings.Contains(rec.Body.String(), `"code":"not_found"`) || rec.Header().Get("X-Request-Id") == "" {
			t.Fatalf("%d %s", rec.Code, rec.Body)
		}
	}
	if rec := get("GET", "//v1/orders"); rec.Code != 404 {
		t.Fatalf("a path that is not clean: %d", rec.Code)
	}
	escaped := httptest.NewRecorder() // decoded, the path is not clean, but it matches the route of an order
	h.ServeHTTP(escaped, httptest.NewRequest("GET", "/v1/orders/a%2F%2Fb", nil))
	if escaped.Code != 404 {
		t.Fatalf("escaped slashes in an id: %d", escaped.Code)
	}
	if rec := get("PUT", "/v1/orders"); rec.Code != 405 || rec.Header().Get("Allow") != "POST" || !strings.Contains(rec.Body.String(), `"code":"method_not_allowed"`) {
		t.Fatalf("%d %v %s", rec.Code, rec.Header(), rec.Body)
	}
	if got := s.M.HTTPLatency.Labels(); len(got) != 1 || got[0] != "other" {
		t.Fatalf("routes seen: %v", got)
	}
}
