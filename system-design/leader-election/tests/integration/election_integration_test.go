//go:build integration

// Package integration runs the leader-election examples together and over
// real HTTP on 127.0.0.1: a five-node Raft cluster with one status server
// per node, a fenced storage service that lease holders and Raft leaders
// write to, and the bully algorithm and Raft facing the same partition.
// Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	election "tutorials/system-design/leader-election"
)

var five = []int{1, 2, 3, 4, 5}

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func newCluster(t *testing.T, cfg election.RaftConfig, seed uint64) *election.Cluster {
	t.Helper()
	c, err := election.NewCluster(five, cfg, election.NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

// statusServers starts one HTTP server per node on 127.0.0.1 (port 0).
func statusServers(t *testing.T, c *election.Cluster) map[int]string {
	t.Helper()
	urls := map[int]string{}
	for _, id := range c.IDs() {
		srv := httptest.NewServer(election.RaftStatusHandler(c, id))
		t.Cleanup(srv.Close)
		urls[id] = srv.URL
	}
	return urls
}

func getStatus(t *testing.T, url string) election.NodeStatus {
	t.Helper()
	resp, err := http.Get(url + "/status")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET %s/status: %d", url, resp.StatusCode)
	}
	var s election.NodeStatus
	if err := json.NewDecoder(resp.Body).Decode(&s); err != nil {
		t.Fatal(err)
	}
	return s
}

// discoverLeader asks every node over HTTP and returns the leader that the
// node reporting the highest term names, as a client would.
func discoverLeader(t *testing.T, urls map[int]string) (leader, term int) {
	t.Helper()
	for _, id := range five {
		s := getStatus(t, urls[id])
		if s.Term > term && s.Leader != 0 {
			leader, term = s.Leader, s.Term
		}
	}
	return leader, term
}

func TestStatusEndpointsAgreeOnTheLeaderOverHTTP(t *testing.T) {
	c := newCluster(t, election.DefaultRaftConfig(), 1)
	urls := statusServers(t, c)

	// Hammer the endpoints while the cluster ticks: the handlers read
	// under the cluster's lock, so this must be race-free (go test -race).
	stop := make(chan struct{})
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		for {
			select {
			case <-stop:
				return
			default:
				resp, err := http.Get(urls[1] + "/status")
				if err == nil {
					_, _ = io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
			}
		}
	}()
	c.RunUntil(500, func() bool { _, _, ok := c.Leader(); return ok })
	c.Run(10)
	close(stop)
	wg.Wait()

	leader, term, _ := c.Leader()
	for _, id := range five {
		s := getStatus(t, urls[id])
		if s.Leader != leader || s.Term != term {
			t.Fatalf("node %d over HTTP: %+v, want leader %d term %d", id, s, leader, term)
		}
	}
	resp, err := http.Get(urls[3] + "/healthz")
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("healthz: %v %v", resp, err)
	}
	resp.Body.Close()
}

func TestPartitionSeenThroughStatusEndpoints(t *testing.T) {
	c := newCluster(t, election.DefaultRaftConfig(), 1)
	urls := statusServers(t, c)
	c.RunUntil(500, func() bool { _, _, ok := c.Leader(); return ok })
	old, oldTerm := discoverLeader(t, urls)

	c.Partition([]int{old})
	c.Run(100)
	if s := getStatus(t, urls[old]); s.Role == "leader" {
		t.Fatalf("isolated old leader still reports leader: %+v", s)
	}
	leader, term := discoverLeader(t, urls)
	if leader == old || term <= oldTerm {
		t.Fatalf("clients found %d/%d, old was %d/%d", leader, term, old, oldTerm)
	}

	c.Heal()
	c.RunUntil(300, func() bool {
		for _, id := range five {
			if c.Status(id).Leader == 0 {
				return false
			}
		}
		return len(c.Leaders()) == 1
	})
	final, finalTerm := discoverLeader(t, urls)
	for _, id := range five {
		if s := getStatus(t, urls[id]); s.Leader != final || s.Term != finalTerm {
			t.Fatalf("after heal node %d says %+v, want %d/%d", id, s, final, finalTerm)
		}
	}
	for term, ls := range c.LeadersByTerm() {
		if len(ls) != 1 {
			t.Fatalf("term %d had leaders %v", term, ls)
		}
	}
}

