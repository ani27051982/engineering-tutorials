//go:build integration

// Package integration runs the router over real localhost HTTP and uses it
// together with the other examples: a tiny sharded key-value store whose
// shards are httptest servers, rebalanced when a shard joins, replicas that
// survive a shard failure, and bounded load fed by the router's preference
// lists. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	chash "tutorials/system-design/consistent-hashing"
)

func startRouter(t *testing.T, ring *chash.Ring, replicas int) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(chash.NewRouter(ring, replicas))
	t.Cleanup(srv.Close)
	return srv
}

func route(t *testing.T, base, key string, replicas int) chash.RouteResponse {
	t.Helper()
	resp, err := http.Get(fmt.Sprintf("%s/route/%s?replicas=%d", base, key, replicas))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(resp.Body)
		t.Fatalf("route %s: %d %s", key, resp.StatusCode, body)
	}
	var out chash.RouteResponse
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	return out
}

func do(t *testing.T, method, url, body string) int {
	t.Helper()
	req, _ := http.NewRequest(method, url, bytes.NewBufferString(body))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	_, _ = io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	return resp.StatusCode
}

// shard is an in-memory key-value server: PUT stores, GET reads.
type shard struct {
	mu   sync.Mutex
	data map[string]string
	srv  *httptest.Server
}

func newShard(t *testing.T) *shard {
	s := &shard{data: map[string]string{}}
	s.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		key := r.URL.Path[1:]
		s.mu.Lock()
		defer s.mu.Unlock()
		switch r.Method {
		case http.MethodPut:
			b, _ := io.ReadAll(r.Body)
			s.data[key] = string(b)
		case http.MethodDelete:
			delete(s.data, key)
		default:
			v, ok := s.data[key]
			if !ok {
				http.NotFound(w, r)
				return
			}
			_, _ = io.WriteString(w, v)
		}
	}))
	t.Cleanup(s.srv.Close)
	return s
}

func (s *shard) keys() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, 0, len(s.data))
	for k := range s.data {
		out = append(out, k)
	}
	return out
}

// The router (over HTTP) answers exactly what an embedded ring answers.
func TestRouterOverHTTPMatchesTheEmbeddedRing(t *testing.T) {
	ring := chash.NewRing(160, "a", "b", "c", "d")
	srv := startRouter(t, ring, 2)
	mirror := chash.NewRing(160, "a", "b", "c", "d")
	for i := 0; i < 50; i++ {
		key := fmt.Sprintf("user-%d", i)
		got := route(t, srv.URL, key, 3)
		want, _ := mirror.Replicas(key, 3)
		if fmt.Sprint(got.Replicas) != fmt.Sprint(want) {
			t.Fatalf("%s: router %v, ring %v", key, got.Replicas, want)
		}
	}
}

// A sharded store: 4 shards, 400 keys written through the router. A fifth
// shard joins over HTTP; rebalancing copies only the keys whose owner
// changed (all of them to the new shard), about a fifth of the data.
func TestAddingAShardOverHTTPMovesAboutAFifthOfTheData(t *testing.T) {
	shards := map[string]*shard{}
	for _, n := range []string{"a", "b", "c", "d", "e"} {
		shards[n] = newShard(t)
	}
	srv := startRouter(t, chash.NewRing(160, "a", "b", "c", "d"), 1)
	const n = 400
	for i := 0; i < n; i++ {
		key := fmt.Sprintf("order-%d", i)
		owner := route(t, srv.URL, key, 1).Node
		if code := do(t, http.MethodPut, shards[owner].srv.URL+"/"+key, "v"+key); code != 200 {
			t.Fatalf("put: %d", code)
		}
	}
	if code := do(t, http.MethodPost, srv.URL+"/nodes", `{"name":"e"}`); code != http.StatusCreated {
		t.Fatalf("add e: %d", code)
	}
	moved := 0
	for _, name := range []string{"a", "b", "c", "d"} {
		for _, key := range shards[name].keys() {
			owner := route(t, srv.URL, key, 1).Node
			if owner == name {
				continue
			}
			if owner != "e" {
				t.Fatalf("%s should move only to the new shard, router says %s", key, owner)
			}
			resp, _ := http.Get(shards[name].srv.URL + "/" + key)
			val, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			do(t, http.MethodPut, shards["e"].srv.URL+"/"+key, string(val))
			do(t, http.MethodDelete, shards[name].srv.URL+"/"+key, "")
			moved++
		}
	}
	if moved < n*12/100 || moved > n*28/100 {
		t.Fatalf("moved %d of %d keys, want about a fifth", moved, n)
	}
	// Every key is now readable from the shard the router names.
	for i := 0; i < n; i++ {
		key := fmt.Sprintf("order-%d", i)
		resp, err := http.Get(shards[route(t, srv.URL, key, 1).Node].srv.URL + "/" + key)
		if err != nil || resp.StatusCode != 200 {
			t.Fatalf("%s lost after rebalancing", key)
		}
		resp.Body.Close()
	}
}

