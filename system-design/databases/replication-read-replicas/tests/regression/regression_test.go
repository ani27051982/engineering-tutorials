//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// replication-read-replicas lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/scenarios"
	"tutorials/system-design/databases/replication-read-replicas/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: a crash bumped the node's generation, which silently dropped the
// pending "flush finished" event, and the commits in that group commit
// were never resolved: their clients waited forever. Every commit must
// resolve (with an error) when the node crashes mid-flush.
func TestRegression_CommitsInAFlushAtCrashTimeAreResolved(t *testing.T) {
	for _, m := range repl.Modes {
		c := repl.New(repl.Config{Replicas: repl.StandardReplicas(2), Mode: m})
		var cms []*repl.Commit
		for i := 0; i < 5; i++ {
			cms = append(cms, c.Write(fmt.Sprintf("k%d", i), "v"))
		}
		c.RunFor(200 * time.Microsecond) // the first flush (500 µs) is under way
		if err := c.Crash("primary"); err != nil {
			t.Fatal(err)
		}
		c.RunFor(5 * time.Second)
		for _, cm := range cms {
			if !cm.Resolved() || cm.Err == nil {
				t.Fatalf("%v: commit %d resolved %v err %v", m, cm.ID, cm.Resolved(), cm.Err)
			}
		}
		if n := c.PendingCommits(); n != 0 {
			t.Fatalf("%v: %d commits still pending", m, n)
		}
	}
}

// Bug: quorum counted the replicas connected right now, not the members
// of the configuration. A primary cut off from every replica needed
// (0+1)/2 = 0 acks and acknowledged writes on its own (with fencing off,
// that is split brain even in quorum mode).
func TestRegression_QuorumCountsConfiguredReplicasNotConnectedOnes(t *testing.T) {
	c := repl.New(repl.Config{Replicas: repl.StandardReplicas(2), Mode: repl.Quorum, NoFencing: true})
	c.RunFor(time.Millisecond)
	if err := c.Partition("primary"); err != nil {
		t.Fatal(err)
	}
	c.RunFor(10 * time.Second) // the replicas lose their connection to it too
	cm := c.WriteTo("primary", "k", "v", repl.Quorum, nil)
	c.RunFor(time.Second)
	if cm.Err == nil {
		t.Fatalf("a primary with no reachable replica acknowledged a quorum write (%d acks)", cm.Acks)
	}
	if !errors.Is(cm.Err, repl.ErrCommitTimeout) {
		t.Fatalf("err = %v", cm.Err)
	}
}

// Bug: WAL batches already on the wire were delivered after their sender
// crashed, so an async write acknowledged just before the crash still
// reached the replicas and async never lost anything. A crashed process
// sends nothing more: what it had not handed to the network is gone.
func TestRegression_ACrashedPrimarySendsNoMoreWAL(t *testing.T) {
	c := repl.New(repl.Config{Replicas: repl.StandardReplicas(3), Mode: repl.Async})
	cm := c.Write("order:42", "paid")
	for !cm.Resolved() {
		c.RunFor(10 * time.Microsecond)
	}
	if err := c.Crash("primary"); err != nil {
		t.Fatal(err)
	}
	c.RunFor(5 * time.Second)
	if c.Primary() == "primary" {
		t.Fatal("no failover")
	}
	if _, ok := c.Value(c.Primary(), "order:42"); ok {
		t.Fatal("an async write acknowledged at the crash reached the new primary")
	}
	if !c.IsLost(cm) {
		t.Fatal("IsLost must count it")
	}
}

// Bug: after a promotion, the old lease-check chain and a new one both
// ran, so every failover added another renewal loop: event count (and CPU)
// grew with each failover. One chain must remain.
func TestRegression_RepeatedFailoversKeepOneLeaseCheckChain(t *testing.T) {
	c := repl.New(repl.Config{Replicas: repl.StandardReplicas(3), LeaseTTL: 300 * time.Millisecond})
	pending := func() int {
		n := 0
		c.Do(func(s *repl.Sched) { n = s.Pending() })
		return n
	}
	c.RunFor(time.Second)
	base := pending()
	for i := 0; i < 3; i++ {
		old := c.Primary()
		if err := c.Crash(old); err != nil {
			t.Fatal(err)
		}
		c.RunFor(2 * time.Second)
		if err := c.Restart(old); err != nil {
			t.Fatal(err)
		}
		c.RunFor(2 * time.Second)
	}
	if c.Epoch() != 4 {
		t.Fatalf("epoch %d after 3 failovers", c.Epoch())
	}
	if n := pending(); n > base+2 {
		t.Fatalf("%d pending events after 3 failovers, %d before", n, base)
	}
}

