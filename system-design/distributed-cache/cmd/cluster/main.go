// Command cluster runs the distributed cache on 127.0.0.1 over real HTTP
// and prints what happens. Node a always listens on -addr (127.0.0.1:18008
// by default); the other nodes take ports the OS picks, and their URLs are
// printed when they start. It exits when the demo is done.
//
//	go run ./cmd/cluster                       # both parts, then exit
//	go run ./cmd/cluster -serve                # keep the cluster-mode nodes up (Ctrl-C)
//	go run ./cmd/cluster -serve -no-demo       # only start and serve (what make run-all checks)
//
// Part 1 is the basic design: client-side replication, cache-aside in front
// of a slow database, a node stopped and the client failing over.
//
// Part 2 is cluster mode: the nodes replicate to each other (primary and
// replica, synchronous, replication factor 2), a coordinator publishes the
// cluster map with an epoch and leases, a gossip failure detector declares
// a stopped node dead, its replicas are promoted, and a new node joins
// warm. The detector is a simulation inside this process that is told which
// node is stopped; no heartbeats go over the network. The control plane runs
// on a clock that the demo can jump forward, so the 2 s failure timeout does
// not make you wait.
//
// With -serve the part 2 nodes keep running and the map is republished
// every 500 ms (which renews the leases). Nothing detects failures there: a
// node that dies stays in the map. With -no-demo (epoch 1, members a, b, c)
// node a is the primary of user:0, so try:
//
//	curl -i -X PUT --data Ada 'http://127.0.0.1:18008/cache/user:0?version=1&ttl_ms=60000&epoch=1'
//	curl -i http://127.0.0.1:18008/cache/user:0
//	curl -i -H 'If-None-Match: "v1"' http://127.0.0.1:18008/cache/user:0
//	curl -s http://127.0.0.1:18008/cluster/map
//	curl -s http://127.0.0.1:18008/metrics
//
// Every HTTP request is logged as one JSON line on stderr (with its request
// id) unless -quiet is set.
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"io"
	"log"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"sync/atomic"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
)

// jumpClock is the wall clock plus an offset that the demo can move
// forward: TTLs and leases run in real time while serving, and the failure
// detector's seconds can be skipped during the demo.
type jumpClock struct{ offset atomic.Int64 }

func (c *jumpClock) Now() time.Time          { return time.Now().Add(time.Duration(c.offset.Load())) }
func (c *jumpClock) Advance(d time.Duration) { c.offset.Add(int64(d)) }

func main() {
	addr := flag.String("addr", "127.0.0.1:18008", "listen address of node a (the other nodes use ports the OS picks)")
	reads := flag.Int("reads", 2000, "cache-aside reads in the part 1 workload")
	capacity := flag.Int("capacity", 50, "entries per cache node in part 1")
	latency := flag.Duration("db-latency", time.Millisecond, "simulated database latency per call in part 1")
	serve := flag.Bool("serve", false, "keep the cluster-mode nodes running after the demo (Ctrl-C to stop)")
	noDemo := flag.Bool("no-demo", false, "skip the demo workloads (use with -serve)")
	quiet := flag.Bool("quiet", false, "no JSON request logs")
	flag.Parse()

	var logger *slog.Logger
	if !*quiet {
		logger = slog.New(slog.NewJSONHandler(os.Stderr, nil))
	}
	if !*noDemo {
		basic(*addr, *reads, *capacity, *latency, logger)
		fmt.Println()
	}
	clusterMode(*addr, !*noDemo, *serve, logger)
}

