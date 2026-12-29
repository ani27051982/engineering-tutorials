// Command server runs the product API with circuit breakers as a
// long-lived HTTP server, so you can break its dependency with curl and
// watch the breakers open, probe and close in GET /metrics and GET /breakers.
//
//	go run ./cmd/server                    # or: make run (127.0.0.1:18103)
//	go run ./cmd/server -scope host -window time
//	go run ./cmd/server -downstream http://10.0.0.5:8080
//
// With no -downstream it starts the fake downstream (pricing, stock and
// recommendations) in-process on a random loopback port and adds
//
//	POST /admin/downstream?route=price&mode=fail   (mode ok, slow or fail; no route = all)
//
// to switch it between healthy, slow (2 s) and failing (503).
//
// Routes: GET /price/{sku} (cached fallback), GET /stock/{sku} (default
// fallback), GET /recommendations/{user} (cached, then degraded fallback),
// GET /breakers, GET /health, GET /metrics. One JSON log line per product request
// (with its request id) and per breaker transition. Ctrl-C drains in-flight
// requests before exiting.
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
	"net/http/httptest"
	"os"
	"os/signal"
	"syscall"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18103", "listen address")
	downstream := flag.String("downstream", "", "base URL of the dependency; empty starts the fake one in-process")
	scope := flag.String("scope", "endpoint", "breaker per endpoint or per host")
	window := flag.String("window", "count", "sliding window: count (last 50 calls) or time (10 x 1 s)")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *downstream, *scope, *window, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

// newHTTPServer sets a limit for every phase in which a client can keep a
// connection busy: sending the headers, sending the (unused) body, reading
// the answer and doing nothing between two requests. The write limit is far
// above the longest answer (two attempts of 800 ms).
func newHTTPServer(h http.Handler) *http.Server {
	return &http.Server{
		Handler:           h,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       5 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
}

func run(addr, downstream, scope, window string, quiet bool) error {
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))

	var fake *cb.Downstream
	if downstream == "" {
		fake = cb.NewDownstream(2 * time.Second)
		ds := httptest.NewServer(fake.Handler())
		defer ds.Close()
		downstream = ds.URL
	}
	bc := cb.DefaultConfig("")
	if window == "time" {
		bc = cb.DefaultTimeConfig("")
	} else if window != "count" {
		return fmt.Errorf("-window %q: want count or time", window)
	}
	bc.OpenJitter = 0.2
	sc := cb.PerEndpoint
	if scope == "host" {
		sc = cb.PerHost
	} else if scope != "endpoint" {
		return fmt.Errorf("-scope %q: want endpoint or host", scope)
	}
	svc, err := cb.NewService(cb.ServiceConfig{
		DownstreamURL: downstream,
		Scope:         sc,
		Breaker:       bc,
		Retry:         cb.NewRetryPolicy(2, 10*time.Millisecond, 100*time.Millisecond, cb.NewRetryBudget(0.1, 5, 10, nil), uint64(time.Now().UnixNano())),
		Timeout:       800 * time.Millisecond,
		Logger:        logger,
		Seed:          uint64(time.Now().UnixNano()),
	})
	if err != nil {
		return err
	}
	mux := http.NewServeMux()
	mux.Handle("/", svc.Handler())
	if fake != nil {
		mux.HandleFunc("POST /admin/downstream", func(w http.ResponseWriter, r *http.Request) {
			route, mode := r.URL.Query().Get("route"), cb.Mode(r.URL.Query().Get("mode"))
			if err := fake.SetMode(route, mode); err != nil {
				http.Error(w, err.Error(), http.StatusBadRequest)
				return
			}
			logger.Warn("downstream mode changed", "route", route, "mode", string(mode))
			fmt.Fprintf(w, "downstream %s is now %s\n", map[bool]string{true: "(all routes)", false: route}[route == ""], mode)
		})
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := newHTTPServer(mux)
	fmt.Printf("product API on http://%s (breakers per %s, %s window), downstream %s; GET /metrics, GET /breakers\n",
		ln.Addr(), sc, bc.Window, downstream)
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
