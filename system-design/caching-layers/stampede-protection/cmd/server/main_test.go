package main

import (
	"fmt"
	"io"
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
// over four instances all get an answer from one recompute.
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
	_, metrics := clitest.Get(t, base+"/metrics")
	if !strings.Contains(metrics, `cache_recomputes_total{mode="lease",reason="expired"} 1`+"\n") {
		t.Errorf("not exactly one recompute for the expiry:\n%s", metrics)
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

// A client that announces a body and never sends it gets an answer and
// loses its connection. Before the server had read timeouts, it held the
// connection for ever and made the drain at shutdown fail.
func TestUnfinishedBodyIsAnsweredAndClosed(t *testing.T) {
	svc, err := sp.NewService(sp.ServiceConfig{LoadTimeout: 50 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()
	srv := newServer(svc, 50*time.Millisecond)
	if srv.IdleTimeout <= 0 || srv.WriteTimeout <= srv.ReadTimeout || srv.ReadTimeout <= svc.LoadTimeout() {
		t.Fatalf("timeouts: read %v, write %v, idle %v", srv.ReadTimeout, srv.WriteTimeout, srv.IdleTimeout)
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	c, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	fmt.Fprint(c, "POST /admin/flush HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nabc")
	_ = c.SetReadDeadline(time.Now().Add(20 * time.Second))
	answer, err := io.ReadAll(c) // until the server closes the connection
	if err != nil || !strings.HasPrefix(string(answer), "HTTP/1.1 200") {
		t.Fatalf("answer %q, %v", answer, err)
	}
}
