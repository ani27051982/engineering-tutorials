package main

import (
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
	"tutorials/system-design/full-systems/food-delivery/internal/clitest"
)

const order = `{"customer_id":"test","restaurant_id":"blr-r0285","items":[{"item_id":"i01","qty":1}],"drop":{"lat":12.9716,"lng":77.5946}}`

// TestServerTakesAnOrder is the run-all smoke check: search, a menu read
// that misses the cache, a quote, an order, its idempotent replay, the
// payment captured by the background loop, and the order in /metrics.
func TestServerTakesAnOrder(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-start-at", "19:30", "-tick", "50ms")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	if _, body := clitest.Get(t, base+"/v1/restaurants/search?city=bengaluru&lat=12.9716&lng=77.5946&q=biryani"); !strings.Contains(body, `"id":"blr-r0285"`) {
		t.Fatalf("search did not find blr-r0285: %s", body)
	}
	menu, _ := http.NewRequest(http.MethodGet, base+"/v1/restaurants/blr-r0285/menu", nil)
	if resp, _ := clitest.Do(t, menu); resp.Header.Get("X-Cache") != "miss" {
		t.Errorf("the first menu read had X-Cache %q, want miss", resp.Header.Get("X-Cache"))
	}
	quote, _ := http.NewRequest(http.MethodPost, base+"/v1/quote", strings.NewReader(order))
	if _, body := clitest.Do(t, quote); !strings.Contains(body, `"total_paise"`) {
		t.Fatalf("POST /v1/quote: %s", body)
	}
	for i, wantReplay := range []string{"", "true"} {
		req, _ := http.NewRequest(http.MethodPost, base+"/v1/orders", strings.NewReader(order))
		req.Header.Set("Idempotency-Key", "test-1")
		resp, body := clitest.Do(t, req)
		if !strings.Contains(body, `"id":"blr-o000001"`) || resp.Header.Get("Idempotent-Replay") != wantReplay {
			t.Fatalf("POST /v1/orders #%d = %d %q, Idempotent-Replay %q", i+1, resp.StatusCode, body, resp.Header.Get("Idempotent-Replay"))
		}
	}
	deadline := time.Now().Add(20 * time.Second)
	for {
		if _, body := clitest.Get(t, base+"/v1/orders/blr-o000001"); strings.Contains(body, `"payment":"captured"`) {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the payment was not captured within 20 s")
		}
		time.Sleep(50 * time.Millisecond)
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, "orders_placed_total{city=\"blr\"} 1\n") {
		t.Errorf("/metrics does not count the order:\n%s", metrics)
	}
	out := stop()
	if !strings.Contains(out, "food-delivery API on "+base+": cities ") || !strings.Contains(out, "clock 19:30 IST") || !strings.Contains(out, "server stopped") {
		t.Errorf("output:\n%s", out)
	}
}

func TestServerOnTheWallClock(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-start-at", "now", "-quiet")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	if out := stop(); !strings.Contains(out, "food-delivery API on http://"+addr) {
		t.Errorf("output:\n%s", out)
	}
}

func TestRunReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), time.Second, time.Second, true, fd.RealClock()); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