// basic is part 1: client-side replication and cache-aside.
func basic(addr string, reads, capacity int, latency time.Duration, logger *slog.Logger) {
	fmt.Println("== part 1: client-side replication and cache-aside ==")
	nodes := map[string]*dcache.Node{}
	apis := map[string]dcache.NodeAPI{}
	// Part 1 has its own connection pool, closed at the end, so part 2's
	// first request to -addr does not pick up a connection to the old node.
	transport := http.DefaultTransport.(*http.Transport).Clone()
	httpClient := &http.Client{Timeout: 2 * time.Second, Transport: transport}
	for i, name := range []string{"a", "b", "c"} {
		n := dcache.NewNode(name, capacity, dcache.SystemClock{})
		n.SetLogger(logger)
		listen := ""
		if i == 0 {
			listen = addr
		}
		url, err := n.Start(listen)
		if err != nil {
			log.Fatal(err)
		}
		nodes[name] = n
		apis[name] = dcache.NewHTTPNode(url, httpClient)
		fmt.Printf("node %s listening on %s\n", name, url)
	}
	defer func() {
		for _, n := range nodes {
			_ = n.Stop() // frees -addr for part 2
		}
		transport.CloseIdleConnections()
	}()
	client, err := dcache.NewClient(dcache.Config{
		Nodes:    apis,
		Versions: dcache.NewCounter(uint64(time.Now().UnixNano())),
		Near:     &dcache.NearConfig{Capacity: 8, HotAfter: 3, RevalidateAfter: 500 * time.Millisecond},
	})
	if err != nil {
		log.Fatal(err)
	}
	data := map[string]string{}
	for i := 0; i < 200; i++ {
		data[fmt.Sprintf("key-%d", i)] = fmt.Sprintf("row-%d", i)
	}
	db := dcache.NewSlowDB(data, latency, time.Sleep)
	aside := dcache.NewCacheAside(client, db, time.Minute)

	run := func(label string) {
		start := time.Now()
		for _, k := range scenarios.SkewedKeys(42, 7, 200, reads) {
			if _, err := aside.Get(k); err != nil {
				log.Fatal(err)
			}
		}
		st := aside.Stats()
		fmt.Printf("%-22s %5d reads in %v: hit ratio %d.%d%%, %d database reads so far\n",
			label, reads, time.Since(start).Round(time.Millisecond), st.HitPermille/10, st.HitPermille%10, db.Reads())
	}
	run("all nodes up:")
	_ = nodes["b"].Stop()
	fmt.Println("stopped node b")
	run("node b down:")
	cs := client.Stats()
	fmt.Printf("client: %d near-cache hits, %d cluster hits, %d failovers, %d errors\n",
		cs.NearHits, cs.Hits, cs.Failovers, cs.Errors)
}

// clusterMode is part 2: server-side replication, failure detection,
// failover with epochs and a warm join.
func clusterMode(addr string, demo, serve bool, logger *slog.Logger) {
	if demo {
		fmt.Println("== part 2: cluster mode (synchronous primary/replica replication, RF 2) ==")
	}
	clock := &jumpClock{}
	nodes := map[string]*dcache.Node{}
	addrs := map[string]string{}
	members := map[string]dcache.Member{}
	var stops []func()
	// The coordinator's calls: they must fail well within the 1.5 s lease.
	control := &http.Client{Timeout: time.Second}
	start := func(name, listen string) *dcache.HTTPNode {
		n := dcache.NewNodeWithStore(name, dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 16 << 20, Automove: true}, clock))
		n.ConfigureCluster(dcache.ClusterNodeConfig{})
		n.SetLogger(logger)
		url, err := n.Start(listen)
		if err != nil {
			log.Fatal(err)
		}
		nodes[name], addrs[name] = n, url
		// Sends replicas again what they missed while out of reach.
		stops = append(stops, n.StartReplicationLoop(100*time.Millisecond))
		fmt.Printf("node %s listening on %s\n", name, url)
		return dcache.NewHTTPNode(url, control)
	}
	for i, name := range []string{"a", "b", "c"} {
		listen := ""
		if i == 0 {
			listen = addr
		}
		members[name] = start(name, listen)
	}
	defer func() {
		for _, stop := range stops {
			stop()
		}
		for _, n := range nodes {
			_ = n.Stop()
		}
	}()
	coord := dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: dcache.Sync, Clock: clock, Addrs: addrs}, members)
	if missed := coord.Publish(); len(missed) > 0 {
		log.Fatalf("could not publish the map to %v", missed)
	}
	if demo {
		clusterDemo(clock, coord, nodes, addrs, start)
	}
	if !serve {
		return
	}
	fmt.Printf("serving cluster mode on %s (map epoch %d, members %s); Ctrl-C to stop\n",
		addrs["a"], coord.Map().Epoch, strings.Join(coord.Map().Members, ","))
	ticker := time.NewTicker(500 * time.Millisecond)
	defer ticker.Stop()
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	for {
		select {
		case <-stop:
			return
		case <-ticker.C:
			coord.Publish() // renews the leases
		}
	}
}

