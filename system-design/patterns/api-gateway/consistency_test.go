// Consistency tests: each one shows the guarantee the gateway gives and,
// next to it, the anomaly the weaker alternative allows.
//
//  1. Route reload: one atomic swap (snapshot per request) vs an in-place
//     update (a request between two steps finds no route).
//  2. Response cache: read-your-writes on the instance that took the write
//     vs a stale read from another instance until the TTL ends.
//  3. Key rotation: verifiers first, then the signer, vs signing with a key
//     that one gateway instance has not received yet.
//  4. Retries: a POST is retried only with an Idempotency-Key, so a
//     response lost after the work was done never creates a second order.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// naiveTable is the alternative to an atomic swap: one shared table that a
// reload edits in place, a step at a time.
type naiveTable struct{ routes map[string]string }

func (n *naiveTable) match(path string) (string, bool) {
	best, up := "", ""
	for p, u := range n.routes {
		if prefixMatch(p, path) && len(p) > len(best) {
			best, up = p, u
		}
	}
	return up, up != ""
}

func TestConsistency_RouteReloadSnapshotVsInPlace(t *testing.T) {
	// In-place: the reload removes the old routes, then adds the new ones.
	// A request handled between the two steps gets a 404 for a route that
	// exists both before and after the reload.
	n := &naiveTable{routes: map[string]string{"/api/v1/users": "users-blue"}}
	between := ""
	reload := func(next map[string]string, hook func()) {
		for p := range n.routes {
			delete(n.routes, p)
		}
		hook()
		for p, u := range next {
			n.routes[p] = u
		}
	}
	reload(map[string]string{"/api/v1/users": "users-green"}, func() {
		if _, ok := n.match("/api/v1/users/7"); !ok {
			between = "404"
		}
	})
	if between != "404" {
		t.Fatal("expected the in-place reload to expose an empty table")
	}

	// Atomic swap: the request holds one snapshot for its whole life and
	// the next request sees the whole new table.
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	snapshot := r.g.Table()
	cfg := snapshot.Config
	cfg.Version = 2
	cfg.Routes = append([]RouteSpec(nil), cfg.Routes...)
	cfg.Routes[0].Rewrite = "/v2/users" // v1 path now served by the v2 handler
	if err := r.g.Apply(cfg); err != nil {
		t.Fatal(err)
	}
	if rt, err := snapshot.Match("", "GET", "/api/v1/users/7"); err != nil || rt.Rewrite != "/users" {
		t.Fatal("an in-flight request must keep seeing the table it started with")
	}
	if body := r.do("GET", "/api/v1/users/7", tok, "").Body.String(); !strings.Contains(body, `"api":"v2"`) {
		t.Fatalf("a new request must see version 2: %s", body)
	}
}

// peer builds a second gateway instance over the same services and clock,
// with its own cache, as a second instance behind the load balancer would be.
func (r *rig) peer(t *testing.T) *Gateway {
	t.Helper()
	u := map[string]string{"users": "http://users.internal", "orders": "http://orders.internal", "catalog": "http://catalog.internal"}
	g, err := New(DemoConfig(u["users"], u["orders"], u["catalog"]), Options{
		Instance: "gw-peer", Clock: r.clock.Now, Keys: r.keys,
		Cache:        NewResponseCache(1000, 64<<10, r.clock.Now),
		NewTransport: func(UpstreamSpec) http.RoundTripper { return r.mem },
		Sleep:        func(context.Context, time.Duration) error { return nil },
	})
	if err != nil {
		t.Fatal(err)
	}
	return g
}

func TestConsistency_CacheReadYourWritesOnlyOnTheWritingInstance(t *testing.T) {
	r := newRig(t, nil)
	b := r.peer(t)
	tok := r.token(t, "alice")
	viaB := func() string {
		req, _ := http.NewRequest("GET", "/api/v1/users/5", nil)
		req.Header.Set("Authorization", "Bearer "+tok)
		rec := httptest.NewRecorder()
		b.Handler().ServeHTTP(rec, req)
		return rec.Body.String()
	}
	// Both instances cache version 1 of user 5.
	r.do("GET", "/api/v1/users/5", tok, "")
	viaB()
	// The write goes through instance A, which drops its own copy.
	r.do("PUT", "/api/v1/users/5", tok, `{"name":"Five"}`)
	if body := r.do("GET", "/api/v1/users/5", tok, "").Body.String(); !strings.Contains(body, "Five") {
		t.Fatalf("instance A must read its own write: %s", body)
	}
	// The anomaly: instance B still serves the old version (bounded staleness).
	if body := viaB(); strings.Contains(body, "Five") || !strings.Contains(body, `"version":1`) {
		t.Fatalf("expected a stale read on instance B: %s", body)
	}
	// ...but never for longer than the TTL (users say max-age=60, route 30 s).
	r.clock.Advance(30 * time.Second)
	if body := viaB(); !strings.Contains(body, "Five") {
		t.Fatalf("after the TTL instance B must see the write: %s", body)
	}
}

