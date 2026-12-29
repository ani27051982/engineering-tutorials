package main

import (
	"io"
	"net"
	"net/http"
	"regexp"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/full-systems/collaborative-editing/internal/clitest"
)

func post(t *testing.T, url, user, body string) (int, string) {
	t.Helper()
	req, err := http.NewRequest(http.MethodPost, url, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if user != "" {
		req.Header.Set("X-User", user)
	}
	resp, out := clitest.Do(t, req)
	return resp.StatusCode, out
}

// TestServerSurvivesAFailover is the run-all smoke check: an editor's op is
// acknowledged, a viewer's is refused, the owner crashes, another server takes
// over with the edit intact, the resend is a duplicate, and /metrics says so.
func TestServerSurvivesAFailover(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	doc := base + "/docs/welcome"
	stop := clitest.Background(t, main, "-addr", addr, "-lease-ttl", "300ms")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	const op = `{"client":"smoke","seq":1,"rev":0,"op":[12,"!"]}`
	code, out := post(t, doc+"/ops", "bob", op)
	m := regexp.MustCompile(`"node":"([a-z0-9]+)"`).FindStringSubmatch(out)
	if code != 200 || !strings.Contains(out, `"rev":1`) || m == nil {
		t.Fatalf("bob's edit = %d %s", code, out)
	}
	if code, out := post(t, doc+"/ops", "dave", `{"client":"d","seq":1,"rev":1,"op":[13,"?"]}`); code != 403 {
		t.Fatalf("dave's edit = %d %s, want 403", code, out)
	}
	if code, out := post(t, base+"/admin/crash?node="+m[1], "", ""); code != 200 {
		t.Fatalf("crash %s = %d %s", m[1], code, out)
	}
	deadline := time.Now().Add(10 * time.Second)
	for {
		req, _ := http.NewRequest(http.MethodGet, doc, nil)
		req.Header.Set("X-User", "alice")
		if resp, body := clitest.Do(t, req); resp.StatusCode == 200 {
			if !strings.Contains(body, `"text":"Hello, world!"`) {
				t.Fatalf("after the failover: %s", body)
			}
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("no new owner within 10 s")
		}
		time.Sleep(50 * time.Millisecond)
	}
	code, out = post(t, doc+"/ops", "bob", op)
	n := regexp.MustCompile(`"node":"([a-z0-9]+)"`).FindStringSubmatch(out)
	if code != 200 || !strings.Contains(out, `"dup":true`) || n == nil || n[1] == m[1] {
		t.Fatalf("resend = %d %s", code, out)
	}
	_, metrics := clitest.Get(t, base+"/metrics")
	for _, want := range []string{
		`collab_failovers_total{to="` + n[1] + `"} 1` + "\n",
		`collab_ops_total{outcome="applied"} 1` + "\n",
		`collab_ops_total{outcome="duplicate"} 1` + "\n",
		`collab_ops_total{outcome="forbidden"} 1` + "\n",
	} {
		if !strings.Contains(metrics, want) {
			t.Errorf("/metrics lacks %q", want)
		}
	}
	log := stop()
	if !strings.Contains(log, "collaborative editing on "+base+" (3 document servers, lease TTL 300ms, ack-before-log false)") ||
		!strings.Contains(log, "bye") || !strings.Contains(log, `"msg"`) {
		t.Errorf("output:\n%s", log)
	}
}

func TestQuietServer(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet", "-nodes", "2", "-ack-before-log")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	clitest.Get(t, "http://"+addr+"/health")
	out := stop()
	if strings.Contains(out, `"msg"`) || !strings.Contains(out, "2 document servers") || !strings.Contains(out, "ack-before-log true") {
		t.Errorf("output:\n%s", out)
	}
}

// Bug: open streams and waiting long-polls were not told about the shutdown.
// The server then needed the full 5 s and ended with an error.
func TestStoppingEndsAnOpenStreamCleanly(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	req, err := http.NewRequest(http.MethodGet, "http://"+addr+"/docs/welcome/events?since=0", nil)
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("X-User", "alice")
	resp, err := (&http.Client{}).Do(req) // returns with the headers: the stream is open
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if out := stop(); !strings.Contains(out, "bye") {
		t.Errorf("output:\n%s", out)
	}
	if b, err := io.ReadAll(resp.Body); err != nil {
		t.Errorf("the stream was cut off after %q: %v", b, err)
	}
}

func TestRunReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), 3, time.Second, false, 100, 1000, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}
