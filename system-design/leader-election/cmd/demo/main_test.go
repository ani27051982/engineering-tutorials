package main

import (
	"net/http"
	"regexp"
	"strconv"
	"testing"
	"time"

	"tutorials/system-design/leader-election/internal/clitest"
)

// TestDemoElectsReplicatesAndSurvivesCrashes runs the demo fast (1 ms ticks,
// a write every 5 ms, a leader crash every 300 ms) and checks through node
// 1's /metrics that writes keep committing across the crashes.
func TestDemoElectsReplicatesAndSurvivesCrashes(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := make(chan struct{})
	done := make(chan struct{})
	go func() {
		run(addr, 1, 300*time.Millisecond, 5*time.Millisecond, time.Millisecond, stop)
		close(done)
	}()
	clitest.WaitHTTP(t, "http://"+addr+"/metrics", 20*time.Second)
	commit := regexp.MustCompile(`(?m)^raft_commit_index\S* (\d+)`)
	index := func() int {
		_, body := clitest.Get(t, "http://"+addr+"/metrics")
		m := commit.FindStringSubmatch(body)
		if m == nil {
			t.Fatalf("/metrics has no raft_commit_index:\n%s", body)
		}
		n, _ := strconv.Atoi(m[1])
		return n
	}
	deadline := time.Now().Add(20 * time.Second)
	for index() < 50 {
		if time.Now().After(deadline) {
			t.Fatalf("commit index only %d after 20 s", index())
		}
		time.Sleep(50 * time.Millisecond)
	}
	// Keep going past at least two leader crashes, then check progress again.
	before := index()
	time.Sleep(800 * time.Millisecond)
	for index() <= before {
		if time.Now().After(deadline) {
			t.Fatalf("no commits after the crashes (index %d)", before)
		}
		time.Sleep(50 * time.Millisecond)
	}
	if code, _ := clitest.Get(t, "http://"+addr+"/status"); code != 200 {
		t.Errorf("GET /status = %d", code)
	}
	close(stop)
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		t.Fatal("run did not return after stop")
	}
}

// Without these limits, clients that send half a request hold their
// connections for ever.
func TestServerLimitsHowLongAClientMayTake(t *testing.T) {
	s := newServer(http.NotFoundHandler())
	if s.ReadHeaderTimeout <= 0 || s.ReadTimeout <= 0 || s.IdleTimeout <= 0 {
		t.Fatalf("a slow client is never cut off: header %v, request %v, idle %v", s.ReadHeaderTimeout, s.ReadTimeout, s.IdleTimeout)
	}
	if s.WriteTimeout <= s.ReadTimeout+commitTimeout {
		t.Fatalf("WriteTimeout %v can cut off a write that is still waiting for its commit", s.WriteTimeout)
	}
}
