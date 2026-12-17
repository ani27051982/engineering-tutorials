// Command cluster starts three cache nodes on 127.0.0.1, runs a cache-aside
// workload against them over real HTTP, stops one node to show failover,
// and prints what happened. It exits when the demo is done.
//
//	go run ./cmd/cluster
//	go run ./cmd/cluster -reads 5000 -db-latency 2ms -serve   # keep serving afterwards
//
// With -serve the nodes stay up after the demo so you can try them:
//
//	curl -i -X PUT --data Ada 'http://127.0.0.1:PORT/cache/user:1?version=1&ttl_ms=60000'
//	curl -i http://127.0.0.1:PORT/cache/user:1
//	curl -i -H 'If-None-Match: "v1"' http://127.0.0.1:PORT/cache/user:1
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/scenarios"
)

func main() {
	reads := flag.Int("reads", 2000, "cache-aside reads in the demo workload")
	capacity := flag.Int("capacity", 50, "entries per cache node")
	latency := flag.Duration("db-latency", time.Millisecond, "simulated database latency per call")
	serve := flag.Bool("serve", false, "keep the nodes running after the demo (Ctrl-C to stop)")
	flag.Parse()

	nodes := map[string]*dcache.Node{}
	apis := map[string]dcache.NodeAPI{}
	for _, name := range []string{"a", "b", "c"} {
		n := dcache.NewNode(name, *capacity, dcache.SystemClock{})
		url, err := n.Start("")
		if err != nil {
			log.Fatal(err)
		}
		defer n.Stop()
		nodes[name] = n
		apis[name] = dcache.NewHTTPNode(url, nil)
		fmt.Printf("node %s listening on %s\n", name, url)
	}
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
	db := dcache.NewSlowDB(data, *latency, time.Sleep)
	aside := dcache.NewCacheAside(client, db, time.Minute)

	run := func(label string) {
		start := time.Now()
		for _, k := range scenarios.SkewedKeys(42, 7, 200, *reads) {
			if _, err := aside.Get(k); err != nil {
				log.Fatal(err)
			}
		}
		st := aside.Stats()
		fmt.Printf("%-22s %5d reads in %v: hit ratio %d.%d%%, %d database reads so far\n",
			label, *reads, time.Since(start).Round(time.Millisecond), st.HitPermille/10, st.HitPermille%10, db.Reads())
	}
	run("all nodes up:")
	_ = nodes["b"].Stop()
	fmt.Println("stopped node b")
	run("node b down:")
	cs := client.Stats()
	fmt.Printf("client: %d near-cache hits, %d cluster hits, %d failovers, %d errors\n",
		cs.NearHits, cs.Hits, cs.Failovers, cs.Errors)

	if *serve {
		fmt.Println("serving nodes a and c; Ctrl-C to stop")
		stop := make(chan os.Signal, 1)
		signal.Notify(stop, os.Interrupt)
		<-stop
	}
}
