// Command server runs the shop API with load shedding as a long-lived HTTP
// server, so you can overload it with curl or a load generator and watch it
// shed in GET /metrics, GET /stats and GET /ready.
//
//	go run ./cmd/server                              # or: make run (127.0.0.1:18138)
//	go run ./cmd/server -strategy none               # no shedding: overload it and watch goodput fall
//	go run ./cmd/server -workers 4 -shards 4 -per-shard
//
// Routes: POST /checkout (critical, needs an Idempotency-Key header),
// GET /browse/{item}, GET /search?q= (expensive), GET /prefetch/{item}
// (background), GET /health (liveness), GET /ready (readiness), GET /stats,
// GET /metrics. Request headers: X-Deadline-Ms (time left), X-Tenant,
// X-Retry-Attempt, X-Request-Id. One JSON log line per request with its
// request id. Ctrl-C drains in-flight requests before exiting.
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

	ls "tutorials/system-design/scalability/load-shedding"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18138", "listen address")
	strategy := flag.String("strategy", ls.StrategyFull, fmt.Sprintf("shedding strategy: one of %v", ls.Strategies))
	workers := flag.Int("workers", 8, "requests served at once")
	unit := flag.Duration("cost-unit", 5*time.Millisecond, "simulated work of cost 1 (browse 1, checkout 2, search 6)")
	shards := flag.Int("shards", 1, "number of shards (items are hashed to shards)")
	perShard := flag.Bool("per-shard", false, "one limiter per shard instead of one global limiter")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *strategy, *workers, *unit, *shards, *perShard, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr, strategy string, workers int, unit time.Duration, shards int, perShard, quiet bool) error {
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	cfg, err := ls.Preset(strategy, workers, unit)
	if err != nil {
		return err
	}
	svc, err := ls.NewService(ls.ServiceConfig{Shed: cfg, Shards: shards, PerShard: perShard,
		Logger: slog.New(slog.NewJSONHandler(logOut, nil))})
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	// Limits on the connection itself: no limiter sees a request before its
	// headers are in. The handler puts its own time limit on the body.
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 2 * time.Minute,
		MaxHeaderBytes: 16 << 10}
	total := 0 // with one limiter per shard, more than -workers if there are more shards
	for _, l := range svc.Shards().Limiters() {
		total += l.Snapshot().Workers
	}
	queue := fmt.Sprint(cfg.MaxQueue)
	if !cfg.Bounded() {
		queue = "unbounded"
	}
	fmt.Printf("shop API on http://%s: strategy %s, %d workers, queue %s, cost unit %v, %d shard(s); GET /metrics, /stats, /ready\n",
		ln.Addr(), strategy, total, queue, unit, shards)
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
	fmt.Println("drained, bye")
	return nil
}
