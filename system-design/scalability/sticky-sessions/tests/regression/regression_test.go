//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// sticky-sessions lesson. Run with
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

	sticky "tutorials/system-design/scalability/sticky-sessions"
	"tutorials/system-design/scalability/sticky-sessions/internal/scenarios"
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

func pool(n int) (*sticky.Pool, *sticky.ManualClock) {
	clock := sticky.NewManualClock(sticky.Epoch)
	p := sticky.NewPool(clock, sticky.NewStickTable(time.Hour, 0))
	for i := 1; i <= n; i++ {
		p.Add(fmt.Sprintf("b%d", i), "")
	}
	return p, clock
}

// Bug: a backend copied a session to its secondary only after a write. A
// session that moved (pulled after a tampered or expired cookie, a drain or
// a rebalance) and was then only read had a single copy, and the next crash
// of its new owner lost it although replication was "sync".
func TestRegression_MovedSessionIsReplicatedEvenWithoutAWrite(t *testing.T) {
	seq := 0
	c, err := sticky.StartCluster(sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true,
		Clock: sticky.NewManualClock(sticky.Epoch), NewSessionID: func() string { seq++; return fmt.Sprintf("reg-%d", seq) }})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	front := httptest.NewServer(c.Proxy.Handler())
	defer front.Close()
	cookies := map[string]string{}
	call := func(method, path string) sticky.SessionView {
		req, _ := http.NewRequest(method, front.URL+path, nil)
		for k, v := range cookies {
			req.AddCookie(&http.Cookie{Name: k, Value: v})
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		for _, ck := range resp.Cookies() {
			cookies[ck.Name] = ck.Value
		}
		var v sticky.SessionView
		data, _ := io.ReadAll(resp.Body)
		_ = json.Unmarshal(data, &v)
		return v
	}
	for _, item := range []string{"a", "b", "c"} {
		call("POST", "/session/items?item="+item)
	}
	cookies[sticky.CookieName] = "garbage" // forces a new placement and a pull
	moved := call("GET", "/session")
	if moved.Source != sticky.SourcePulled || moved.Version != 3 {
		t.Fatalf("setup: %+v", moved)
	}
	_ = c.Kill(moved.Backend)
	after := call("GET", "/session")
	if after.Version != 3 {
		t.Fatalf("the moved session was lost in the crash of %s: %+v", moved.Backend, after)
	}
}

// Bug: under bounded loads a spilled request moved the session to the
// spill node (Owner was the node that served it), so the state forked and
// a later request at home saw an older cart. The spill node now serves the
// request but the owner stays the home node.
func TestRegression_SpillDoesNotMoveSessionState(t *testing.T) {
	p, _ := pool(4)
	m := &sticky.ConsistentHash{Bound: 1.25}
	home := m.Route(sticky.Request{SessionID: "hot"}, p, sticky.Epoch)
	for i := 0; i < 30; i++ {
		p.Acquire(home.Node)
	}
	d := m.Route(sticky.Request{SessionID: "hot"}, p, sticky.Epoch)
	if d.Node == home.Node || d.Owner != home.Node {
		t.Fatalf("spill decision %+v, home %s", d, home.Node)
	}
}

// Bug: when the previous owner was gone, the new owner only looked in its
// own store, so after a rebalance the replica on a third node was never
// found and the session was reported lost.
func TestRegression_PullFallsBackToReplicaHolder(t *testing.T) {
	replicaHolder := sticky.NewStore()
	s := sticky.Session{ID: "u"}
	s.Add("x", sticky.Epoch)
	replicaHolder.ApplyReplica(s)
	got, src := sticky.Resolve(sticky.NewStore(), sticky.Lookup{ID: "u", Existing: true, From: "dead", FromReplica: "b4", Migrate: true},
		func(node, id string) (sticky.Session, bool, error) {
			if node == "dead" {
				return sticky.Session{}, false, errors.New("connection refused")
			}
			v, ok := replicaHolder.Take(id)
			return v, ok, nil
		})
	if src != sticky.SourcePulled || got.Version != 1 {
		t.Fatalf("got v%d %s", got.Version, src)
	}
}

// Bug: Resolve de-duplicated its pull candidates in a way that skipped From
// when From and FromReplica were the same node.
func TestRegression_ResolveTriesFromWhenItAlsoHoldsReplica(t *testing.T) {
	old := sticky.NewStore()
	s := sticky.Session{ID: "u"}
	s.Add("x", sticky.Epoch)
	old.Put(s)
	tries := 0
	got, src := sticky.Resolve(sticky.NewStore(), sticky.Lookup{ID: "u", Existing: true, From: "b2", FromReplica: "b2", Migrate: true},
		func(node, id string) (sticky.Session, bool, error) {
			tries++
			v, ok := old.Take(id)
			return v, ok, nil
		})
	if src != sticky.SourcePulled || got.Version != 1 || tries != 1 {
		t.Fatalf("got v%d %s after %d pulls", got.Version, src, tries)
	}
}

