//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the load-balancing lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	lb "tutorials/system-design/load-balancing"
	"tutorials/system-design/load-balancing/internal/scenarios"
)

// TestGoldenFiles re-runs every scenario and compares with the committed
// JSON. A failure means behaviour changed; if that was intended, run
// `make golden` and review the diff.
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
			// Round-trip through JSON so both sides use the same types.
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: Pick indexed ring[sort.Search(...)] without wrapping, so any key
// hashing past the last virtual node panicked with index out of range. With
// a single point on the ring about half of all keys hit that case.
func TestRegression_ConsistentHashWrapsAroundTheRing(t *testing.T) {
	c := lb.NewConsistentHash(1, lb.NewBackend("only", 1))
	for i := 0; i < 1000; i++ {
		b, err := c.Pick(fmt.Sprintf("k%d", i), nil)
		if err != nil || b.Name != "only" {
			t.Fatalf("key %d: %v %v", i, b, err)
		}
	}
}

// Bug: the IP-hash key was r.RemoteAddr ("ip:port"), so each new TCP
// connection from the same client used a new ephemeral port and landed on
// a different backend, silently breaking session affinity.
func TestRegression_IPHashIgnoresClientPort(t *testing.T) {
	s := lb.NewIPHash(lb.NewBackend("a", 1), lb.NewBackend("b", 1), lb.NewBackend("c", 1))
	var first string
	for port := 40000; port < 40050; port++ {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		r.RemoteAddr = fmt.Sprintf("203.0.113.7:%d", port)
		b, _ := s.Pick(lb.ClientIP(r), nil)
		if first == "" {
			first = b.Name
		} else if b.Name != first {
			t.Fatalf("port %d moved the client from %s to %s", port, first, b.Name)
		}
	}
}

// Bug: least connections always scanned from index 0, so on an idle pool
// (every count 0) a burst of simultaneous requests all went to backend a.
func TestRegression_LeastConnectionsTiesDoNotAllGoToFirstBackend(t *testing.T) {
	bs := []*lb.Backend{lb.NewBackend("a", 1), lb.NewBackend("b", 1), lb.NewBackend("c", 1)}
	s := lb.NewLeastConnections(bs...)
	seen := map[string]bool{}
	for i := 0; i < 3; i++ { // picks made before any request starts (no Acquire)
		b, _ := s.Pick("", nil)
		seen[b.Name] = true
	}
	if len(seen) != 3 {
		t.Fatalf("idle-pool burst hit only %v", seen)
	}
}

// Bug: both samples were drawn independently, so P2C sometimes compared a
// backend with itself and could pick the most overloaded backend.
func TestRegression_P2CComparesTwoDistinctBackends(t *testing.T) {
	bs := []*lb.Backend{lb.NewBackend("a", 1), lb.NewBackend("b", 1), lb.NewBackend("c", 1)}
	for i := 0; i < 1000; i++ {
		bs[0].Acquire()
	}
	s := lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(1, 1)), bs...)
	for i := 0; i < 2000; i++ {
		if b, _ := s.Pick("", nil); b.Name == "a" {
			t.Fatalf("pick %d chose the overloaded backend", i)
		}
	}
}

// Bug: a dead backend kept accumulating "current" weight in smooth WRR and
// received a burst of consecutive requests the moment it came back.
func TestRegression_SmoothWeightedRecoveredBackendGetsNoBurst(t *testing.T) {
	a, b := lb.NewBackend("a", 1), lb.NewBackend("b", 1)
	s := lb.NewSmoothWeightedRoundRobin(a, b)
	bDead := func(x *lb.Backend) bool { return x != b }
	for i := 0; i < 20; i++ {
		_, _ = s.Pick("", bDead)
	}
	var seq []string
	for i := 0; i < 6; i++ {
		x, _ := s.Pick("", nil)
		seq = append(seq, x.Name)
	}
	if strings.Contains(strings.Join(seq, ""), "bb") {
		t.Fatalf("recovered backend got a burst: %v", seq)
	}
}

// Bug: the proxy forgot Release on the error path, so a backend that
// refused connections looked permanently busy to least connections even
// after it recovered.
func TestRegression_ProxyReleasesActiveCountOnBackendError(t *testing.T) {
	dead := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	url := dead.URL
	dead.Close() // connection refused from now on
	b, _ := lb.NewHTTPBackend("dead", 1, url)
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewLeastConnections(b), Backends: []*lb.Backend{b}})
	front := httptest.NewServer(p)
	defer front.Close()
	for i := 0; i < 3; i++ {
		resp, err := http.Get(front.URL)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		if resp.StatusCode != http.StatusBadGateway {
			t.Fatalf("status %d", resp.StatusCode)
		}
	}
	if b.Active() != 0 {
		t.Fatalf("active = %d, want 0", b.Active())
	}
}