func clusterDemo(clock *jumpClock, coord *dcache.Coordinator, nodes map[string]*dcache.Node, addrs map[string]string,
	start func(name, listen string) *dcache.HTTPNode) {
	client, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: dcache.MapFrom(nil, addrs["a"], addrs["b"], addrs["c"]), Clock: clock, RefreshEvery: 500 * time.Millisecond,
	})
	if err != nil {
		log.Fatal(err)
	}
	const keys = 300
	for i := 0; i < keys; i++ {
		if i%50 == 0 {
			coord.Publish() // the leases run in real time here
		}
		if err := client.SetAt(fmt.Sprintf("user:%d", i), fmt.Sprintf("row-%d", i), uint64(i+1), 10*time.Minute); err != nil {
			log.Fatal(err)
		}
	}
	readAll := func(label string) {
		hits := 0
		for i := 0; i < keys; i++ {
			if v, ok, err := client.Get(fmt.Sprintf("user:%d", i)); err == nil && ok && v == fmt.Sprintf("row-%d", i) {
				hits++
			}
		}
		st := client.Stats()
		fmt.Printf("%-28s %d of %d keys read back, map epoch %d, client read errors %d\n",
			label, hits, keys, client.Map().Epoch, st.ReadErrors)
	}
	readAll("wrote 300 keys (sync, RF 2):")

	// Stop b. Gossip rounds every 200 ms on the jump clock until the
	// coordinator's verdict removes it.
	_ = nodes["b"].Stop()
	gossip := dcache.NewGossip(coord.Map().Members, dcache.GossipConfig{Seed: 1}, clock.Now())
	gossip.SetUp("b", false)
	took := time.Duration(0)
	for removed := false; !removed; {
		clock.Advance(200 * time.Millisecond)
		took += 200 * time.Millisecond
		gossip.Tick(clock.Now())
		coord.Tick(func(name string) dcache.MemberState { return gossip.Verdict(name, clock.Now()) })
		removed = !strings.Contains(","+strings.Join(coord.Map().Members, ",")+",", ",b,")
	}
	fmt.Printf("stopped node b: gossip declared it dead after %v of virtual time; coordinator moved to epoch %d, members %s\n",
		took, coord.Map().Epoch, strings.Join(coord.Map().Members, ","))
	clock.Advance(time.Second) // the client's next call reloads the map
	readAll("after failover:")

	d := start("d", "")
	sent, err := coord.Join("d", d, dcache.JoinOptions{Warm: true, Addr: addrs["d"]})
	if err != nil {
		log.Fatal(err)
	}
	fmt.Printf("node d joined warm: %d entries handed off before the switch, epoch %d, members %s\n",
		sent, coord.Map().Epoch, strings.Join(coord.Map().Members, ","))
	clock.Advance(time.Second)
	readAll("after the warm join:")
	cs := client.Stats()
	fmt.Printf("cluster client: %d gets, %d hits, %d failovers, %d map refreshes, %d errors\n",
		cs.Gets, cs.Hits, cs.Failovers, cs.Refreshes, cs.ReadErrors+cs.WriteErrors)

	fmt.Printf("GET %s/metrics (excerpt):\n", addrs["a"])
	resp, err := http.Get(addrs["a"] + "/metrics")
	if err != nil {
		log.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	for _, line := range strings.Split(string(body), "\n") {
		for _, prefix := range []string{`dcache_ops_total{op="get"`, `dcache_ops_total{op="cluster_write"`, "dcache_cluster_epoch{", "dcache_keys{", "dcache_memory_used_bytes{"} {
			if strings.HasPrefix(line, prefix) {
				fmt.Println("  " + line)
			}
		}
	}
}
