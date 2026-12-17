// Command server runs the stampede-protection service as a long-lived HTTP
// server: several app instances in one process sharing a sharded cache, a
// lease service and a slow fake database, so a stampede and each
// protection can be shown with curl and watched in GET /metrics.
//
//	go run ./cmd/server                          # or: make run (127.0.0.1:18114)
//	go run ./cmd/server -ttl 5s -db-latency 500ms
//	go run ./cmd/server -lock-latency 250ms -lock-timeout 50ms
//
// Routes: GET /items/{key}?mode=none|singleflight|lease|xfetch|stale|all
// (&instance=N picks the app instance, round robin otherwise), GET /metrics,
// GET /health, and the admin routes POST /admin/expire?key=K,
// /admin/flush, /admin/write?key=K, /admin/db?latency_ms=&fail=,
// /admin/lock?latency_ms=&timeout_ms=. One JSON log line per request.
// Ctrl-C drains in-flight requests before exiting.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18114", "listen address")
	instances := flag.Int("instances", 4, "app instances in this process (each with its own singleflight table)")
	shards := flag.Int("shards", 4, "cache shards")
	ttl := flag.Duration("ttl", 30*time.Second, "soft TTL of every cached value")
	dbLatency := flag.Duration("db-latency", 200*time.Millisecond, "cost of one recompute (database read)")
	lockLatency := flag.Duration("lock-latency", 0, "round trip to the lease service")
	lockTimeout := flag.Duration("lock-timeout", 0, "give up on a lease call after this and recompute without a lease (0: wait)")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()

	logOut := io.Writer(os.Stdout)
	if *quiet {
		logOut = io.Discard
	}
	svc, err := sp.NewService(sp.ServiceConfig{Instances: *instances, Shards: *shards, TTL: *ttl, DBLatency: *dbLatency,
		LockLatency: *lockLatency, LockTimeout: *lockTimeout, Logger: slog.New(slog.NewJSONHandler(logOut, nil)),
		Seed: uint64(time.Now().UnixNano())})
	if err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
	if err := serve(*addr, svc, *instances, *ttl, *dbLatency); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func serve(addr string, svc *sp.Service, instances int, ttl, dbLatency time.Duration) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second}
	fmt.Printf("stampede-protection service on http://%s (%d app instances, TTL %v, recompute %v); GET /items/{key}?mode=..., GET /metrics\n",
		ln.Addr(), instances, ttl, dbLatency)
	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	svc.Close()
	fmt.Println("drained, bye")
	return nil
}
