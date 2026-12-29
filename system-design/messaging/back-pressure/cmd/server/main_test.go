package main

import (
	"bufio"
	"fmt"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
	"tutorials/system-design/messaging/back-pressure/internal/clitest"
)

func events(n int) string {
	parts := make([]string, n)
	for i := range parts {
		parts[i] = fmt.Sprintf(`{"key":"k%d"}`, i)
	}
	return "[" + strings.Join(parts, ",") + "]"
}

func post(t *testing.T, url, tenant, body string) (*http.Response, string) {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, url, strings.NewReader(body))
	if tenant != "" {
		req.Header.Set("X-Tenant", tenant)
	}
	return clitest.Do(t, req)
}

// TestServerPushesBack is the run-all smoke check: one event accepted, a
// noisy tenant limited at the edge (429), and a paused sink filling every
// queue until the API answers 503 with Retry-After.
func TestServerPushesBack(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-quiet", "-addr", addr, "-entry", "50", "-stage", "16", "-submit-wait", "1s",
		"-edge-rate", "100", "-edge-burst", "200")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	if _, body := post(t, base+"/events", "t1", `{"key":"order-1"}`); !strings.Contains(body, `"accepted":1`) {
		t.Fatalf("one event: %s", body)
	}
	if resp, _ := post(t, base+"/events", "noisy", events(200)); resp.StatusCode != 202 {
		t.Fatalf("the noisy tenant's first 200 events got %d, want 202", resp.StatusCode)
	}
	if resp, _ := post(t, base+"/events", "noisy", events(200)); resp.StatusCode != 429 {
		t.Fatalf("the noisy tenant's next 200 events got %d, want 429", resp.StatusCode)
	}
	if resp, _ := post(t, base+"/admin/sink?pause=true", "", ""); resp.StatusCode/100 != 2 {
		t.Fatalf("pause the sink: %d", resp.StatusCode)
	}
	code := 0
	for i := 0; i < 4 && code != 503; i++ {
		resp, _ := post(t, base+"/events", "t2", events(50))
		code = resp.StatusCode
	}
	if code != 503 {
		t.Fatalf("a paused sink never made POST /events answer 503 (last %d)", code)
	}
	if resp, _ := post(t, base+"/events", "t3", `{"key":"x"}`); resp.Header.Get("Retry-After") != "1" {
		t.Errorf("the 503 had Retry-After %q", resp.Header.Get("Retry-After"))
	}
	_, metrics := clitest.Get(t, base+"/metrics")
	if !strings.Contains(metrics, "pipeline_queue_depth{stage=\"entry\"} 50\n") {
		t.Errorf("/metrics does not show the entry queue full:\n%s", metrics)
	}
	if resp, _ := post(t, base+"/admin/sink?pause=false", "", ""); resp.StatusCode/100 != 2 {
		t.Fatalf("resume the sink: %d", resp.StatusCode)
	}
	out := stop()
	if !strings.Contains(out, "entry policy block, vegas limit") || !strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

// TestServerSpillsToDisk runs the spill policy (with its own temporary
// directory), a static limit and no edge limit.
func TestServerSpillsToDisk(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-policy", "spill", "-limit", "static", "-edge-rate", "0")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	if resp, body := post(t, base+"/events", "t1", events(10)); resp.StatusCode != 202 {
		t.Fatalf("POST /events = %d %q", resp.StatusCode, body)
	}
	out := stop()
	if !strings.Contains(out, "entry policy spill, static limit") || !strings.Contains(out, "edge limit off") {
		t.Errorf("output:\n%s", out)
	}
}

// TestShutdownDrainsAlthoughAClientNeverFinishes: a request that never ends
// used to eat the time meant for the pipeline, and what was queued was lost.
func TestShutdownDrainsAlthoughAClientNeverFinishes(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 1, Base: time.Millisecond})
	sink.Pause()
	svc, err := bp.NewService(bp.ServiceConfig{Pipeline: bp.PipelineConfig{EntryPolicy: bp.Block, Sink: sink}})
	if err != nil {
		t.Fatal(err)
	}
	svc.Start()
	defer svc.Stop()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := newHTTPServer(svc.Handler(), time.Second)
	go func() { _ = srv.Serve(ln) }()
	if resp, _ := post(t, "http://"+ln.Addr().String()+"/events", "a", events(100)); resp.StatusCode != 202 {
		t.Fatal(resp.StatusCode)
	}
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	// The server asks for the body once the handler reads it: it is in there now.
	fmt.Fprint(conn, "POST /events HTTP/1.1\r\nHost: x\r\nExpect: 100-continue\r\nContent-Length: 100\r\n\r\n")
	if line, err := bufio.NewReader(conn).ReadString('\n'); err != nil || !strings.Contains(line, "100") {
		t.Fatal(line, err)
	}
	if err := shutdown(srv, svc, time.Millisecond, 5*time.Millisecond); err == nil {
		t.Error("100 accepted events are lost, and shutdown reports no error")
	}
	sink.Resume()
	if err := shutdown(srv, svc, time.Millisecond, 20*time.Second); err != nil {
		t.Error(err)
	}
	if n := sink.Stats().Writes; n != 100 {
		t.Errorf("%d of 100 accepted events written", n)
	}
}

func TestServerHasTimeLimits(t *testing.T) {
	srv := newHTTPServer(http.NotFoundHandler(), 3*time.Second)
	if srv.ReadHeaderTimeout <= 0 || srv.ReadTimeout <= 0 || srv.IdleTimeout < time.Minute {
		t.Errorf("header %v, read %v, idle %v", srv.ReadHeaderTimeout, srv.ReadTimeout, srv.IdleTimeout)
	}
	if srv.WriteTimeout <= srv.ReadTimeout+3*time.Second {
		t.Errorf("a write timeout of %v cuts off requests that wait for room", srv.WriteTimeout)
	}
}

func TestRunRejectsBadOptions(t *testing.T) {
	good := options{addr: "127.0.0.1:0", policy: "block", limit: "vegas", limitN: 20, sinkSlots: 2,
		sinkLatency: time.Millisecond, entry: 10, stage: 4, submitWait: time.Millisecond, quiet: true}
	bad := good
	bad.policy = "shrug"
	if err := run(bad); err == nil {
		t.Error("run accepted an unknown policy")
	}
	bad = good
	bad.limit = "psychic"
	if err := run(bad); err == nil {
		t.Error("run accepted an unknown limit")
	}
	bad = good
	bad.limitN = 0
	if err := run(bad); err == nil {
		t.Error("run accepted a limit that never lets a write run")
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	bad = good
	bad.addr = busy.Addr().String()
	if err := run(bad); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