// storageServer puts a Storage behind HTTP:
//
//	PUT /kv/{key}?writer=A&token=3   body = value   -> 204, or 409 if fenced
//	GET /kv/{key}                                  -> 200 value, or 404
func storageServer(t *testing.T, s election.Storage) string {
	t.Helper()
	mux := http.NewServeMux()
	mux.HandleFunc("PUT /kv/{key}", func(w http.ResponseWriter, r *http.Request) {
		token, err := strconv.ParseUint(r.URL.Query().Get("token"), 10, 64)
		if err != nil {
			http.Error(w, "bad token", http.StatusBadRequest)
			return
		}
		body, _ := io.ReadAll(r.Body)
		if err := s.Write(r.URL.Query().Get("writer"), token, r.PathValue("key"), string(body)); errors.Is(err, election.ErrFenced) {
			http.Error(w, err.Error(), http.StatusConflict)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("GET /kv/{key}", func(w http.ResponseWriter, r *http.Request) {
		v, ok := s.Read(r.PathValue("key"))
		if !ok {
			http.NotFound(w, r)
			return
		}
		_, _ = io.WriteString(w, v)
	})
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return srv.URL
}

// httpStorage is a Storage client that writes through storageServer.
type httpStorage struct{ base string }

func (h httpStorage) Write(writer string, token uint64, key, value string) error {
	req, _ := http.NewRequest(http.MethodPut, fmt.Sprintf("%s/kv/%s?writer=%s&token=%d", h.base, key, writer, token), strings.NewReader(value))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusNoContent:
		return nil
	case http.StatusConflict:
		return election.ErrFenced
	default:
		return fmt.Errorf("status %d", resp.StatusCode)
	}
}

func (h httpStorage) Read(key string) (string, bool) {
	resp, err := http.Get(h.base + "/kv/" + key)
	if err != nil {
		return "", false
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", false
	}
	b, _ := io.ReadAll(resp.Body)
	return string(b), true
}

func (h httpStorage) Log() []election.WriteRecord { return nil }

func TestLeaseFencingOverHTTP(t *testing.T) {
	for _, fenced := range []bool{false, true} {
		t.Run(fmt.Sprintf("fenced=%v", fenced), func(t *testing.T) {
			var backend election.Storage = election.NewUnfencedStorage()
			if fenced {
				backend = election.NewFencedStorage()
			}
			store := httpStorage{storageServer(t, backend)}
			clk := election.NewFakeClock(t0)
			svc := election.NewLockService(clk)
			a := election.NewLeaseNode("A", svc, clk, 10*time.Second)
			b := election.NewLeaseNode("B", svc, clk, 10*time.Second)
			aStatus := httptest.NewServer(election.LeaseStatusHandler(a))
			defer aStatus.Close()

			a.Step()
			if err := a.Write(store, "config", "A-1"); err != nil {
				t.Fatal(err)
			}
			decided := a.IsLeader()
			clk.Advance(15 * time.Second) // A is paused through its lease
			b.Step()
			if err := b.Write(store, "config", "B-1"); err != nil {
				t.Fatal(err)
			}
			if !decided {
				t.Fatal("A believed it led before its pause")
			}
			late := a.Write(store, "config", "A-2")
			got, _ := store.Read("config")
			if fenced {
				if !errors.Is(late, election.ErrFenced) || got != "B-1" {
					t.Fatalf("fencing failed: err %v, value %q", late, got)
				}
			} else if late != nil || got != "A-2" {
				t.Fatalf("expected split brain without fencing: err %v, value %q", late, got)
			}

			// A's status endpoint reports what A believes and who holds the lock.
			resp, err := http.Get(aStatus.URL + "/status")
			if err != nil {
				t.Fatal(err)
			}
			var st election.LeaseStatus
			_ = json.NewDecoder(resp.Body).Decode(&st)
			resp.Body.Close()
			if st.Leader || st.Holder != "B" || st.Token != 1 {
				t.Fatalf("A's status %+v", st)
			}
		})
	}
}

// The Raft term is itself a fencing token: it only grows, and a new leader
// always has a higher term than any earlier one. Here a stale leader that
// has no CheckQuorum keeps writing with its old term after a partition,
// and the fenced storage turns it away.
func TestRaftTermAsFencingToken(t *testing.T) {
	cfg := election.DefaultRaftConfig()
	cfg.CheckQuorum = false
	c := newCluster(t, cfg, 1)
	store := httpStorage{storageServer(t, election.NewFencedStorage())}
	c.RunUntil(500, func() bool { _, _, ok := c.Leader(); return ok })
	old, oldTerm, _ := c.Leader()
	write := func(id, term int, v string) error {
		return store.Write(strconv.Itoa(id), uint64(term), "owner", v)
	}
	if err := write(old, oldTerm, "old-1"); err != nil {
		t.Fatal(err)
	}
	c.Partition([]int{old})
	c.Run(100)
	if c.Leaders()[old] != oldTerm {
		t.Fatal("setup: the old leader should still believe it leads")
	}
	leader, term, _ := c.Leader()
	if err := write(leader, term, "new-1"); err != nil {
		t.Fatal(err)
	}
	if err := write(old, oldTerm, "old-2"); !errors.Is(err, election.ErrFenced) {
		t.Fatalf("stale leader's write: %v", err)
	}
	if v, _ := store.Read("owner"); v != "new-1" {
		t.Fatalf("value %q", v)
	}
}

// The same split, two algorithms: bully elects a leader on each side,
// Raft elects one only on the side with a majority.
func TestBullyAndRaftUnderTheSamePartition(t *testing.T) {
	left, right := []int{1, 2, 3}, []int{4, 5}
	b := election.NewBully(five...)
	bl, br := b.ElectWithin(1, left), b.ElectWithin(4, right)
	if bl.Leader == 0 || br.Leader == 0 {
		t.Fatalf("bully: %d and %d", bl.Leader, br.Leader)
	}

	c := newCluster(t, election.DefaultRaftConfig(), 3)
	c.Partition(left, right) // split before any election
	c.Run(400)
	leaders := c.Leaders()
	if len(leaders) != 1 {
		t.Fatalf("raft leaders %v", leaders)
	}
	for id := range leaders {
		if id != 1 && id != 2 && id != 3 {
			t.Fatalf("raft leader %d is on the minority side", id)
		}
	}
}
