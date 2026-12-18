package main

import (
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/load-shedding/internal/clitest"
)

// TestServerShedsByDeadline is the run-all smoke check: a browse answered
// as class normal, an order created, a search with a 1 ms deadline shed and
// counted, and /ready answering 200.
func TestServerShedsByDeadline(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-shards", "2", "-per-shard")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	browse, _ := http.NewRequest(http.MethodGet, base+"/browse/sku-1", nil)
	if resp, body := clitest.Do(t, browse); resp.StatusCode != 200 || resp.Header.Get("X-Class") != "normal" {
		t.Fatalf("GET /browse/sku-1 = %d, class %q: %s", resp.StatusCode, resp.Header.Get("X-Class"), body)
	}
	order, _ := http.NewRequest(http.MethodPost, base+"/checkout", strings.NewReader(`{"item":"sku-1","qty":1}`))
	order.Header.Set("Idempotency-Key", "test-1")
	if _, body := clitest.Do(t, order); !strings.Contains(body, `"order_id"`) {
		t.Fatalf("POST /checkout: %s", body)
	}
	search, _ := http.NewRequest(http.MethodGet, base+"/search?q=lamp", nil)
	search.Header.Set("X-Deadline-Ms", "1")
	if resp, _ := clitest.Do(t, search); resp.Header.Get("X-Shed-Reason") != "deadline" {
		t.Fatalf("a search with a 1 ms deadline was not shed: %d %q", resp.StatusCode, resp.Header.Get("X-Shed-Reason"))
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, "requests_shed_total{class=\"normal\",reason=\"deadline\"} 1\n") {
		t.Errorf("/metrics does not count the shed search:\n%s", metrics)
	}
	if code, _ := clitest.Get(t, base+"/ready"); code != 200 {
		t.Errorf("/ready = %d", code)
	}
	out := stop()
	if !strings.Contains(out, "shop API on "+base+": strategy ") || !strings.Contains(out, "2 shard(s)") || !strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

func TestServerWithAnUnboundedQueue(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-strategy", "none", "-quiet")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	if out := stop(); !strings.Contains(out, "strategy none") || !strings.Contains(out, "queue unbounded") {
		t.Errorf("output:\n%s", out)
	}
}

func TestRunRejectsBadInput(t *testing.T) {
	if err := run("127.0.0.1:0", "coin-flip", 4, time.Millisecond, 1, false, true); err == nil {
		t.Error("run accepted an unknown strategy")
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), "full", 4, time.Millisecond, 1, false, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
