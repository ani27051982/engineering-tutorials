// The real-HTTP half of make load-test: three cache nodes in cluster mode
// (synchronous replication, replication factor 2) on loopback ports chosen
// by the OS, a coordinator pushing the map over HTTP, and N concurrent
// cluster clients doing cache-aside reads and fills. It prints speed
// numbers but checks only correctness: no errors, and the nodes' own
// GET /metrics add up to what the clients did. Speed depends on the
// machine, so it is never asserted.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	dcache "tutorials/system-design/distributed-cache"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Requests     int
	Gets, Hits, Sets      int
	Errors                int
	Elapsed               time.Duration
	RPS                   float64
	P50Ms, P95Ms, P99Ms   float64
	MetricGets            float64 // dcache_ops_total{op="get"} over every node
	MetricWrites          float64 // dcache_ops_total{op="cluster_write"} over every node
	MetricReplicated      float64 // dcache_ops_total{op="replicate",result="ok"} over every node
	MetricHTTPCacheGets   float64 // dcache_http_requests_total{route="GET /cache/{key}"}
	ReplicaKeysConsistent bool    // every key is on both owners with the same version
}

// RunHTTP runs requests operations (reads, plus a fill after each miss)
// from clients goroutines against a real 3-node cluster.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests}
	clock := dcache.SystemClock{}
	nodes := map[string]*dcache.Node{}
	addrs := map[string]string{}
	members := map[string]dcache.Member{}
	for _, name := range []string{"a", "b", "c"} {
		n := dcache.NewNodeWithStore(name, dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 64 << 20}, clock))
		n.ConfigureCluster(dcache.ClusterNodeConfig{})
		srv := httptest.NewServer(n)
		defer srv.Close()
		nodes[name], addrs[name] = n, srv.URL
		members[name] = dcache.NewHTTPNode(srv.URL, nil)
	}
	// A long lease: this run checks the data path, not failover.
	coord := dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: dcache.Sync, Lease: time.Hour, Addrs: addrs}, members)
	if missed := coord.Publish(); len(missed) > 0 {
		return res, fmt.Errorf("could not publish the map to %v", missed)
	}
	keys := skewed(requests)

	var next atomic.Int64
	var mu sync.Mutex
	samples := make([]float64, 0, requests)
	var wg sync.WaitGroup
	start := time.Now()
	var firstErr error
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			client, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
				MapSource: dcache.NewHTTPNode(addrs["a"], nil).FetchMap, RefreshEvery: time.Hour,
			})
			if err != nil {
				mu.Lock()
				res.Errors++
				firstErr = err
				mu.Unlock()
				return
			}
			var local []float64
			gets, hits, sets, errs := 0, 0, 0, 0
			for {
				i := next.Add(1)
				if i > int64(requests) {
					break
				}
				key := keys[i-1]
				t := time.Now()
				_, ok, err := client.Get(key)
				gets++
				switch {
				case err != nil:
					errs++
				case ok:
					hits++
				default:
					// Cache-aside fill with the "row version" 1.
					if err := client.SetAt(key, "row for "+key, 1, time.Minute); err != nil {
						errs++
					}
					sets++
				}
				local = append(local, float64(time.Since(t))/float64(time.Millisecond))
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Gets += gets
			res.Hits += hits
			res.Sets += sets
			res.Errors += errs
			mu.Unlock()
		}()
	}
	wg.Wait()
	if firstErr != nil {
		return res, firstErr
	}
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = dcache.Percentile(samples, 50)
	res.P95Ms = dcache.Percentile(samples, 95)
	res.P99Ms = dcache.Percentile(samples, 99)

	for _, name := range []string{"a", "b", "c"} {
		resp, err := http.Get(addrs[name] + "/metrics")
		if err != nil {
			return res, err
		}
		body, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		text := string(body)
		res.MetricGets += SumMetric(text, "dcache_ops_total", `op="get"`)
		res.MetricWrites += SumMetric(text, "dcache_ops_total", `op="cluster_write"`)
		res.MetricReplicated += SumMetric(text, "dcache_ops_total", `op="replicate",result="ok"`)
		res.MetricHTTPCacheGets += SumMetric(text, "dcache_http_requests_total", `route="GET /cache/{key}"`)
	}
	res.ReplicaKeysConsistent = consistent(coord.Map(), nodes)
	return res, nil
}

// skewed returns n keys over 2,000 where low numbers are much more popular.
func skewed(n int) []string {
	out := make([]string, n)
	x := uint64(88172645463325252)
	for i := range out {
		x ^= x << 13
		x ^= x >> 7
		x ^= x << 17
		u := float64(x%1_000_000) / 1_000_000
		out[i] = "item:" + strconv.Itoa(int(2000*u*u*u))
	}
	return out
}

// consistent checks that every key stored anywhere is on exactly its
// owners, with the same version on each (what sync replication promises).
func consistent(m dcache.ClusterMap, nodes map[string]*dcache.Node) bool {
	for name, n := range nodes {
		for _, ke := range n.Store().Snapshot(0) {
			owners := m.Owners(ke.Key)
			if owners[0] != name && owners[1] != name {
				return false
			}
			for _, o := range owners {
				r, _ := nodes[o].Get(ke.Key, 0)
				if r.Version != ke.Entry.Version {
					return false
				}
			}
		}
	}
	return true
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	switch {
	case r.Errors != 0:
		return fmt.Errorf("%d of %d requests failed", r.Errors, r.Requests)
	case r.Gets != r.Requests:
		return fmt.Errorf("%d gets for %d requests", r.Gets, r.Requests)
	case int(r.MetricGets) != r.Gets || int(r.MetricHTTPCacheGets) != r.Gets:
		return fmt.Errorf("nodes counted %v gets (%v over HTTP), clients sent %d", r.MetricGets, r.MetricHTTPCacheGets, r.Gets)
	case int(r.MetricWrites) != r.Sets:
		return fmt.Errorf("nodes counted %v primary writes, clients sent %d", r.MetricWrites, r.Sets)
	case int(r.MetricReplicated) != r.Sets:
		return fmt.Errorf("replicas applied %v batches, want one per write (%d)", r.MetricReplicated, r.Sets)
	case !r.ReplicaKeysConsistent:
		return fmt.Errorf("a key is missing from one of its owners or has different versions")
	}
	return nil
}

// SumMetric adds up the samples of one metric in a Prometheus text
// exposition whose labels contain filter ("" = every sample).
func SumMetric(text, name, filter string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, name) || strings.HasPrefix(line, "#") {
			continue
		}
		rest := line[len(name):]
		if !(strings.HasPrefix(rest, "{") || strings.HasPrefix(rest, " ")) || !strings.Contains(rest, filter) {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		if v, err := strconv.ParseFloat(line[i+1:], 64); err == nil {
			total += v
		}
	}
	return total
}
