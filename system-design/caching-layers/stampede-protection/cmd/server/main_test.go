package main

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"testing"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
	"tutorials/system-design/caching-layers/stampede-protection/internal/clitest"
)

// TestServerRecomputesOnceUnderALease is the run-all smoke check: a miss is
// recomputed, the next read hits, and after an expiry 20 concurrent reads
// over four instances all get an answer.
func TestServerRecomputesOnceUnderALease(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-db-latency", "20ms", "-lock-latency", "1ms", "-lock-timeout", "1s")
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	if _, body := clitest.Get(t, base+"/items/item-1?mode=lease"); !strings.Contains(body, `"source":"recomputed"`) {
		t.Fatalf("first read: %s", body)
	}
	if _, body := clitest.Get(t, base+"/items/item-1?mode=lease"); !strings.Contains(body, `"source":"hit"`) {
		t.Fatalf("second read: %s", body)
	}
	req, _ := http.NewRequest(http.MethodPost, base+"/admin/expire?key=item-1", nil)
	if resp, body := clitest.Do(t, req); resp.StatusCode/100 != 2 {
		t.Fatalf("POST /admin/expire = %d %q", resp.StatusCode, body)
	}
	var wg sync.WaitGroup
	codes := make(chan int, 20)
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			resp, err := clitest.Client.Get(base + "/items/item-1?mode=lease&instance=" + string(rune('0'+i%4)))
			if err != nil {
				codes <- 0
				return
			}
			resp.Body.Close()
			codes <- resp.StatusCode
		}(i)
	}
	wg.Wait()
	close(codes)
	for c := range codes {
		if c != 200 {
			t.Errorf("a concurrent read answered %d", c)
		}
	}
	out := stop()
	if !strings.Contains(out, "stampede-protection service on "+base+" (4 app instances") || !strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

func TestServeReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	svc, err := sp.NewService(sp.ServiceConfig{Instances: 1, Shards: 1, TTL: time.Second, DBLatency: time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()
	if err := serve(busy.Addr().String(), svc, 1, time.Second, time.Millisecond); err == nil {
		t.Error("serve listened on an address that is in use")
	}
}
