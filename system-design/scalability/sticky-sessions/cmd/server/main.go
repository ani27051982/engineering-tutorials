// Command server runs the sticky proxy in front of in-process backends, so
// you can watch affinity, failover, draining and rebalancing with curl.
//
//	go run ./cmd/server                          # or: make run (127.0.0.1:18133)
//	go run ./cmd/server -method consistent-hash  # round-robin, source-ip, cookie, session-hash, consistent-hash, bounded
//	go run ./cmd/server -backends 6 -replication async
//
// The backends listen on random loopback ports. Besides the proxy's own
// routes (GET /metrics, GET /health, GET /admin/nodes, POST /admin/drain,
// GET /admin/connections, POST /push/{user}) the demo server adds
//
//	POST /admin/kill?node=b2      stop a backend abruptly (its memory is lost)
//	POST /admin/restart?node=b2   start it again, empty
//	POST /admin/add               add a backend (rebalancing)
//
// Health checks and drains run every second. One JSON log line per request
// (request id, backend, owner, routing reason, status, duration; the session
// id is logged only as a hash). Ctrl-C drains in-flight requests and exits.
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

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18133", "listen address of the proxy")
	method := flag.String("method", "cookie", "affinity method: round-robin, source-ip, cookie, session-hash, consistent-hash, bounded")
	bound := flag.Float64("bound", 1.25, "load bound c for -method bounded")
	backends := flag.Int("backends", 4, "backends to start")
	replication := flag.String("replication", "sync", "session replication to the secondary: none, async or sync")
	noMigrate := flag.Bool("no-migrate", false, "do not pull a moved session from its previous owner")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *method, *bound, *backends, sticky.Replication(*replication), !*noMigrate, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr, method string, bound float64, n int, repl sticky.Replication, migrate, quiet bool) error {
	switch repl {
	case sticky.ReplicateNone, sticky.ReplicateAsync, sticky.ReplicateSync:
	default:
		return fmt.Errorf("-replication %q: want none, async or sync", repl)
	}
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	secret := os.Getenv("STICKY_COOKIE_SECRET")
	if secret == "" {
		secret = "demo key: set STICKY_COOKIE_SECRET in production"
		fmt.Fprintln(os.Stderr, "warning: STICKY_COOKIE_SECRET is not set; cookies are signed with the demo key, which is public")
	}
	c, err := sticky.StartCluster(sticky.ClusterConfig{Backends: n, Method: method, Bound: bound, Secret: []byte(secret),
		Replication: repl, Migrate: migrate, IdleTimeout: 30 * time.Second, TrustForwardedFor: true,
		Logger: slog.New(slog.NewJSONHandler(logOut, nil))})
	if err != nil {
		return err
	}
	defer c.Close()

	mux := http.NewServeMux()
	mux.Handle("/", c.Proxy.Handler())
	mux.HandleFunc("POST /admin/kill", func(w http.ResponseWriter, r *http.Request) {
		if err := c.Kill(r.URL.Query().Get("node")); err != nil {
			http.Error(w, err.Error(), http.StatusNotFound)
			return
		}
		fmt.Fprintf(w, "killed %s\n", r.URL.Query().Get("node"))
	})
	mux.HandleFunc("POST /admin/restart", func(w http.ResponseWriter, r *http.Request) {
		if err := c.Restart(r.URL.Query().Get("node")); err != nil {
			http.Error(w, err.Error(), http.StatusConflict)
			return
		}
		fmt.Fprintf(w, "restarted %s (empty); the next health check brings it back\n", r.URL.Query().Get("node"))
	})
	mux.HandleFunc("POST /admin/add", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "added %s\n", c.AddBackend())
	})

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		t := time.NewTicker(time.Second)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				c.Proxy.CheckHealth(ctx)
			}
		}
	}()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 2 * time.Minute}
	fmt.Printf("sticky proxy on http://%s (method %s, %d backends, %s replication, migration %v); GET /admin/nodes, GET /metrics\n",
		ln.Addr(), method, n, repl, migrate)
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
