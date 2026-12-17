// Command router serves a consistent-hash ring over HTTP.
//
//	go run ./cmd/router -nodes a,b,c                 # listens on 127.0.0.1:8080
//	curl 127.0.0.1:8080/route/user-42?replicas=2
//	curl -X POST -d '{"name":"d"}' 127.0.0.1:8080/nodes
//	curl -X DELETE 127.0.0.1:8080/nodes/b
//
// The ring lives in this process's memory; in production its membership
// would come from a coordination service (ZooKeeper, etcd, Consul) or a
// gossip protocol so that every router and client sees the same nodes.
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"log"
	"net/http"
	"strings"

	chash "tutorials/system-design/consistent-hashing"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:8080", "listen address")
	nodes := flag.String("nodes", "a,b,c", "comma-separated initial node names")
	vnodes := flag.Int("vnodes", 160, "virtual nodes per physical node")
	replicas := flag.Int("replicas", 2, "default preference-list length")
	flag.Parse()

	var names []string
	for _, n := range strings.Split(*nodes, ",") {
		if n = strings.TrimSpace(n); n != "" {
			names = append(names, n)
		}
	}
	ring := chash.NewRing(*vnodes, names...)
	log.Printf("router on http://%s with nodes %v (%d virtual nodes each)", *addr, ring.Nodes(), ring.VNodes())
	log.Fatal(http.ListenAndServe(*addr, chash.NewRouter(ring, *replicas)))
}
