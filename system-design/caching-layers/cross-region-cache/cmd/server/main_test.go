// Tests for the server command: they run its main as a user would.
//
// Author: Animesh Kumar Dubey
package main

import (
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
