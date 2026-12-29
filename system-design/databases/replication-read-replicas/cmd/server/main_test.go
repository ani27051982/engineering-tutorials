package main

import (
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/clitest"
)

// TestServerQuorumWriteAndSessionRead is the run-all smoke check: a quorum
// PUT returns a session token, and a session read with it sees the write.
func TestServerQuorumWriteAndSessionRead(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-mode", "semisync")
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	put, _ := http.NewRequest(http.MethodPut, base+"/kv/cart:7?mode=quorum", strings.NewReader("1 book"))
	resp, body := clitest.Do(t, put)
	tok := resp.Header.Get("X-Session-LSN")
	if resp.StatusCode != 200 || tok == "" {
		t.Fatalf("PUT = %d %q, X-Session-LSN %q", resp.StatusCode, body, tok)
	}
	get, _ := http.NewRequest(http.MethodGet, base+"/kv/cart:7?consistency=session", nil)
	get.Header.Set("X-Session-LSN", tok)
	if _, body := clitest.Do(t, get); !strings.Contains(body, `"value":"1 book"`) {
		t.Fatalf("session read: %s", body)
	}
	if _, body := clitest.Get(t, base+"/replicas"); !strings.Contains(body, `"primary":"primary"`) {
		t.Errorf("/replicas: %s", body)
	}
	_, metrics := clitest.Get(t, base+"/metrics")
	if !strings.Contains(metrics, "repl_commits_total{mode=\"quorum\",result=\"committed\"} 1\n") {
		t.Errorf("/metrics does not count the quorum commit:\n%s", metrics)
	}
	out := stop()
	if !strings.Contains(out, "replicated KV on "+base+" (1 primary + 3 replicas, semisync commits)") || !strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

func TestServeReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	svc := repl.NewService(repl.ServiceConfig{Replicas: 1, Mode: repl.Async, LeaseTTL: time.Second, LagThreshold: time.Second})
	defer svc.Close()
	if err := serve(busy.Addr().String(), svc, 1, repl.Async); err == nil {
		t.Error("serve listened on an address that is in use")
	}
}

// Bug: only the headers had a time limit, so a client that sent half a body
// held a connection for ever, and Ctrl-C waited its full 10 s for it.
func TestAClientThatStopsMidRequestIsDropped(t *testing.T) {
	srv := newHTTPServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = io.ReadAll(r.Body) }))
	if srv.ReadHeaderTimeout <= 0 || srv.ReadTimeout <= 0 || srv.ReadTimeout > time.Minute || srv.IdleTimeout <= time.Minute || srv.MaxHeaderBytes <= 0 {
		t.Fatalf("limits: header %v, read %v, idle %v, %d header bytes", srv.ReadHeaderTimeout, srv.ReadTimeout, srv.IdleTimeout, srv.MaxHeaderBytes)
	}
	srv.ReadTimeout = 50 * time.Millisecond // the same server, only less patient
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_ = conn.SetReadDeadline(time.Now().Add(30 * time.Second))
	_, _ = io.WriteString(conn, "PUT /kv/a HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nab")
	if _, err := io.ReadAll(conn); err != nil {
		t.Fatalf("still open: %v", err)
	}
}