// Bug: the cookie's secondary was "the next node in the list", so when a
// node crashed every one of its sessions failed over to one neighbour,
// doubling its load. Rendezvous hashing spreads them over all survivors.
func TestRegression_CookieSecondarySpreadsFailover(t *testing.T) {
	p, clock := pool(5)
	m := &sticky.CookieInsert{Codec: sticky.NewCookieCodec("k1", []byte("s"))}
	var onB1 []string
	cookies := map[string]string{}
	for i := 0; len(onB1) < 400; i++ {
		sid := fmt.Sprint("u", i)
		d := m.Route(sticky.Request{SessionID: sid}, p, clock.Now())
		if d.Node == "b1" {
			onB1 = append(onB1, sid)
			cookies[sid] = d.SetCookie
		}
	}
	p.MarkDown("b1")
	to := map[string]int{}
	for _, sid := range onB1 {
		to[m.Route(sticky.Request{SessionID: sid, Cookie: cookies[sid]}, p, clock.Now()).Node]++
	}
	for _, n := range []string{"b2", "b3", "b4", "b5"} {
		if to[n] < 60 || to[n] > 140 {
			t.Fatalf("failover spread %v, want about 100 each", to)
		}
	}
}

// Bug: with trust in X-Forwarded-For the proxy used the first address,
// which the client writes itself, so a client could pick its source-IP
// backend through a trusted hop. It now uses the last (the hop's own).
func TestRegression_ForwardedForUsesTheTrustedHopsEntry(t *testing.T) {
	c, err := sticky.StartCluster(sticky.ClusterConfig{Backends: 4, Method: "source-ip", TrustForwardedFor: true, Clock: sticky.NewManualClock(sticky.Epoch)})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	h := c.Proxy.Handler()
	backendFor := func(xff string) string {
		r := httptest.NewRequest("GET", "/session", nil)
		r.RemoteAddr = "127.0.0.1:4000"
		r.Header.Set("X-Forwarded-For", xff)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w.Header().Get(sticky.HeaderBackend)
	}
	real := backendFor("203.0.113.5")
	for i := 0; i < 20; i++ {
		if got := backendFor(fmt.Sprintf("10.0.0.%d, 203.0.113.5", i)); got != real {
			t.Fatalf("a forged first entry moved the client from %s to %s", real, got)
		}
	}
}

// The MAC covers the expiry: pushing it into the future is tampering.
func TestRegression_CookieMACCoversExpiry(t *testing.T) {
	codec := sticky.NewCookieCodec("k1", []byte("s"))
	v := codec.Encode(sticky.Pin{Primary: "b1", Secondary: "b2"}, sticky.Epoch)
	parts := strings.Split(v, ".")
	parts[4] = "4102444800"
	if _, err := codec.Decode(strings.Join(parts, "."), sticky.Epoch.Add(9*time.Hour)); err != sticky.ErrCookieTampered {
		t.Fatalf("got %v", err)
	}
}

// Bug: a codec built without a TTL never reissued cookies (half of a zero
// TTL is zero), so sliding expiry silently stopped and users were placed
// again every 8 hours. The default TTL now applies to the reissue check too.
func TestRegression_SlidingExpiryWithDefaultTTL(t *testing.T) {
	p, clock := pool(3)
	codec := &sticky.CookieCodec{Keys: []sticky.CookieKey{{ID: "k1", Secret: []byte("s")}}}
	m := &sticky.CookieInsert{Codec: codec}
	first := m.Route(sticky.Request{SessionID: "u"}, p, clock.Now())
	clock.Advance(5 * time.Hour)
	if d := m.Route(sticky.Request{SessionID: "u", Cookie: first.SetCookie}, p, clock.Now()); d.SetCookie == "" || d.Reason != "cookie" {
		t.Fatalf("no reissue past half the default TTL: %+v", d)
	}
}

// A late or duplicated replica copy must never replace a newer one.
func TestRegression_StaleReplicaDoesNotOverwriteNewerSession(t *testing.T) {
	st := sticky.NewStore()
	s := sticky.Session{ID: "u"}
	s.Add("a", sticky.Epoch)
	v1 := s
	s.Add("b", sticky.Epoch)
	st.Put(s)
	if st.ApplyReplica(v1) {
		t.Fatal("an older copy was applied")
	}
	if got, _ := st.Get("u"); got.Version != 2 || got.Replica {
		t.Fatalf("stored %+v", got)
	}
}

// Bug: source-IP hashing checked the draining node's stick table by IP
// instead of by session, so existing sessions were thrown off a draining
// node (and new ones from a known IP were let on). It keys by session now.
func TestRegression_SourceIPDrainKeysBySession(t *testing.T) {
	p, clock := pool(4)
	m := &sticky.SourceIPHash{}
	existing := m.Route(sticky.Request{ClientIP: "192.0.2.10", SessionID: "old"}, p, clock.Now())
	p.Sticks.Touch("old", existing.Owner, existing.Secondary, clock.Now())
	_ = p.Drain(existing.Node, time.Minute)
	if d := m.Route(sticky.Request{ClientIP: "192.0.2.10", SessionID: "old"}, p, clock.Now()); d.Node != existing.Node {
		t.Fatalf("existing session left the draining node: %+v", d)
	}
	if d := m.Route(sticky.Request{ClientIP: "192.0.2.10", SessionID: "new"}, p, clock.Now()); d.Node == existing.Node || d.Reason != "draining" {
		t.Fatalf("new session from the same IP: %+v", d)
	}
}
