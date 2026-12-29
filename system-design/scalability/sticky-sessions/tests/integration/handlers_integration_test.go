//go:build integration

package integration

// The split of the proxy's routes, the body timeout and the full store.
//
// Author: Animesh Kumar Dubey

import (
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

// Bug: there was only one handler, with the admin routes in it. Put on a
// public address as the guide showed it, it let anyone drain every backend.
func TestPublicHandlerHasNoAdminRoutes(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	public, admin := httptest.NewServer(e.c.Proxy.PublicHandler()), httptest.NewServer(e.c.Proxy.AdminHandler())
	defer public.Close()
	defer admin.Close()
	for _, c := range [][2]string{{"POST", "/admin/drain?node=b1"}, {"GET", "/admin/nodes"}, {"GET", "/admin/connections"}, {"GET", "/metrics"}, {"POST", "/push/alice"}} {
		if code, _ := status(t, c[0], public.URL+c[1], ""); code != http.StatusNotFound {
			t.Errorf("public %s %s = %d", c[0], c[1], code)
		}
	}
	if s := e.c.Pool.StateOf("b1"); s != sticky.StateUp {
		t.Fatalf("a visitor changed b1 to %s", s)
	}
	for _, path := range []string{"/health", "/session"} {
		if code, _ := status(t, "GET", public.URL+path, ""); code != http.StatusOK {
			t.Errorf("public GET %s = %d", path, code)
		}
	}
	if code, _ := status(t, "GET", admin.URL+"/session", ""); code != http.StatusNotFound {
		t.Errorf("the admin address serves traffic: %d", code)
	}
	if code, _ := status(t, "POST", admin.URL+"/admin/drain?node=b1", ""); code != http.StatusOK {
		t.Errorf("admin drain = %d", code)
	}
}

// Bug: a client that sent its headers and then stopped held a connection and
// a goroutine for ever.
func TestSlowBodyIsCutOff(t *testing.T) {
	pool := sticky.NewPool(nil, sticky.NewStickTable(time.Hour, 0))
	pool.Add("b1", "http://127.0.0.1:1")
	p, err := sticky.NewProxy(sticky.ProxyConfig{Method: sticky.SessionHash{}, Pool: pool, BodyTimeout: 50 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	front := httptest.NewServer(p.Handler())
	defer front.Close()
	conn, err := net.Dial("tcp", strings.TrimPrefix(front.URL, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprint(conn, "POST /upload HTTP/1.1\r\nHost: t\r\nContent-Length: 10\r\n\r\nabc")
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	answer, err := io.ReadAll(conn) // ends when the proxy hangs up
	if err != nil || !strings.HasPrefix(string(answer), "HTTP/1.1 408 ") {
		t.Fatalf("got %q, %v", answer, err)
	}
}

// A full backend starts no new cart, and drops none that it has.
func TestFullBackendKeepsItsCarts(t *testing.T) {
	cfg := syncCluster("cookie")
	cfg.Backends, cfg.MaxSessions = 1, 1
	e := newEnv(t, cfg)
	b := e.browser(t)
	b.write("a")
	other := e.browser(t)
	if r := other.do("POST", "/session/items?item=x"); r.code != http.StatusServiceUnavailable || r.header.Get("Retry-After") == "" {
		t.Fatalf("a full backend answered %d", r.code)
	}
	wantItems(t, b.write("b"), "on the full backend", "a", "b")
}

// Bug: a connection was put on the backend's list only after the client had
// its answer, so a push or the end of a drain right after that missed it.
func TestPushRightAfterOpeningArrives(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	b.write("a")
	for i := 0; i < 50; i++ {
		user := fmt.Sprint("u", i)
		_, rd := openStream(t, e, b, user)
		if code, body := status(t, "POST", e.url+"/push/"+user, "hi"); code != http.StatusOK {
			t.Fatalf("push %d: %d %s", i, code, body)
		}
		if l, _ := rd.ReadString('\n'); l != "push: hi\n" {
			t.Fatalf("push %d: got %q", i, l)
		}
	}
}
