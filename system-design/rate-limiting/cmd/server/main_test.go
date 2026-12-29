package main

import (
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/rate-limiting/internal/clitest"
)

func TestSmokeChecksTheRoutes(t *testing.T) {
	out := clitest.Run(t, main, "-smoke", "-addr", "127.0.0.1:0")
	if !strings.Contains(out, "/api/search -> 200 RateLimit-Limit=") || !strings.Contains(out, "OK: the server answered") {
		t.Fatalf("smoke output:\n%s", out)
	}
}

func TestServerRateLimitsUntilInterrupted(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-fail-mode", "closed")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	req, _ := http.NewRequest(http.MethodGet, "http://"+addr+"/api/search", nil)
	req.Header.Set("X-Tenant", "acme")
	req.Header.Set("X-User", "u1")
	resp, _ := clitest.Do(t, req)
	if resp.StatusCode != http.StatusOK || resp.Header.Get("RateLimit-Remaining") == "" {
		t.Errorf("GET /api/search = %d, RateLimit-Remaining %q", resp.StatusCode, resp.Header.Get("RateLimit-Remaining"))
	}
	stop()
}

func TestRunRejectsBadInput(t *testing.T) {
	if err := run("127.0.0.1:0", "sideways", false, true); err == nil {
		t.Error("run accepted an unknown fail mode")
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), "open", false, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}

func TestCheckReportsAServerThatIsDown(t *testing.T) {
	addr := clitest.FreeAddr(t)
	if err := check("http://" + addr); err == nil || !strings.Contains(err.Error(), "/health") {
		t.Errorf("check against nothing = %v", err)
	}
}
