// Tests for the server command: they run its main as a user would.
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/clitest"
)

// TestServerServesThreeRegions is the run-all smoke check: after a write in
// eu-west, a read there finds the marker, and the writer's token gets the
// new value in ap-south while other users still see the old one.
func TestServerServesThreeRegions(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-lag", "1h", "-db-latency", "1ms")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	req, _ := http.NewRequest(http.MethodPut, base+"/regions/eu-west/items/item-1", strings.NewReader("new value"))
	resp, body := clitest.Do(t, req)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("PUT: %d %s", resp.StatusCode, body)
	}
	if _, body := clitest.Get(t, base+"/regions/eu-west/items/item-1"); !strings.Contains(body, `"why":"marker"`) {
		t.Errorf("eu-west: %s", body)
	}
	if _, body := clitest.Get(t, base+"/regions/ap-south/items/item-1"); !strings.Contains(body, `"stale":true`) {
		t.Errorf("ap-south without the token: %s", body)
	}
	req, _ = http.NewRequest(http.MethodGet, base+"/regions/ap-south/items/item-1", nil)
	req.Header.Set("X-Freshness-Token", resp.Header.Get("X-Freshness-Token"))
	if _, body := clitest.Do(t, req); !strings.Contains(body, `"value":"new value"`) {
		t.Errorf("ap-south with the token: %s", body)
	}
	out := stop()
	for _, want := range []string{"cross-region-cache service on " + base, "lag 1h0m0s, mode both", `"msg":"request"`, "drained, bye"} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

// TestStaleLimitFlag: with a limit below the lag, no far region may answer
// from its own copies, and the reason is in the answer.
func TestStaleLimitFlag(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet", "-lag", "1h", "-stale-limit", "1m")
	defer stop()
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	if _, body := clitest.Get(t, "http://"+addr+"/regions/eu-west/items/item-1"); !strings.Contains(body, `"source":"main","why":"too_old"`) {
		t.Errorf("eu-west is an hour behind and may be a minute: %s", body)
	}
}

// Bug: the server had no time limit for a request's body. A client that sent
// the headers of a PUT and then nothing held its connection for ever.
func TestHalfARequestIsCutOff(t *testing.T) {
	readTimeout = 200 * time.Millisecond
	defer func() { readTimeout = 10 * time.Second }()
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet")
	defer stop()
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprintf(conn, "PUT /regions/eu-west/items/item-1 HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nhalf")
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	answer, err := io.ReadAll(conn) // ends when the server closes the connection
	if err != nil {
		t.Fatalf("still open after 20 s: %v", err)
	}
	if strings.Contains(string(answer), " 200 OK") {
		t.Fatalf("half a value was stored: %s", answer)
	}
}

// Bug: a stop waited no longer than a request may take to arrive. A client
// that had sent half of one made the stop run out of time and exit with 1.
// (Shutdown looks for finished connections only every half second.)
func TestAStopOutlastsHalfARequest(t *testing.T) {
	if shutdownGrace < readTimeout+time.Second {
		t.Fatalf("a request may take %v to arrive, but a stop waits only %v", readTimeout, shutdownGrace)
	}
}

func TestExitStatusForABadModeAndABusyAddress(t *testing.T) {
	code := 0
	exit = func(c int) { code = c }
	defer func() { exit = os.Exit }()
	clitest.Run(t, main, "-mode", "maybe", "-quiet")
	if code != 1 {
		t.Errorf("exit status %d for a bad mode", code)
	}
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	svc, err := cr.NewService(cr.ServiceConfig{})
	if err != nil {
		t.Fatal(err)
	}
	if err := serve(busy.Addr().String(), svc, time.Second, cr.ModeBoth); err == nil {
		t.Error("serve listened on an address that is in use")
	}
}
