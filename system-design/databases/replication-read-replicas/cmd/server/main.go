// Command server runs the replicated key-value service as a long-lived HTTP
// server: one primary and N replicas in one process, connected by a
// simulated network with real-time delays, so commit modes, read routing,
// replication lag and failover can be tried with curl and watched in
// GET /metrics.
//
//	go run ./cmd/server                         # or: make run (127.0.0.1:18116)
//	go run ./cmd/server -mode quorum -replicas 5
//	go run ./cmd/server -lease 500ms -lag-threshold 100ms -wal-retain 1000000
//
// Routes: PUT/GET /kv/{key} (mode=async|semisync|quorum on PUT,
// consistency=strong|session|any on GET, X-Session-LSN both ways),
// GET /replicas, GET /metrics, GET /health, and POST /admin/crash|restart|
// partition|promote?node=N, /admin/heal, /admin/delay?node=N&apply_delay_ms=.
// One JSON log line per request. Ctrl-C drains in-flight requests.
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

	repl "tutorials/system-design/databases/replication-read-replicas"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18116", "listen address")
	replicas := flag.Int("replicas", 3, "number of replicas (spread over three zones)")
	mode := flag.String("mode", "async", "default commit mode: async, semisync or quorum")
	lease := flag.Duration("lease", 2*time.Second, "leadership lease TTL (failover detection time)")
	lag := flag.Duration("lag-threshold", time.Second, "consistency=any and session skip replicas lagging more")
	retain := flag.Uint64("wal-retain", repl.DefaultWALRetain, "bytes of WAL each node keeps for replicas that return")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()

	m, err := repl.ParseMode(*mode)
	if err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(2)
	}
	if *replicas < 1 {
		fmt.Fprintln(os.Stderr, "server: -replicas must be at least 1")
		os.Exit(2)
	}
	logOut := io.Writer(os.Stdout)
	if *quiet {
		logOut = io.Discard
	}
	svc := repl.NewService(repl.ServiceConfig{Replicas: *replicas, Mode: m, LeaseTTL: *lease, LagThreshold: *lag, WALRetain: *retain,
		Logger: slog.New(slog.NewJSONHandler(logOut, nil)), Seed: uint64(time.Now().UnixNano())})
	defer svc.Close()
	if err := serve(*addr, svc, *replicas, m); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

// newHTTPServer sets the limits a public server needs: a client that sends
// half a request may not hold a connection for ever, and a URL (so a key)
// has a size limit.
func newHTTPServer(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second,
		IdleTimeout: 90 * time.Second, MaxHeaderBytes: 16 << 10}
}

func serve(addr string, svc *repl.Service, replicas int, m repl.Mode) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := newHTTPServer(svc.Handler())
	fmt.Printf("replicated KV on http://%s (1 primary + %d replicas, %v commits); PUT/GET /kv/{key}, GET /replicas, GET /metrics\n",
		ln.Addr(), replicas, m)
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
