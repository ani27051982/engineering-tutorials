// Unit tests for cluster.go: membership changes under live traffic, the
// consistency anomalies the version check prevents, and injected failures
// (a crashed node, a node killed before the failure detector notices,
// duplicate and reordered copies).
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"fmt"
	"runtime"
	"testing"
	"time"
)

// loaded returns a cluster over a..d with n keys written by one client.
func loaded(t *testing.T, rf int, check bool, n int) (*Cluster, map[string]string) {
	t.Helper()
	c := NewCluster(NewMembership(100, Nodes("a", "b", "c", "d")...), rf, check)
	cl := c.NewClient()
	want := map[string]string{}
	for i := 0; i < n; i++ {
		k := fmt.Sprintf("user-%d", i)
		want[k] = "v1"
		if err := cl.Put(k, "v1"); err != nil {
			t.Fatal(err)
		}
	}
	return c, want
}

// verify reads every key with a fresh client and counts bad answers.
func verify(c *Cluster, want map[string]string) (missing, wrong int) {
	cl := c.NewClient()
	for k, v := range want {
		got, ok, err := cl.Get(k)
		switch {
		case err != nil || !ok:
			missing++
		case got != v:
			wrong++
		}
	}
	return
}

func TestJoinWithStreamingLosesNothing(t *testing.T) {
	c, want := loaded(t, 2, true, 1000)
	writer := c.NewClient()
	if _, err := c.Membership().BeginJoin(Node{Name: "e"}); err != nil {
		t.Fatal(err)
	}
	// Writes keep arriving before, during and after the copy.
	for i := 0; i < 1000; i += 3 {
		k := fmt.Sprintf("user-%d", i)
		want[k] = "v2"
		_ = writer.Put(k, "v2")
	}
	if c.Stream() == 0 {
		t.Fatal("nothing streamed to e")
	}
	for i := 1; i < 1000; i += 3 {
		k := fmt.Sprintf("user-%d", i)
		want[k] = "v3"
		_ = writer.Put(k, "v3")
	}
	_, _ = c.Membership().FinishJoin("e")
	if m, w := verify(c, want); m != 0 || w != 0 {
		t.Fatalf("%d missing, %d wrong after the join", m, w)
	}
	if writer.Redirects != 1 {
		t.Fatalf("writer was redirected %d times, want once (then it refreshed)", writer.Redirects)
	}
	if dropped := c.Cleanup(); dropped == 0 {
		t.Fatal("old owners kept no stale copies to clean up?")
	}
	if m, w := verify(c, want); m != 0 || w != 0 {
		t.Fatalf("cleanup broke reads: %d missing, %d wrong", m, w)
	}
}

// The anomaly that streaming prevents: a node that serves reads before its
// data has arrived answers "not found" for keys that exist.
func TestJoinThatTakesReadsBeforeStreamingMissesKeys(t *testing.T) {
	c, want := loaded(t, 2, true, 1000)
	_, _ = c.Membership().BeginJoin(Node{Name: "e"})
	_, _ = c.Membership().FinishJoin("e") // wrong order: no Stream
	m, _ := verify(c, want)
	if m < 100 {
		t.Fatalf("only %d misses; expected about a fifth of 1000", m)
	}
	c.Stream()
	if m, _ := verify(c, want); m != 0 {
		t.Fatalf("still %d missing after streaming", m)
	}
}

// The anomaly that the version check prevents: a client that never heard
// about the join writes to the old owner; nobody reads from there any more,
// so the update is lost (eventual membership without fencing).
func TestStaleClientLosesUpdatesWithoutVersionCheck(t *testing.T) {
	for _, check := range []bool{false, true} {
		c, want := loaded(t, 1, check, 500)
		stale := c.NewClient()
		_, _ = c.Membership().BeginJoin(Node{Name: "e"})
		c.Stream()
		_, _ = c.Membership().FinishJoin("e")
		for k := range want {
			want[k] = "v2"
			if err := stale.Put(k, "v2"); err != nil {
				t.Fatal(err)
			}
		}
		_, wrong := verify(c, want)
		if !check && wrong == 0 {
			t.Fatal("expected lost updates without the version check")
		}
		if check && (wrong != 0 || stale.Redirects != 1 || stale.View().Version != 3) {
			t.Fatalf("with the check: %d lost, %d redirects, version %d", wrong, stale.Redirects, stale.View().Version)
		}
		if check && c.Stats().Redirects != 1 {
			t.Fatalf("cluster counted %d redirects", c.Stats().Redirects)
		}
	}
}