func TestConsistency_KeyRotationOrder(t *testing.T) {
	clock := NewManualClock(t0)
	secret1, secret2 := []byte("first-secret-16byte"), []byte("second-secret-16byt")
	newRing := func() *KeyRing {
		k := NewKeyRing(clock.Now)
		_ = k.AddKey("k1", secret1)
		_ = k.Activate("k1")
		return k
	}
	issuer, gwA, gwB := newRing(), newRing(), newRing()

	// Wrong order: the issuer signs with k2 while gateway B has not got it.
	_ = issuer.AddKey("k2", secret2)
	_ = issuer.Activate("k2")
	_ = gwA.AddKey("k2", secret2)
	tok, _ := issuer.Sign(Claims{Subject: "alice", Expiry: t0.Add(time.Hour).Unix()})
	if _, err := gwA.Verify(tok); err != nil {
		t.Fatalf("A knows k2: %v", err)
	}
	if _, err := gwB.Verify(tok); err != ErrUnknownKey {
		t.Fatalf("B must reject a token signed with a key it does not know yet: %v", err)
	}
	// Right order: B learns k2 before anyone signs with it; then every
	// instance accepts every token.
	_ = gwB.AddKey("k2", secret2)
	if _, err := gwB.Verify(tok); err != nil {
		t.Fatalf("after step 1 on B: %v", err)
	}
}

func TestConsistency_RetriedPostWithLostResponse(t *testing.T) {
	r := newRig(t, func(_ *Options, c *Config) {
		for i := range c.Routes {
			if c.Routes[i].Name == "orders" {
				c.Routes[i].TryTimeoutMs = 100
				c.Routes[i].TimeoutMs = 1000
			}
		}
	})
	tok := r.token(t, "alice")
	// The orders service creates the order, then answers too late: the
	// gateway's attempt times out although the work was done.
	r.svc.Orders.Faults.SetDelayAfter(300 * time.Millisecond)
	rec := r.do("POST", "/api/v1/orders", tok, `{"user":"7","total_cents":100}`)
	if rec.Code != http.StatusGatewayTimeout || r.svc.Orders.Created.Load() != 1 || r.svc.Orders.Calls.Load() != 1 {
		t.Fatalf("plain POST: code %d created %d calls %d (no retry, so at most one order)",
			rec.Code, r.svc.Orders.Created.Load(), r.svc.Orders.Calls.Load())
	}
	// With an Idempotency-Key the gateway may retry, and the upstream
	// deduplicates: three attempts, still one order, and the client gets it
	// once the delay is gone.
	r.svc.Orders.Created.Store(0)
	r.svc.Orders.Calls.Store(0)
	rec = r.do("POST", "/api/v1/orders", tok, `{"user":"7","total_cents":100}`, "Idempotency-Key", "order-42")
	if r.svc.Orders.Calls.Load() != 3 || r.svc.Orders.Created.Load() != 1 {
		t.Fatalf("keyed POST: code %d calls %d created %d", rec.Code, r.svc.Orders.Calls.Load(), r.svc.Orders.Created.Load())
	}
	r.svc.Orders.Faults.Reset()
	rec = r.do("POST", "/api/v1/orders", tok, `{"user":"7","total_cents":100}`, "Idempotency-Key", "order-42")
	if rec.Code != 200 || r.svc.Orders.Created.Load() != 1 || !strings.Contains(rec.Body.String(), fmt.Sprintf("o-7-n%d", 2)) {
		t.Fatalf("replay: %d %s created %d", rec.Code, rec.Body, r.svc.Orders.Created.Load())
	}
}
