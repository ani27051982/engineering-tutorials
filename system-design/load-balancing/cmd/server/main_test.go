package main

import (
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/load-balancing/internal/clitest"
)

// serve starts main with args in the background, waits for /metrics on addr,
// and returns a function that stops it like Ctrl-C and returns its output.
func serve(t *testing.T, addr string, args ...string) func() string {
	t.Helper()
	stop := clitest.Background(t, main, append([]string{"-addr", addr}, args...)...)
	clitest.WaitHTTP(t, "http://"+addr+"/metrics", 20*time.Second)
	return stop
}

func TestServerWithDemoBackendsForwardsAndCounts(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := serve(t, addr, "-quiet")
	code, body := clitest.Get(t, "http://"+addr+"/hello")
	if code != http.StatusOK || !strings.HasPrefix(body, "hello from ") {
		t.Fatalf("GET /hello = %d %q", code, body)
	}
	_, metrics := clitest.Get(t, "http://"+addr+"/metrics")
	if !strings.Contains(metrics, `lb_responses_total{code="200"} 1`) {
		t.Errorf("/metrics did not count the request:\n%s", metrics)
	}
	out := stop()
	for _, want := range []string{"load balancer on http://" + addr, "fast-1=http://127.0.0.1:", "flaky=", "drained, bye"} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

func TestServerWithGivenBackendsLogsEachRequest(t *testing.T) {
	backend := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "from the given backend")
	}))
	defer backend.Close()
	addr := clitest.FreeAddr(t)
	stop := serve(t, addr, "-backends", "only="+backend.URL)
	code, body := clitest.Get(t, "http://"+addr+"/x")
	if code != http.StatusOK || body != "from the given backend" {
		t.Fatalf("GET /x = %d %q", code, body)
	}
	out := stop()
	if !strings.Contains(out, "backends: only="+backend.URL) || !strings.Contains(out, `"msg":`) {
		t.Errorf("want the backend list and JSON request logs:\n%s", out)
	}
}

// A server without an idle timeout keeps the connection of every client that
// once sent a request, each with a goroutine, for as long as the client likes.
func TestServersDropSlowAndIdleConnections(t *testing.T) {
	s := serverFor(http.NotFoundHandler())
	if s.ReadHeaderTimeout <= 0 || s.IdleTimeout <= 60*time.Second {
		t.Fatalf("ReadHeaderTimeout %v, IdleTimeout %v", s.ReadHeaderTimeout, s.IdleTimeout)
	}
}

func TestRunRejectsBadInput(t *testing.T) {
	if err := run("127.0.0.1:0", "a=http://127.0.0.1:1,a=http://127.0.0.1:2", true); err == nil || !strings.Contains(err.Error(), "two backends are named a") {
		t.Errorf("run with two backends of one name = %v", err)
	}
	if err := run("127.0.0.1:0", "no-equals-sign", true); err == nil || !strings.Contains(err.Error(), "want name=url") {
		t.Errorf("run with a malformed backend = %v", err)
	}
	if err := run("127.0.0.1:0", "a=::not a url", true); err == nil {
		t.Error("run accepted a backend with a bad URL")
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), "a=http://127.0.0.1:1", true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}

func TestDemoBackendsServeHealthAndRequests(t *testing.T) {
	backends, stop, err := startDemoBackends()
	if err != nil {
		t.Fatal(err)
	}
	defer stop()
	if len(backends) != 4 {
		t.Fatalf("got %d backends, want 4", len(backends))
	}
	for _, b := range backends {
		code, body := clitest.Get(t, b.URL.String()+"/healthz")
		if code != http.StatusOK || body != "ok" {
			t.Errorf("%s /healthz = %d %q", b.Name, code, body)
		}
	}
	code, body := clitest.Get(t, backends[0].URL.String()+"/")
	if code != http.StatusOK || !strings.HasPrefix(body, "hello from fast-1") {
		t.Errorf("fast-1 / = %d %q", code, body)
	}
}