// Bug: the load test and run-all counted commits with result="committed"
// only, so a semisync write committed after the fallback to async
// (result="committed_degraded") made /metrics disagree with the number of
// PUTs. Degraded commits are commits.
func TestRegression_DegradedSemisyncCommitsAreCountedAsCommits(t *testing.T) {
	svc := repl.NewService(repl.ServiceConfig{Replicas: 2, Mode: repl.SemiSync, AckTimeout: 50 * time.Millisecond})
	defer svc.Close()
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	post := func(path string) {
		resp, err := http.Post(srv.URL+path, "", nil)
		if err != nil || resp.StatusCode != 200 {
			t.Fatalf("%s: %v %v", path, err, resp)
		}
		resp.Body.Close()
	}
	post("/admin/crash?node=replica-1")
	post("/admin/crash?node=replica-2")
	req, _ := http.NewRequest("PUT", srv.URL+"/kv/k", strings.NewReader("v"))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || !strings.Contains(string(body), `"degraded":true`) {
		t.Fatalf("PUT = %d %s", resp.StatusCode, body)
	}
	resp, err = http.Get(srv.URL + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if !strings.Contains(string(text), `repl_commits_total{mode="semisync",result="committed_degraded"} 1`) {
		t.Fatalf("metrics:\n%s", text)
	}
	if got := sim.SumMetricWhere(string(text), "repl_commits_total", `result="committed`); got != 1 {
		t.Fatalf("commits counted by the load test filter = %v", got)
	}
}

// Bug: the simulation checked read-your-writes against the session's
// newest write at completion time, so a read routed before a concurrent
// write of the same session finished was reported as a violation. The
// session policy must show zero violations, and any-replica must still
// show some (the check is not simply switched off).
func TestRegression_SessionChecksUseTheTokenAtRouteTime(t *testing.T) {
	w := sim.RoutingMix
	w.Duration = 500 * time.Millisecond
	by := map[string]sim.Result{}
	for _, r := range sim.RunAll(w, sim.RoutingSetups()) {
		by[r.Policy] = r
	}
	if r := by[string(repl.PolicySession)]; r.RYWViolations != 0 {
		t.Fatalf("session policy: %d read-your-writes violations", r.RYWViolations)
	}
	if r := by[string(repl.PolicyLSNFloor)]; r.RYWViolations+r.MonoViolations != 0 {
		t.Fatalf("lsn-floor: %+v", r)
	}
	if r := by[string(repl.PolicyAny)]; r.RYWViolations == 0 {
		t.Fatal("any-replica shows no violation: the check is broken")
	}
}

// Guard (written with the voter fix above): a replica of a replica
// (cascading) acks its upstream, not the primary, so counting it as a
// quorum voter would make a commit wait for an ack that never comes.
// Only direct replicas vote.
func TestRegression_CascadedReplicasDoNotVote(t *testing.T) {
	c := repl.New(repl.Config{Mode: repl.Quorum, Replicas: []repl.NodeSpec{
		{ID: "r1", Zone: "us-east-1b", Region: "us-east-1"},
		{ID: "r2", Zone: "us-east-1c", Region: "us-east-1", Upstream: "r1"},
		{ID: "r3", Zone: "us-east-1c", Region: "us-east-1", Upstream: "r1"},
	}})
	cm := c.Write("k", "v")
	c.RunFor(time.Second)
	if cm.Err != nil || cm.Acks != 1 {
		t.Fatalf("quorum over 1 direct replica: err %v acks %d", cm.Err, cm.Acks)
	}
	if v, ok := c.Value("r3", "k"); !ok || v.LSN != cm.LSN {
		t.Fatal("the cascaded replica did not get the write")
	}
}