func TestOldViewReadIsServedWhileTheNodeStillOwnsTheKey(t *testing.T) {
	c, want := loaded(t, 1, true, 300)
	reader := c.NewClient()
	_, _ = c.Membership().BeginJoin(Node{Name: "e"})
	// Joining nodes take no reads, so an old view is still right for reads.
	m, w := 0, 0
	for k, v := range want {
		got, ok, err := reader.Get(k)
		if err != nil || !ok {
			m++
		} else if got != v {
			w++
		}
	}
	if m != 0 || w != 0 || reader.Redirects != 0 {
		t.Fatalf("%d missing, %d wrong, %d redirects", m, w, reader.Redirects)
	}
}

func TestGracefulLeaveHandsDataOver(t *testing.T) {
	c, want := loaded(t, 2, true, 1000)
	_, _ = c.Membership().BeginLeave("b")
	c.Stream()
	if m, _ := verify(c, want); m != 0 {
		t.Fatalf("%d missing while b is leaving", m)
	}
	_, _ = c.Membership().FinishLeave("b")
	if m, _ := verify(c, want); m != 0 {
		t.Fatalf("%d missing after b left", m)
	}
	for k := range want {
		if n := c.Copies(k); n != 2 {
			t.Fatalf("%s has %d copies", k, n)
		}
	}
}

func TestCrashLosesDataOnlyWithoutReplicas(t *testing.T) {
	for _, rf := range []int{1, 2} {
		c, want := loaded(t, rf, true, 1000)
		c.Kill("b")
		_, _ = c.Membership().Remove("b")
		m, _ := verify(c, want)
		if rf == 1 && m < 150 {
			t.Fatalf("rf 1: only %d lost; b held about a quarter", m)
		}
		if rf == 2 && m != 0 {
			t.Fatalf("rf 2: %d lost", m)
		}
		if rf == 2 {
			under := 0
			for k := range want {
				if c.Copies(k) < 2 {
					under++
				}
			}
			c.Stream() // re-replicate
			for k := range want {
				if c.Copies(k) < 2 {
					t.Fatalf("%s still under-replicated", k)
				}
			}
			if under == 0 {
				t.Fatal("no key lost a copy?")
			}
		}
	}
}

func TestKilledNodeBeforeDetectionFailsOverToReplica(t *testing.T) {
	c, want := loaded(t, 2, true, 500)
	cl := c.NewClient()
	c.Kill("a")
	for k, v := range want {
		got, ok, err := cl.Get(k)
		if err != nil || !ok || got != v {
			t.Fatalf("%s: %q %v %v", k, got, ok, err)
		}
	}
	if cl.Failovers == 0 {
		t.Fatal("no read failed over")
	}
	// Writes still succeed on the remaining owner; a revived node is then
	// repaired by Stream (last writer wins keeps the newer copy).
	_ = cl.Put("user-1", "v2")
	c.Revive("a")
	c.Stream()
	if got, _, _ := cl.Get("user-1"); got != "v2" {
		t.Fatalf("got %q", got)
	}
	c.Kill("a")
	c.Kill("b")
	c.Kill("c")
	c.Kill("d")
	if _, _, err := cl.Get("user-1"); !errors.Is(err, ErrNoOwnerAnswered) {
		t.Fatalf("all down: %v", err)
	}
	if err := cl.Put("user-1", "x"); !errors.Is(err, ErrNoOwnerAnswered) {
		t.Fatalf("all down: %v", err)
	}
}

func TestDuplicateAndReorderedCopiesKeepTheNewestValue(t *testing.T) {
	c := NewCluster(NewMembership(10, Nodes("a")...), 1, true)
	v := c.Membership().View().Version
	newer, older := Item{"new", 10}, Item{"old", 5}
	if err := c.ServePut("a", v, "k", newer); err != nil {
		t.Fatal(err)
	}
	_ = c.ServePut("a", v, "k", older) // a delayed copy arrives late
	_ = c.ServePut("a", v, "k", newer) // a retry arrives twice
	if it, _ := c.Holds("a", "k"); it != newer {
		t.Fatalf("holds %+v", it)
	}
}

