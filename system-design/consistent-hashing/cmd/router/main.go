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
// (-quiet turns that off). The ring lives in this process's memory; in
// production its membership would come from a coordination service
// (ZooKeeper, etcd, Consul) or a gossip protocol so that every router and
// client sees the same nodes, and the X-Ring-Version header on every answer
// tells a caching client when to refresh.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"errors"
	"flag"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	chash "tutorials/system-design/consistent-hashing"
)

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
	srv := &http.Server{Addr: *addr, Handler: chash.NewRouterWith(ring, cfg), ReadHeaderTimeout: 5 * time.Second}

	// Stop cleanly on Ctrl-C or SIGTERM: finish in-flight requests first.
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdown)
	}()
	logger.Info("router listening", "url", "http://"+*addr, "nodes", ring.Nodes(), "vnodes", ring.VNodes(), "ring_version", ring.Version())
	if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		logger.Error("router stopped", "error", err.Error())
		os.Exit(1)
	}
}
