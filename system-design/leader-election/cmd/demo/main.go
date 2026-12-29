// Command demo runs a five-node Raft cluster in real time: leader
// election, log replication into a key-value store, snapshots, and an HTTP
// server per node with /status, /metrics and a /kv API.
//
//	go run ./cmd/demo                       # node 1 on 127.0.0.1:18010
//	curl 127.0.0.1:18010/status
//	curl 127.0.0.1:18010/metrics
//	curl -X PUT -d blue 127.0.0.1:18010/kv/color   # 421 + X-Raft-Leader if node 1 is not the leader
//
// Node 1 listens on -addr (default 127.0.0.1:18010). Nodes 2 to 5 listen on
// port 0 (a free port the OS picks) and their addresses are printed at
// start. One tick is 10 ms, so the election timeout is 150-300 ms and
// heartbeats go out every 50 ms. A background writer commits one counter
// write every -write-every, and every -crash-every the demo crashes the
// current leader (and restarts the node it crashed before), so you can
// watch elections, log repair and catch-up through the endpoints. Each
// /kv request writes one JSON log line to stderr. Press Ctrl-C to stop.
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"log"
	"log/slog"
	"net"
	"net/http"
	"os"
	"time"

	election "tutorials/system-design/leader-election"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18010", "listen address of node 1 (nodes 2-5 use port 0)")
	seed := flag.Uint64("seed", 1, "seed for timeouts and network delays")
	crashEvery := flag.Duration("crash-every", 5*time.Second, "crash the leader this often (0 = never)")
	writeEvery := flag.Duration("write-every", 200*time.Millisecond, "background writer period (0 = no writes)")
	tick := flag.Duration("tick", 10*time.Millisecond, "real time per simulated tick")
	flag.Parse()
	run(*addr, *seed, *crashEvery, *writeEvery, *tick, nil)
}

// commitTimeout is how long a request waits for its commit or read round.
const commitTimeout = 2 * time.Second

// newServer sets the time limits a server on a real network needs: without
// them a client that sends half a request, or never reads its answer, holds a
// connection and a goroutine for ever.
func newServer(h http.Handler) *http.Server {
	return &http.Server{
		Handler:           h,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      15 * time.Second, // counted from the header: ReadTimeout plus commitTimeout and a margin
		IdleTimeout:       90 * time.Second,
		MaxHeaderBytes:    16 << 10,
	}
}

// run starts the cluster and its servers and ticks until stop is closed
// (main passes nil: it runs until Ctrl-C).
func run(addr string, seed uint64, crashEvery, writeEvery, tick time.Duration, stop <-chan struct{}) {
	ids := []int{1, 2, 3, 4, 5}
	c, err := election.NewCluster(ids, election.ReplicationConfig(), election.NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
	if err != nil {
		log.Fatal(err)
	}
	c.SetTickDuration(tick)
	logger := slog.New(slog.NewJSONHandler(os.Stderr, nil))
	for _, id := range ids {
		listen := "127.0.0.1:0"
		if id == 1 {
			listen = addr
		}
		ln, err := net.Listen("tcp", listen)
		if err != nil {
			log.Fatal(err)
		}
		h := election.NewNodeServer(c, id, election.NodeServerOptions{Timeout: commitTimeout, Logger: logger})
		srv := newServer(h)
		go func() {
			if err := srv.Serve(ln); err != http.ErrServerClosed {
				log.Fatal(err)
			}
		}()
		defer srv.Close()
		log.Printf("node %d at http://%s (/status /metrics /kv/{key})", id, ln.Addr())
	}
	if writeEvery > 0 {
		go writer(c, writeEvery, stop)
	}

	ticker := time.NewTicker(tick)
	defer ticker.Stop()
	seen, crashed := 0, 0
	lastCrash := time.Now()
	for {
		select {
		case <-stop:
			return
		case <-ticker.C:
		}
		c.Tick()
		var events []election.Event
		events, seen = c.EventsSince(seen)
		for _, e := range events {
			switch e.Kind {
			case "leader", "step-down", "crash", "restart", "truncate", "snapshot", "install-snapshot":
				log.Printf("tick %5d  node %d  %-16s term %d  %s", e.Tick, e.Node, e.Kind, e.Term, e.Detail)
			}
		}
		if crashEvery > 0 && time.Since(lastCrash) >= crashEvery {
			if id, _, ok := c.Leader(); ok {
				if crashed != 0 {
					c.Restart(crashed)
				}
				log.Printf("crashing leader %d at commit index %d", id, c.Status(id).CommitIndex)
				c.Crash(id)
				crashed = id
				lastCrash = time.Now()
			}
		}
	}
}

// writer proposes counter=1, counter=2, ... to whichever node leads, each
// with client "demo-writer" and its own sequence number, retrying a write
// until it commits, so every value is applied exactly once. It returns once
// stop is closed (nil: never).
func writer(c *election.Cluster, every time.Duration, stop <-chan struct{}) {
	for seq := uint64(1); ; seq++ {
		time.Sleep(every)
		cmd := election.Command{Kind: "put", Key: "counter", Value: fmt.Sprint(seq), Client: "demo-writer", Seq: seq}
		for {
			select {
			case <-stop:
				return
			default:
			}
			id, _, ok := c.Leader()
			if !ok {
				time.Sleep(every)
				continue
			}
			p, err := c.Propose(id, cmd)
			if err != nil {
				time.Sleep(every)
				continue
			}
			if c.WaitUntil(2*time.Second, func() bool { d, _ := p.Result(); return d }) {
				if _, err := p.Result(); err == nil {
					break
				}
			}
		}
	}
}
