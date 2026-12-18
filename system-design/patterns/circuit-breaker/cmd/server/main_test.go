package main

import (
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/patterns/circuit-breaker/internal/clitest"
)

// TestServerOpensTheBreakerAndFallsBack is the run-all smoke check: a call
// answered by the dependency, then a broken dependency opens the price
// breaker and the next call is answered from the cache.
func TestServerOpensTheBreakerAndFallsBack(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr)
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	if _, body := clitest.Get(t, base+"/price/sku-1"); !strings.Contains(body, `"source":"primary"`) {
		t.Fatalf("GET /price/sku-1 not answered by the dependency: %s", body)
	}
	req, _ := http.NewRequest(http.MethodPost, base+"/admin/downstream?route=price&mode=fail", nil)
	if resp, body := clitest.Do(t, req); resp.StatusCode != 200 || !strings.Contains(body, "downstream price is now fail") {
		t.Fatalf("POST /admin/downstream = %d %q", resp.StatusCode, body)
	}
	bad, _ := http.NewRequest(http.MethodPost, base+"/admin/downstream?route=price&mode=sideways", nil)
	if resp, _ := clitest.Do(t, bad); resp.StatusCode != http.StatusBadRequest {
		t.Errorf("an unknown mode answered %d, want 400", resp.StatusCode)
	}
	for i := 0; i < 25; i++ {
		clitest.Get(t, base+"/price/sku-1")
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, `GET /price/{sku}",state="open"} 1`) {
		t.Errorf("/metrics does not show the price breaker open:\n%s", metrics)
	}
	if _, body := clitest.Get(t, base+"/price/sku-1"); !strings.Contains(body, `"source":"cache"`) {
		t.Errorf("the open breaker did not fall back to the cache: %s", body)
	}
	out := stop()
	if !strings.Contains(out, "breakers per endpoint, count window") || !strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

func TestServerWithAGivenDownstreamAndTimeWindows(t *testing.T) {
	dep := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.Write([]byte(`{"sku":"sku-1","price":1}`))
	}))
	defer dep.Close()
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-downstream", dep.URL, "-scope", "host", "-window", "time", "-quiet")
	clitest.WaitHTTP(t, "http://"+addr+"/metrics", 20*time.Second)
	if code, _ := clitest.Get(t, "http://"+addr+"/admin/downstream"); code == 200 {
		t.Error("the admin route exists although the downstream is not the in-process fake")
	}
	out := stop()
	if !strings.Contains(out, "breakers per host, time window") || !strings.Contains(out, "downstream "+dep.URL) {
		t.Errorf("output:\n%s", out)
	}
}

func TestRunRejectsBadFlags(t *testing.T) {
	if err := run("127.0.0.1:0", "http://127.0.0.1:1", "endpoint", "sliding", true); err == nil || !strings.Contains(err.Error(), "-window") {
		t.Errorf("bad -window: %v", err)
	}
	if err := run("127.0.0.1:0", "http://127.0.0.1:1", "planet", "count", true); err == nil || !strings.Contains(err.Error(), "-scope") {
		t.Errorf("bad -scope: %v", err)
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), "http://127.0.0.1:1", "endpoint", "count", true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
