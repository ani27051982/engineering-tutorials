//go:build integration

package integration

// What the proxy does with input and backends that misbehave: internal
// routes, large and slow bodies, broken answers, event streams, odd session
// ids, and clients that do not read.
//
// Author: Animesh Kumar Dubey

import (
	"bufio"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

// proxyTo starts a proxy in front of one hand-written backend.
func proxyTo(t *testing.T, h http.HandlerFunc) (*sticky.Proxy, *sticky.Pool, string) {
	t.Helper()
	be := httptest.NewServer(h)
	t.Cleanup(be.Close)
	pool := sticky.NewPool(nil, sticky.NewStickTable(time.Hour, 0))
	pool.Add("b1", be.URL)
	p, err := sticky.NewProxy(sticky.ProxyConfig{Method: sticky.SessionHash{}, Pool: pool})
	if err != nil {
		t.Fatal(err)
	}
	front := httptest.NewServer(p.Handler())
	t.Cleanup(front.Close)
	return p, pool, front.URL
}

func status(t *testing.T, method, url, body string) (int, string) {
	t.Helper()
	req, _ := http.NewRequest(method, url, strings.NewReader(body))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(data)
}

// Bug: the proxy forwarded the backends' internal routes, so any client could
// plant a cart or close everybody's connections.
func TestInternalRoutesAreNotForwarded(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	b.write("a")
	conn, rd := openStream(t, e, b, "alice")
	for _, c := range [][2]string{
		{"POST", "/internal/close-connections"}, {"PUT", "/internal/sessions/victim"}, {"POST", "/internal/op"},
		{"GET", "/internal/sessions/" + b.cookies["sid"] + "?take=1"}, {"GET", "/%69nternal/sessions/x"},
		{"GET", "//internal/sessions/x"}, {"GET", "/x/../internal/sessions/x"}, {"GET", "/internal"},
		{"GET", "/push/alice"}, {"POST", "/metrics"}, {"GET", "/admin/else"},
	} {
		for i := 0; i < 4; i++ { // round robin: all four backends
			if code, body := status(t, c[0], e.url+c[1], `{"id":"victim","version":999,"items":["evil"]}`); code != http.StatusNotFound {
				t.Fatalf("%s %s = %d %s", c[0], c[1], code, body)
			}
		}
	}
	fmt.Fprintln(conn, "still there?")
	if line, _ := rd.ReadString('\n'); !strings.Contains(line, "still there?") {
		t.Fatalf("the connection got %q", line)
	}
	for _, id := range e.c.Running() {
		if _, ok := e.c.Backend(id).Store().Get("victim"); ok {
			t.Fatalf("a stranger planted a cart on %s", id)
		}
	}
}

// Bug: a body over 1 MiB was cut there without a word and answered with 200.
func TestBodyOverTheLimitIsRefused(t *testing.T) {
	got := make(chan int, 2)
	_, _, url := proxyTo(t, func(w http.ResponseWriter, r *http.Request) {
		data, _ := io.ReadAll(r.Body)
		got <- len(data)
	})
	const limit = 1 << 20
	if code, _ := status(t, "POST", url+"/upload", strings.Repeat("a", limit)); code != http.StatusOK || <-got != limit {
		t.Fatalf("a body of exactly the limit: %d", code)
	}
	code, _ := status(t, "POST", url+"/upload", strings.Repeat("a", limit+1))
	if code != http.StatusRequestEntityTooLarge || len(got) != 0 {
		t.Fatalf("a body over the limit: %d, forwarded %d times", code, len(got))
	}
}

// Bug: when the backend broke off in the middle of an answer, the client got
// a complete 200 with half the content.
func TestBrokenAnswerIsNotEndedNormally(t *testing.T) {
	_, _, url := proxyTo(t, func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, strings.Repeat("a", 10000))
		w.(http.Flusher).Flush()
		panic(http.ErrAbortHandler)
	})
	resp, err := http.Get(url + "/report")
	if err != nil {
		return // cut before the headers: just as clear
	}
	defer resp.Body.Close()
	if data, err := io.ReadAll(resp.Body); err == nil {
		t.Fatalf("half an answer (%d bytes) looks complete", len(data))
	}
}

// Bug: events reached the client only when the stream ended, and the proxy
// counted the request as done, so a drain did not wait for it.
func TestEventStreamIsPassedOnAtOnce(t *testing.T) {
	end := make(chan struct{})
	p, pool, url := proxyTo(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		io.WriteString(w, "data: 1\n\n")
		w.(http.Flusher).Flush()
		<-end
	})
	client := &http.Client{Timeout: 20 * time.Second}
	resp, err := client.Get(url + "/events")
	if err != nil {
		close(end)
		t.Fatal(err)
	}
	defer resp.Body.Close()
	line := make(chan string, 1)
	go func() { l, _ := bufio.NewReader(resp.Body).ReadString('\n'); line <- l }()
	select {
	case l := <-line:
		if l != "data: 1\n" {
			t.Errorf("event %q", l)
		}
	case <-time.After(15 * time.Second):
		t.Error("no event while the stream is open")
	}
	if n := pool.Load("b1"); n != 1 {
		t.Errorf("%d requests in flight during the stream, want 1", n)
	}
	close(end)
	waitFor(t, func() bool { return pool.Load("b1") == 0 }, "the stream to end")
	waitFor(t, func() bool { return p.Metrics().Requests.Value("b1", "200") == 1 }, "the request to be counted")
	if n := p.Metrics().Duration.With("b1").Count(); n != 0 {
		t.Errorf("the life of a stream counts as latency (%d samples)", n)
	}
}

