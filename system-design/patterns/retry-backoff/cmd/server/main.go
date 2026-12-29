// Command server runs the retry lesson's client/server pair in one process
// on 127.0.0.1:18104 (make run):
//
//	GET  /work                  the server: 200, or an injected fault
//	POST /orders                a non-idempotent call; honours Idempotency-Key
//	POST /admin/fault?mode=503&count=2&retry_after=1   inject failures
//	POST /admin/clear           remove the fault
//	GET  /call?policy=full-jitter&attempts=4&path=/work   the retrying client
//	                            calls this same server and reports every attempt
//	GET  /health, GET /metrics  health and Prometheus metrics of both halves
//
// Every request and every attempt writes one JSON log line with its request
// id. Ctrl-C stops it gracefully.
//
//	go run ./cmd/server -addr 127.0.0.1:18104 -capacity 64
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

	retry "tutorials/system-design/patterns/retry-backoff"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18104", "listen address")
	capacity := flag.Int("capacity", 64, "requests handled at once before shedding with 503 (0: no limit)")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *capacity, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr string, capacity int, quiet bool) error {
	out := io.Writer(os.Stdout)
	if quiet {
		out = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(out, nil))
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	reg := retry.NewRegistry()
	budget := retry.NewBudget(0.1, 10, 5) // 10% of calls, plus 5 retries a second so a quiet demo can retry
	front := &retry.Client{
		HTTP:     &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 64}},
		Metrics:  retry.NewClientMetrics(reg, budget),
		Logger:   logger.With("side", "client"),
		IDPrefix: "call",
		Policy: &retry.Policy{MaxAttempts: 4, PerTryTimeout: time.Second, Budget: budget,
			Backoff: retry.FullJitter{Base: 50 * time.Millisecond, Cap: time.Second},
			Rand:    retry.NewLockedRand(retry.NewRand(uint64(time.Now().UnixNano())))},
	}
	srv := retry.NewServer(retry.ServerConfig{Capacity: capacity, Registry: reg, Logger: logger.With("side", "server"),
		Front: front, FrontTarget: "http://" + ln.Addr().String()})
	// The body has its own deadline (retry.ServerConfig.BodyTimeout). The write
	// timeout is above the longest answer: GET /call and a slow fault may take
	// a minute.
	hs := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 5 * time.Second, WriteTimeout: 90 * time.Second,
		IdleTimeout: 2 * time.Minute, MaxHeaderBytes: 16 << 10}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	errc := make(chan error, 1)
	go func() { errc <- hs.Serve(ln) }()
	fmt.Fprintf(os.Stderr, "retry-backoff server on http://%s (try: curl 'http://%s/call?policy=full-jitter')\n", ln.Addr(), ln.Addr())
	select {
	case err := <-errc:
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case <-ctx.Done():
	}
	shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return hs.Shutdown(shutdown)
}