func TestWrongOwnerErrorCarriesTheCurrentView(t *testing.T) {
	c := NewCluster(NewMembership(50, Nodes("a", "b")...), 1, true)
	_, _ = c.Membership().BeginJoin(Node{Name: "c"})
	err := c.ServePut("a", 1, "user-42", Item{"x", 1})
	var wrong *WrongOwnerError
	if !errors.As(err, &wrong) || wrong.Version != 2 || len(wrong.Owners) == 0 || wrong.Error() == "" {
		t.Fatalf("%v", err)
	}
	// Writes with the current version are accepted even by a node that is
	// a write owner only through the pending change.
	owners, _ := c.Membership().View().WriteOwners("user-42", 1)
	for _, o := range owners {
		if err := c.ServePut(o, 2, "user-42", Item{"x", 2}); err != nil {
			t.Fatal(err)
		}
	}
}

// The version alone does not make a request right: with the current version
// a write sent to the wrong node was stored there and acknowledged, and no
// reader ever looked for it on that node.
func TestNodeRefusesAKeyItDoesNotOwnAtTheCurrentVersion(t *testing.T) {
	c := NewCluster(NewMembership(100, Nodes("a", "b", "c", "d")...), 2, true)
	_, _ = c.Membership().Remove("d") // d's process still runs
	v := c.Membership().View()
	for _, k := range keys(50) {
		owners, _ := v.WriteOwners(k, 2)
		for _, n := range []string{"a", "b", "c", "d"} {
			putErr := c.ServePut(n, v.Version, k, Item{"x", 1})
			_, _, getErr := c.ServeGet(n, v.Version, k)
			if contains(owners, n) {
				if putErr != nil || getErr != nil {
					t.Fatalf("%s on its owner %s: %v, %v", k, n, putErr, getErr)
				}
				continue
			}
			var wrong *WrongOwnerError
			if !errors.As(putErr, &wrong) || wrong.Version != v.Version || !errors.As(getErr, &wrong) {
				t.Fatalf("%s on %s (owners %v): put %v, get %v; want a redirect", k, n, owners, putErr, getErr)
			}
			if _, stored := c.Holds(n, k); stored {
				t.Fatalf("%s was stored on %s, which does not own it", k, n)
			}
		}
	}
}

// Cleanup used to read the membership and then wait for the cluster's lock.
// A node that began to join in between, and received its copies, looked like
// a stranger to it, and lost them all. The test blocks the membership and
// checks that Cleanup is then waiting with the lock already in hand.
func TestCleanupReadsTheMembershipUnderTheLock(t *testing.T) {
	c, want := loaded(t, 1, true, 100)
	c.m.mu.Lock()
	done := make(chan int, 1)
	go func() { done <- c.Cleanup() }()
	held := false
	for deadline := time.Now().Add(10 * time.Second); !held && time.Now().Before(deadline); runtime.Gosched() {
		if held = !c.mu.TryLock(); !held {
			c.mu.Unlock()
		}
	}
	c.m.mu.Unlock()
	if dropped := <-done; dropped != 0 {
		t.Fatalf("%d copies dropped from a healthy cluster", dropped)
	}
	if !held {
		t.Fatal("Cleanup asked for the membership without holding the lock: a join in between loses its copies")
	}
	if m, _ := verify(c, want); m != 0 {
		t.Fatalf("%d missing", m)
	}
}

// A membership that changes on every try must not keep a client looping.
// The membership service here always hands out a view that is already old.
func TestClientFollowsAtMostThreeRedirects(t *testing.T) {
	c := NewCluster(NewMembership(50, Nodes("a", "b")...), 1, true)
	old := c.Membership().View()
	_, _ = c.Membership().Remove("a")
	key := ""
	for _, k := range keys(100) {
		if n, _ := old.ReadOwners(k, 1); n[0] == "a" {
			key = k
			break
		}
	}
	for name, do := range map[string]func(*Client) error{
		"put": func(cl *Client) error { return cl.Put(key, "v") },
		"get": func(cl *Client) error { _, _, err := cl.Get(key); return err },
	} {
		cl := &Client{c: c, view: old, fetch: func() *View { return old }}
		if err := do(cl); !errors.Is(err, ErrNoOwnerAnswered) {
			t.Fatalf("%s: %v", name, err)
		}
		// The first try and three more, each answered with a redirect.
		if cl.Redirects != 4 {
			t.Fatalf("%s: %d redirects received, want 4", name, cl.Redirects)
		}
	}
}