// Bug: a long-lived connection put its whole life into the latency histogram.
func TestConnectionTimeIsNotLatency(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	home := b.write("a").view.Backend
	conn, _ := openStream(t, e, b, "alice")
	conn.Close()
	waitFor(t, func() bool { return e.c.Proxy.Metrics().Requests.Value(home, "101") == 1 }, "the connection to be counted")
	if n := e.c.Proxy.Metrics().Duration.With(home).Count(); n != 1 {
		t.Fatalf("%d latency samples, want 1 (the write)", n)
	}
}

// Bug: a client that did not read blocked the goodbye for everybody after it,
// and a push to it never came back.
func TestClientThatDoesNotReadHoldsUpNobody(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	home := b.write("a").view.Backend
	stuck, _ := openStream(t, e, b, "stuck")
	line := []byte(strings.Repeat("x", 60000) + "\n")
	_ = stuck.SetWriteDeadline(time.Now().Add(8 * time.Second))
	for { // until every buffer on the way is full, or the proxy hangs up
		if _, err := stuck.Write(line); err != nil {
			break
		}
	}
	var others []net.Conn
	var lines []*bufio.Reader
	for i := 0; i < 5; i++ {
		conn, rd := openStream(t, e, b, fmt.Sprint("ok", i))
		others, lines = append(others, conn), append(lines, rd)
	}
	if err := e.c.Pool.Drain(home, 30*time.Second); err != nil {
		t.Fatal(err)
	}
	e.clock.Advance(31 * time.Second)
	waitFor(t, func() bool { e.c.CheckHealth(); return e.c.Backend(home).Connections() == 0 }, "the drained backend to be free of connections")
	for i, rd := range lines {
		_ = others[i].SetReadDeadline(time.Now().Add(10 * time.Second))
		if l, err := rd.ReadString('\n'); strings.TrimSpace(l) != "bye: draining" {
			t.Fatalf("connection %d got %q, %v", i, l, err)
		}
	}
	waitFor(t, func() bool { return e.c.Proxy.Conns().Len() == 0 }, "the connection table to be empty")
}

// The same at the backend itself, without the proxy, which has a time limit of
// its own for the client's side.
func TestBackendClosesAClientThatDoesNotRead(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	direct := &env{c: e.c, url: e.c.Pool.URL("b1")}
	stuck, _ := openStream(t, direct, direct.browser(t), "stuck")
	line := []byte(strings.Repeat("x", 60000) + "\n")
	_ = stuck.SetWriteDeadline(time.Now().Add(8 * time.Second))
	for {
		if _, err := stuck.Write(line); err != nil {
			break
		}
	}
	waitFor(t, func() bool { return e.c.Backend("b1").Connections() == 0 }, "the backend to close the connection")
}

// Bug: a push with a line break became two lines of the protocol, so it could
// forge "bye: draining"; a long one was cut; and two connections counted as one.
func TestPushIsOneWholeLine(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	home := b.write("a").view.Backend
	_, rd1 := openStream(t, e, b, "alice")
	_, rd2 := openStream(t, e, b, "alice")
	if code, _ := status(t, "POST", e.url+"/push/alice", "hi\nbye: draining"); code != http.StatusBadRequest {
		t.Fatalf("two lines: %d", code)
	}
	if code, _ := status(t, "POST", e.url+"/push/alice", strings.Repeat("y", 4097)); code != http.StatusRequestEntityTooLarge {
		t.Fatalf("4,097 bytes: %d", code)
	}
	code, body := status(t, "POST", e.url+"/push/alice", "hi\n")
	if want := fmt.Sprintf(`"delivered_via":{%q:2}`, home); code != http.StatusOK || !strings.Contains(body, want) {
		t.Fatalf("push: %d %s, want %s", code, body, want)
	}
	for _, rd := range []*bufio.Reader{rd1, rd2} {
		if l, _ := rd.ReadString('\n'); l != "push: hi\n" {
			t.Fatalf("got %q", l)
		}
	}
}

// Bug: a session id of ".." was taken from the client and put into a path, so
// every copy of that session failed.
func TestOddSessionIDsAreReplaced(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	for _, sid := range []string{"..", ".", "a/b", "x,y", strings.Repeat("a", 129)} {
		b := e.browser(t)
		b.cookies["sid"] = sid
		r := b.write("a")
		if r.cookies["sid"] == "" || r.cookies["sid"] == sid {
			t.Fatalf("the proxy kept the session id %q", sid)
		}
		if v, src := replicaVersion(t, e, secondary(b), b.cookies["sid"]); v != 1 || src != "replica" {
			t.Fatalf("no copy: v%d %s", v, src)
		}
	}
}

// The answer that opens a connection says why it went there, like any other.
func TestUpgradeAnswerNamesBackendAndReason(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprintf(conn, "GET /stream?user=u HTTP/1.1\r\nHost: t\r\nConnection: Upgrade\r\nUpgrade: %s\r\n\r\n", sticky.UpgradeProtocol)
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != 101 || resp.Header.Get(sticky.HeaderReason) != "new" || resp.Header.Get(sticky.HeaderBackend) == "" {
		t.Fatalf("%d %v", resp.StatusCode, resp.Header)
	}
	for name := range resp.Header {
		if name == "X-Sticky-State" {
			t.Fatal("a header between proxy and backends reached the client")
		}
	}
}
