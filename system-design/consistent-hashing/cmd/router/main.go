// Command router serves a consistent-hash ring over HTTP.
//
//	go run ./cmd/router -nodes a,b,c                 # listens on 127.0.0.1:18007
//	curl 127.0.0.1:18007/route/user-42?replicas=2
//	curl -X POST -d '{"name":"d"}' 127.0.0.1:18007/nodes
//	curl -X POST -d '{"name":"big","weight":2,"zone":"z2"}' 127.0.0.1:18007/nodes
//	curl -X DELETE 127.0.0.1:18007/nodes/b
//	curl 127.0.0.1:18007/metrics                    # Prometheus text format
//
// Every request is logged as one JSON line on stderr with its request id
// (-quiet turns that off). The ring lives in this process's memory, and the
// X-Ring-Version header on every answer counts its changes. Both start again
// with the process; in production the members and their version would come
// from a coordination service (ZooKeeper, etcd, Consul) or a gossip protocol,
// so that every router and client sees the same nodes under the same number.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"flag"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	chash "tutorials/system-design/consistent-hashing"
)

// shutdownGrace is how long a stopping router waits for requests in flight.
// It is longer than newServer lets a request take to arrive, so that even a
// slow one still gets its answer.
const shutdownGrace = 12 * time.Second

// newServer sets a limit on everything a client can drag out: without
// ReadTimeout one that sends its body a byte at a time holds a connection
// and a goroutine for as long as it likes. The header limit also bounds the
// length of a key, and so the memory of the hot-key table.
func newServer(h http.Handler) *http.Server {
	return &http.Server{
		Handler:           h,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      20 * time.Second,  // from the end of the headers, so longer than the body may take
		IdleTimeout:       120 * time.Second, // longer than the 60 s many load balancers keep a connection
		MaxHeaderBytes:    16 << 10,
	}
}

// serve runs srv on ln until ctx ends, then stops taking connections and
// waits up to grace for the requests in flight. Serve itself returns as soon
// as Shutdown begins, so returning with it would cut those requests off.
func serve(ctx context.Context, srv *http.Server, ln net.Listener, grace time.Duration) error {
	stopped := make(chan error, 1)
	go func() { stopped <- srv.Serve(ln) }()
	select {
	case err := <-stopped:
		return err
	case <-ctx.Done():
	}
	limit, cancel := context.WithTimeout(context.Background(), grace)
	defer cancel()
	if err := srv.Shutdown(limit); err != nil {
		_ = srv.Close() // the grace is over: drop what is left
		return err
	}
	return nil
}

func main() {
	addr := flag.String("addr", "127.0.0.1:18007", "listen address")
	nodes := flag.String("nodes", "a,b,c", "comma-separated initial node names")
	vnodes := flag.Int("vnodes", 160, "virtual nodes per physical node (times its weight)")
	replicas := flag.Int("replicas", 2, "default preference-list length")
	quiet := flag.Bool("quiet", false, "do not log one line per request")
	flag.Parse()

	logger := slog.New(slog.NewJSONHandler(os.Stderr, nil))
	var names []string
	for _, n := range strings.Split(*nodes, ",") {
		if n = strings.TrimSpace(n); n != "" {
			names = append(names, n)
		}
	}
	ring := chash.NewRing(*vnodes, names...)
	cfg := chash.RouterConfig{Replicas: *replicas}
	if !*quiet {
		cfg.Logger = logger
	}
	ln, err := net.Listen("tcp", *addr)
	if err != nil {
		logger.Error("router stopped", "error", err.Error())
		os.Exit(1)
	}

	// Stop cleanly on Ctrl-C or SIGTERM: finish in-flight requests first.
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	logger.Info("router listening", "url", "http://"+*addr, "nodes", ring.Nodes(), "vnodes", ring.VNodes(), "ring_version", ring.Version())
	if err := serve(ctx, newServer(chash.NewRouterWith(ring, cfg)), ln, shutdownGrace); err != nil {
		logger.Error("router stopped", "error", err.Error())
		os.Exit(1)
	}
}
