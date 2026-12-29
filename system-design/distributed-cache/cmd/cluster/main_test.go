package main

import (
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/distributed-cache/internal/clitest"
)

// TestDemoRunsBothParts runs the whole demo with a short part 1 and checks
// the lines that do not depend on timing or ports.
func TestDemoRunsBothParts(t *testing.T) {
	out := clitest.Run(t, main, "-quiet", "-addr", clitest.FreeAddr(t), "-reads", "200")
	for _, want := range []string{
		"== part 1: client-side replication and cache-aside ==",
		"stopped node b\nnode b down:",
		", 0 errors\n",
		"== part 2: cluster mode (synchronous primary/replica replication, RF 2) ==",
		"wrote 300 keys (sync, RF 2): 300 of 300 keys read back, map epoch 1, client read errors 0",
		"coordinator moved to epoch 2, members a,c",
		"after failover:              300 of 300 keys read back, map epoch 2",
		"epoch 3, members a,c,d",
		"after the warm join:         300 of 300 keys read back, map epoch 3, client read errors 0",
		"cluster client: 900 gets, 900 hits",
		`dcache_cluster_epoch{node="a"} 3`,
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output lacks %q:\n%s", want, out)
		}
	}
}

// TestServeStoresAndServesAKey is the run-all smoke check: serve mode
// without the demo, one PUT and one GET, and the hit in /metrics.
func TestServeStoresAndServesAKey(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-serve", "-no-demo", "-addr", addr)
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	// Node a answers a moment before the coordinator has sent it the map;
	// until then it accepts no write.
	for deadline := time.Now().Add(20 * time.Second); ; time.Sleep(20 * time.Millisecond) {
		put, _ := http.NewRequest(http.MethodPut, base+"/cache/user:0?version=1&ttl_ms=60000&epoch=1", strings.NewReader("smoke"))
		resp, body := clitest.Do(t, put)
		if resp.StatusCode/100 == 2 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("PUT = %d %q", resp.StatusCode, body)
		}
	}
	if code, body := clitest.Get(t, base+"/cache/user:0"); code != 200 || strings.TrimSpace(body) != "smoke" {
		t.Fatalf("GET = %d %q", code, body)
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, `dcache_ops_total{op="get",result="hit"} 1`) {
		t.Errorf("/metrics did not count the hit:\n%s", metrics)
	}
	out := stop()
	if !strings.Contains(out, "serving cluster mode on "+base+" (map epoch 1, members a,b,c); Ctrl-C to stop") {
		t.Errorf("output:\n%s", out)
	}
}

func TestJumpClockMovesForward(t *testing.T) {
	c := &jumpClock{}
	before := c.Now()
	c.Advance(time.Hour)
	if d := c.Now().Sub(before); d < time.Hour {
		t.Errorf("advanced by %v, want at least an hour", d)
	}
}
