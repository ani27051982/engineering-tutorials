// Command server runs the cross-region cache as a long-lived HTTP server:
// three regions in one process, us-east being the main one, with their
// distances and the replication lag simulated by waiting.
//
//	go run ./cmd/server                    # or: make run (127.0.0.1:18152, lag 2 s)
//	go run ./cmd/server -lag 10s -mode none
//	go run ./cmd/server -stale-limit 15s
//
// Routes are listed in ../../service.go. One JSON log line per item
// request. Ctrl-C drains in-flight requests before exiting.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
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

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

// exit is os.Exit, replaced by a test that checks the failure path.
var exit = os.Exit

func main() {
	addr := flag.String("addr", "127.0.0.1:18152", "listen address")
	lag := flag.Duration("lag", 2*time.Second, "replication lag of eu-west and ap-south")
	mode := flag.String("mode", cr.ModeBoth, "protection of requests that name none: none, marker, token, both or main")
	dbLatency := flag.Duration("db-latency", 5*time.Millisecond, "one database read")
	adminToken := flag.String("admin-token", os.Getenv("ADMIN_TOKEN"), "when set, /admin routes need it as a bearer token")
	staleLimit := flag.Duration("stale-limit", 0, "a region further behind than this stops answering from its local copies; keep it above -lag (0: no limit)")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()

	logOut := io.Writer(os.Stdout)
	if *quiet {
		logOut = io.Discard
	}
	regions := cr.DefaultRegions(*lag)
	for i := range regions {
		regions[i].StaleLimit = *staleLimit
	}
	svc, err := cr.NewService(cr.ServiceConfig{Regions: regions, Mode: *mode, DBLatency: *dbLatency,
		AdminToken: *adminToken, Logger: slog.New(slog.NewJSONHandler(logOut, nil))})
	if err == nil {
		err = serve(*addr, svc, *lag, *mode)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		exit(1)
	}
}

// readTimeout is how long a whole request may take to arrive; a test
// shortens it. Without it, clients that send half a body would hold
// connections and goroutines for ever.
var readTimeout = 10 * time.Second

// shutdownGrace is how long a stop waits for requests in flight. It is
// longer than readTimeout, so that a client that never sends the rest of its
// request has been cut off by then and cannot make the stop fail.
const shutdownGrace = 15 * time.Second

func serve(addr string, svc *cr.Service, lag time.Duration, mode string) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	svc.Start(5 * time.Millisecond)
	defer svc.Close()
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: readTimeout,
		WriteTimeout: 30 * time.Second, IdleTimeout: 2 * time.Minute}
	fmt.Printf("cross-region-cache service on http://%s (main region us-east; eu-west 80 ms and ap-south 190 ms away, lag %v, mode %s)\n",
		ln.Addr(), lag, mode)
	drained := make(chan error, 1)
	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), shutdownGrace)
		defer cancel()
		drained <- srv.Shutdown(shutdownCtx)
	}()
	_ = srv.Serve(ln) // returns as soon as Shutdown starts
	stop()            // also ends the wait above if the listener itself failed
	err = <-drained
	fmt.Println("drained, bye")
	return err
}
