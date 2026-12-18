package main

import (
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/patterns/retry-backoff/internal/clitest"
)

// TestServerRetriesThroughInjectedFaults is the run-all smoke check: two
// injected 503s, then a call that succeeds on its third attempt.
func TestServerRetriesThroughInjectedFaults(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr)
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	req, _ := http.NewRequest(http.MethodPost, base+"/admin/fault?mode=503&count=2", nil)
	if resp, body := clitest.Do(t, req); resp.StatusCode/100 != 2 {
		t.Fatalf("POST /admin/fault = %d %q", resp.StatusCode, body)
	}
	if _, body := clitest.Get(t, base+"/call?policy=full-jitter&attempts=4&base_ms=10&cap_ms=50"); !strings.Contains(body, `"attempts":3`) {
		t.Fatalf("GET /call did not succeed on the third attempt: %s", body)
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, "retry") {
		t.Errorf("/metrics:\n%s", metrics)
	}
	if out := stop(); !strings.Contains(out, `"side":"server"`) {
		t.Errorf("no request logs in the output:\n%s", out)
	}
}

func TestRunReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), 0, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