// Replication factor 2: every key is written to both nodes of its
// preference list. When a node is removed (it died), every key can still be
// read from the first surviving replica, which the router now lists first.
func TestReplicasSurviveANodeFailure(t *testing.T) {
	shards := map[string]*shard{}
	for _, n := range []string{"a", "b", "c"} {
		shards[n] = newShard(t)
	}
	srv := startRouter(t, chash.NewRing(160, "a", "b", "c"), 2)
	for i := 0; i < 100; i++ {
		key := fmt.Sprintf("k%d", i)
		for _, node := range route(t, srv.URL, key, 2).Replicas {
			do(t, http.MethodPut, shards[node].srv.URL+"/"+key, key)
		}
	}
	shards["b"].srv.Close()
	if code := do(t, http.MethodDelete, srv.URL+"/nodes/b", ""); code != http.StatusNoContent {
		t.Fatalf("remove b: %d", code)
	}
	for i := 0; i < 100; i++ {
		key := fmt.Sprintf("k%d", i)
		owner := route(t, srv.URL, key, 1).Node
		resp, err := http.Get(shards[owner].srv.URL + "/" + key)
		if err != nil || resp.StatusCode != 200 {
			t.Fatalf("%s unreadable on %s after b failed", key, owner)
		}
		resp.Body.Close()
	}
}

// Two operators add the same node at once: exactly one wins.
func TestConcurrentAddsOfTheSameNodeGetOne201(t *testing.T) {
	srv := startRouter(t, chash.NewRing(160, "a"), 1)
	codes := make(chan int, 8)
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			codes <- do(t, http.MethodPost, srv.URL+"/nodes", `{"name":"b"}`)
		}()
	}
	wg.Wait()
	close(codes)
	count := map[int]int{}
	for c := range codes {
		count[c]++
	}
	if count[http.StatusCreated] != 1 || count[http.StatusConflict] != 7 {
		t.Fatalf("status counts %v", count)
	}
}

// Bounded load on top of the router: the preference list from HTTP is the
// order in which a client tries nodes, and BoundedLoad (same ring) shows
// the spill-over follows that order for a hot key.
func TestBoundedLoadFollowsTheRoutersPreferenceList(t *testing.T) {
	ring := chash.NewRing(160, "a", "b", "c", "d")
	srv := startRouter(t, ring, 4)
	pref := route(t, srv.URL, "hot", 4).Replicas
	b, _ := chash.NewBoundedLoad(chash.NewRing(160, "a", "b", "c", "d"), 1.25)
	var order []string
	seen := map[string]bool{}
	for i := 0; i < 40; i++ {
		n, _, _ := b.Acquire("hot")
		if !seen[n] {
			seen[n] = true
			order = append(order, n)
		}
	}
	for i, n := range order {
		if pref[i] != n {
			t.Fatalf("spill order %v, router preference %v", order, pref)
		}
	}
	if len(order) < 3 {
		t.Fatalf("40 requests for one key should spill over at least 3 nodes, got %v", order)
	}
}
