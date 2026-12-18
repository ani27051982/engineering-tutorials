// Command server runs the food-delivery platform API as a long-lived HTTP
// server on a real clock: three sample cities (Bengaluru, Mumbai, Delhi),
// 300 restaurants and 400 riders each, payments on an in-memory gateway, a
// background ticker for payments, timeouts, dispatch and the outbox.
//
//	go run ./cmd/server                       # or: make run (127.0.0.1:18142)
//	go run ./cmd/server -window 10s -quiet
//	go run ./cmd/server -start-at now        # wall clock (restaurants may be closed)
//
// Routes: see the README (API section). One JSON log line per request with
// its request id. Ctrl-C drains in-flight requests before exiting.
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

	fd "tutorials/system-design/full-systems/food-delivery"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18142", "listen address")
	window := flag.Duration("window", 10*time.Second, "dispatch batch window")
	tick := flag.Duration("tick", 500*time.Millisecond, "how often timers, dispatch and the outbox run")
	quiet := flag.Bool("quiet", false, "do not log every request")
	startAt := flag.String("start-at", "19:30", `local time (IST) the server clock starts at, or "now" for the wall clock`)
	flag.Parse()
	var clock fd.Clock = fd.RealClock()
	if *startAt != "now" {
		var hh, mm int
		if _, err := fmt.Sscanf(*startAt, "%d:%d", &hh, &mm); err != nil {
			fmt.Fprintln(os.Stderr, "server: -start-at wants hh:mm or now")
			os.Exit(2)
		}
		clock = fd.OffsetClock{Offset: fd.OffsetTo(hh, mm)}
	}
	if err := run(*addr, *window, *tick, *quiet, clock); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr string, window, tick time.Duration, quiet bool, clock fd.Clock) error {
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))
	cfg := fd.DefaultEngineConfig()
	cfg.Dispatch.Window, cfg.Dispatch.WindowSec = window, window.Seconds()
	p := fd.NewPlatform(fd.PlatformConfig{Engine: cfg, Cache: fd.DefaultCacheConfig(), Clock: clock, Metrics: fd.NewMetrics(), Logger: logger})
	for _, c := range fd.DefaultCities() {
		p.LaunchCity(c)
	}
	svc := fd.NewService(fd.ServiceConfig{Platform: p, Clock: clock, Logger: logger})
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second}
	fmt.Printf("food-delivery API on http://%s: cities %v, clock %s IST, dispatch window %v; GET /health, /metrics\n",
		ln.Addr(), p.Codes(), clock.Now().In(fd.IST).Format("15:04"), window)
	go svc.Run(ctx, tick)
	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	shut, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := srv.Shutdown(shut); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	fmt.Println("server stopped")
	return nil
}
