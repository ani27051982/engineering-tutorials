//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the consistent-hashing lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	chash "tutorials/system-design/consistent-hashing"
	"tutorials/system-design/consistent-hashing/internal/scenarios"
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

// Bug: Get indexed points[sort.Search(...)] without wrapping, so a key
// hashing past the last virtual node panicked with index out of range. With
// one point on the ring about half of all keys hit that case.
func TestRegression_LookupWrapsAroundTheTopOfTheRing(t *testing.T) {
	r := chash.NewRing(1, "only")
	for i := 0; i < 1000; i++ {
		n, err := r.Get(fmt.Sprintf("k%d", i))
		if err != nil || n != "only" {
			t.Fatalf("key %d: %q %v", i, n, err)
		}
	}
	two := chash.NewRing(1, "x", "y")
	if reps, err := two.Replicas("anything", 2); err != nil || len(reps) != 2 {
		t.Fatalf("replica walk did not wrap: %v %v", reps, err)
	}
}

// Bug: Replicas took the next N virtual nodes instead of the next N
// distinct physical nodes, so with 160 vnodes about half of all keys had
// two of their three "copies" on the same machine.
func TestRegression_ReplicasNeverPutTwoCopiesOnOneMachine(t *testing.T) {
	r := chash.NewRing(160, "a", "b", "c", "d", "e")
	for i := 0; i < 5000; i++ {
		reps, _ := r.Replicas(fmt.Sprintf("key-%d", i), 3)
		if reps[0] == reps[1] || reps[0] == reps[2] || reps[1] == reps[2] {
			t.Fatalf("key-%d: %v", i, reps)
		}
	}
}

// Bug: Replicas silently returned fewer nodes than asked when the cluster
// was smaller than the replication factor, and callers counted 3 copies
// that did not exist.
func TestRegression_ReplicasRefusesMoreCopiesThanNodes(t *testing.T) {
	r := chash.NewRing(160, "a", "b")
	if reps, err := r.Replicas("k", 3); err == nil {
		t.Fatalf("got %v with no error", reps)
	}
}

// Bug: virtual nodes with the same hash were ordered by insertion, so two
// clients that learned the members in a different order disagreed on the
// owner of keys near a collision. Sorting by (hash, node) fixes it; with
// one point per node and many nodes, collisions are not needed to see that
// the whole ring is order independent.
func TestRegression_RingDoesNotDependOnMembershipOrder(t *testing.T) {
	names := make([]string, 200)
	for i := range names {
		names[i] = fmt.Sprintf("n%03d", i)
	}
	rev := make([]string, len(names))
	for i, n := range names {
		rev[len(names)-1-i] = n
	}
	x, y := chash.NewRing(3, names...), chash.NewRing(3, rev...)
	for i := 0; i < 2000; i++ {
		k := fmt.Sprintf("key-%d", i)
		a, _ := x.Get(k)
		b, _ := y.Get(k)
		if a != b {
			t.Fatalf("%s: %s vs %s", k, a, b)
		}
	}
}

// Bug: Hash32 was plain FNV-1a. Virtual-node names like "a#0".."a#159"
// differ in their last bytes only, FNV left them bunched together, and one
// node owned well over its share even with 160 virtual nodes.
func TestRegression_VirtualNodesAreNotBunchedByAWeakHash(t *testing.T) {
	nodes := []string{"a", "b", "c", "d"}
	keys := scenarios.Keys(10000)
	s, _ := chash.MeasureSpread(chash.NewRing(160, nodes...), nodes, keys)
	if s.MaxOverMeanPermille > 1150 {
		t.Fatalf("max/mean = %d permille with 160 vnodes: %v", s.MaxOverMeanPermille, s.Counts)
	}
}

// Bug: bounded load compared load <= capacity instead of load < capacity,
// letting every node take one request more than the bound.
func TestRegression_BoundedLoadNeverExceedsItsCap(t *testing.T) {
	b, _ := chash.NewBoundedLoad(chash.NewRing(10, "a", "b", "c", "d"), 1.25)
	for i := 1; i <= 400; i++ {
		_, _, _ = b.Acquire("same-key")
		limit := (1250*i + 4000 - 1) / 4000 // ceil(1.25 * i / 4)
		for n, l := range b.Loads() {
			if l > limit {
				t.Fatalf("after %d requests %s holds %d > %d", i, n, l, limit)
			}
		}
	}
}

// Bug: the router checked "already present?" and added in two steps, so
// two simultaneous POSTs for the same node both got 201 Created.
func TestRegression_RouterDuplicateAddIs409(t *testing.T) {
	rt := chash.NewRouter(chash.NewRing(10, "a"), 1)
	for i, want := range []int{http.StatusCreated, http.StatusConflict} {
		rec := httptest.NewRecorder()
		rt.ServeHTTP(rec, httptest.NewRequest("POST", "/nodes", strings.NewReader(`{"name":"b"}`)))
		if rec.Code != want {
			t.Fatalf("POST %d: %d, want %d", i+1, rec.Code, want)
		}
	}
}

// Bug: the router's default replica count (2) failed with 400 once the
// cluster shrank to one node, taking down every client that never asked
// for replicas explicitly.
func TestRegression_RouterDefaultReplicasClampToClusterSize(t *testing.T) {
	rt := chash.NewRouter(chash.NewRing(10, "only"), 2)
	rec := httptest.NewRecorder()
	rt.ServeHTTP(rec, httptest.NewRequest("GET", "/route/k", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("status %d: %s", rec.Code, rec.Body)
	}
}
