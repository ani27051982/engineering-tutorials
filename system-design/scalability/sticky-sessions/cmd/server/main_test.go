package main

import (
	"io"
	"net"
	"net/http"
	"net/http/cookiejar"
	"regexp"
	"strings"
	"testing"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
	"tutorials/system-design/scalability/sticky-sessions/internal/clitest"
)

var backendRe = regexp.MustCompile(`"backend":"([a-z0-9]*)"`)

// TestServerKeepsTheCartAcrossACrash is the run-all smoke check: three
// writes stick to one backend; when it is killed the next read is served
// elsewhere with the cart intact, after one retried connection.
func TestServerKeepsTheCartAcrossACrash(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr)
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)

	jar, _ := cookiejar.New(nil)
	client := &http.Client{Jar: jar, Timeout: 10 * time.Second, Transport: &http.Transport{DisableKeepAlives: true}}
	do := func(method, url string) string {
		t.Helper()
		req, _ := http.NewRequest(method, url, nil)
		resp, err := client.Do(req)
		if err != nil {
			t.Fatalf("%s %s: %v", method, url, err)
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		if resp.StatusCode != 200 {
			t.Fatalf("%s %s = %d %s", method, url, resp.StatusCode, b)
		}
		m := backendRe.FindStringSubmatch(string(b))
		if m == nil {
			t.Fatalf("no backend in %s", b)
		}
		return m[1]
	}
	home := do(http.MethodPost, base+"/session/items?item=book")
	for _, item := range []string{"pen", "lamp"} {
		if b := do(http.MethodPost, base+"/session/items?item="+item); b != home {
			t.Fatalf("the cart moved from %s to %s", home, b)
		}
	}
	kill, _ := http.NewRequest(http.MethodPost, base+"/admin/kill?node="+home, nil)
	if resp, body := clitest.Do(t, kill); resp.StatusCode != 200 || body != "killed "+home+"\n" {
		t.Fatalf("kill = %d %q", resp.StatusCode, body)
	}
	if b := do(http.MethodGet, base+"/session"); b == home {
		t.Fatalf("still served by the killed backend %s", home)
	}
	_, metrics := clitest.Get(t, base+"/metrics")
	if !strings.Contains(metrics, "sticky_retries_total{outcome=\"retried\"} 1\n") {
		t.Errorf("/metrics does not show the retry:\n%s", metrics)
	}
	for _, c := range []struct {
		path string
		code int
	}{
		{"/admin/kill?node=nobody", http.StatusNotFound},
		{"/admin/restart?node=" + home, http.StatusOK},
		{"/admin/restart?node=" + home, http.StatusConflict}, // already running again
		{"/admin/add", http.StatusOK},
	} {
		req, _ := http.NewRequest(http.MethodPost, base+c.path, nil)
		if resp, body := clitest.Do(t, req); resp.StatusCode != c.code {
			t.Errorf("POST %s = %d %q, want %d", c.path, resp.StatusCode, body, c.code)
		}
	}
	time.Sleep(1100 * time.Millisecond) // one health-check round
	out := stop()
	if !strings.Contains(out, "sticky proxy on "+base+" (method cookie, 4 backends, sync replication, migration true)") ||
		!strings.Contains(out, "drained, bye") {
		t.Errorf("output:\n%s", out)
	}
}

func TestRunRejectsBadInput(t *testing.T) {
	if err := run("127.0.0.1:0", "cookie", 1.25, 2, sticky.Replication("telepathy"), true, true); err == nil {
		t.Error("run accepted an unknown replication mode")
	}
	if err := run("127.0.0.1:0", "dice", 1.25, 2, sticky.ReplicateNone, true, true); err == nil {
		t.Error("run accepted an unknown method")
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), "cookie", 1.25, 2, sticky.ReplicateAsync, false, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
