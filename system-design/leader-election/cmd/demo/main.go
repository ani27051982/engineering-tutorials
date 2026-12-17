// Command demo runs a five-node Raft election in real time and serves each
// node's status over HTTP.
//
//	go run ./cmd/demo                      # nodes on 127.0.0.1:8081-8085
//	curl 127.0.0.1:8081/status
//
// One tick is 10 ms, so the election timeout is 150-300 ms and heartbeats
// go out every 50 ms. Every few seconds the demo crashes the current
// leader (and restarts the node it crashed before), so you can watch a new
// election through the status endpoints. Press Ctrl-C to stop.
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"log"
	"net/http"
	"time"

	election "tutorials/system-design/leader-election"
)

func main() {
	basePort := flag.Int("base-port", 8081, "node i listens on base-port+i-1")
	seed := flag.Uint64("seed", 1, "seed for timeouts and network delays")
	crashEvery := flag.Duration("crash-every", 5*time.Second, "crash the leader this often (0 = never)")
	tick := flag.Duration("tick", 10*time.Millisecond, "real time per simulated tick")
	flag.Parse()

	ids := []int{1, 2, 3, 4, 5}
	c, err := election.NewCluster(ids, election.DefaultRaftConfig(), election.NetConfig{MinDelay: 1, MaxDelay: 3}, *seed)
	if err != nil {
		log.Fatal(err)
	}
	for _, id := range ids {
		addr := fmt.Sprintf("127.0.0.1:%d", *basePort+id-1)
		h := election.RaftStatusHandler(c, id)
		go func() { log.Fatal(http.ListenAndServe(addr, h)) }()
		log.Printf("node %d status at http://%s/status", id, addr)
	}

	ticker := time.NewTicker(*tick)
	defer ticker.Stop()
	seen, crashed := 0, 0
	lastCrash := time.Now()
	for range ticker.C {
		c.Tick()
		events := c.Events()
		for _, e := range events[seen:] {
			if e.Kind == "leader" || e.Kind == "step-down" || e.Kind == "crash" || e.Kind == "restart" {
				log.Printf("tick %4d  node %d  %-9s term %d  %s", e.Tick, e.Node, e.Kind, e.Term, e.Detail)
			}
		}
		seen = len(events)
		if *crashEvery > 0 && time.Since(lastCrash) >= *crashEvery {
			if id, _, ok := c.Leader(); ok {
				if crashed != 0 {
					c.Restart(crashed)
				}
				c.Crash(id)
				crashed = id
				lastCrash = time.Now()
			}
		}
	}
}
