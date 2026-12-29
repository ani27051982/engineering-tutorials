// Command server runs the load balancer as a long-lived HTTP server, so you
// can poke it with curl and watch GET /metrics change.
//
//	go run ./cmd/server                       # or: make serve (127.0.0.1:18001)
//	go run ./cmd/server -addr 127.0.0.1:18001 -backends a=http://10.0.0.1:8080,b=http://10.0.0.2:8080
//
// With no -backends it starts four demo backends on random loopback ports:
// fast-1 and fast-2 (about 5 ms), slow (about 150 ms) and flaky (answers
// 503 for 10 s out of every 30 s). Every backend serves GET /healthz.
//
// The proxy uses power of two choices, Envoy-style outlier detection,
// active health checks every 2 s with 20% jitter, retries (3 attempts,
// 300 ms per try, 20% retry budget) and writes one JSON log line per
// request with its request id. GET /metrics is answered by the proxy
// itself; every other path is load-balanced. Ctrl-C drains in-flight
// requests before exiting.
//
// Its backends are fixed at the start, so the parts that need a changing or
// a special pool are not used here: Pool (slow start, draining of backends,
// versioned updates), weights, zones and bounded load. The tests and
// scenarios show those.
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
	"math/rand/v2"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	lb "tutorials/system-design/load-balancing"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18001", "listen address")
	list := flag.String("backends", "", "comma-separated name=url backends; empty starts four demo backends")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *list, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr, list string, quiet bool) error {
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))

	var backends []*lb.Backend
	if list == "" {
		demo, stop, err := startDemoBackends()
		if err != nil {
			return err
		}
		defer stop()
		backends = demo
	} else {
		for _, item := range strings.Split(list, ",") {
			name, u, ok := strings.Cut(strings.TrimSpace(item), "=")
			if !ok {
				return fmt.Errorf("backend %q: want name=url", item)
			}
			b, err := lb.NewHTTPBackend(name, 1, u)
			if err != nil {
				return err
			}
			backends = append(backends, b)
		}
	}

	probeClient := &http.Client{Timeout: time.Second}
	active := lb.NewActiveHealth(lb.ActiveHealthConfig{Interval: 2 * time.Second, Jitter: 0.2, Timeout: 500 * time.Millisecond},
		lb.HTTPProbe(probeClient, "/healthz"), nil, rand.New(rand.NewPCG(uint64(time.Now().UnixNano()), 1)), backends...)
	oc := lb.DefaultOutlierConfig()
	oc.MaxEjectionPercent = 50
	oc.FailurePercentageThreshold = 50
	oc.FailurePercentageMinimumHosts = 2
	oc.FailurePercentageRequestVolume = 20
	proxy, err := lb.NewProxy(lb.ProxyConfig{
		Strategy: lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(uint64(time.Now().UnixNano()), 2)), backends...),
		Backends: backends,
		Outlier:  lb.NewOutlierDetector(oc, nil, backends...),
		Active:   active,
		Retry: &lb.RetryPolicy{MaxAttempts: 3, PerTryTimeout: 300 * time.Millisecond,
			Budget: lb.NewRetryBudget(0.2, 5, 20, nil), BackoffBase: 5 * time.Millisecond, BackoffMax: 50 * time.Millisecond},
		Metrics: lb.NewProxyMetrics(),
		Logger:  logger,
		// Idle connections to a backend are closed before the backend closes
		// them (serverFor), so a request never meets one that just went away.
		Transport: &http.Transport{MaxIdleConnsPerHost: 64, ResponseHeaderTimeout: 5 * time.Second, IdleConnTimeout: 60 * time.Second},
	})
	if err != nil {
		return err
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go active.Run(ctx, 100*time.Millisecond, func(t lb.Transition) {
		logger.Warn("health", "backend", t.Backend.Name, "healthy", t.Healthy)
	})

	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := serverFor(proxy.Handler())
	names := make([]string, len(backends))
	for i, b := range backends {
		names[i] = b.Name + "=" + b.URL.String()
	}
	fmt.Printf("load balancer on http://%s (GET /metrics for Prometheus), backends: %s\n", ln.Addr(), strings.Join(names, ", "))

	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	// Connection draining for the proxy itself: stop accepting, let
	// in-flight requests finish (up to 10 s), then exit.
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	fmt.Println("drained, bye")
	return nil
}

// serverFor returns a server that slow or silent clients cannot fill up: the
// headers must arrive within 5 s, and a connection without a request is
// closed after 75 s. The time for a request body is the proxy's BodyTimeout.
// There is no ReadTimeout or WriteTimeout, which would cut long uploads and
// downloads however well they are going.
func serverFor(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 75 * time.Second}
}

// startDemoBackends starts four backends on random loopback ports.
func startDemoBackends() ([]*lb.Backend, func(), error) {
	start := time.Now()
	specs := []struct {
		name  string
		delay time.Duration
		flaky bool
	}{{"fast-1", 5 * time.Millisecond, false}, {"fast-2", 5 * time.Millisecond, false}, {"slow", 150 * time.Millisecond, false}, {"flaky", 5 * time.Millisecond, true}}
	var servers []*http.Server
	var out []*lb.Backend
	for _, s := range specs {
		s := s
		broken := func() bool { return s.flaky && time.Since(start)%(30*time.Second) >= 20*time.Second }
		mux := http.NewServeMux()
		mux.HandleFunc("/healthz", func(w http.ResponseWriter, _ *http.Request) {
			if broken() {
				http.Error(w, "unhealthy", http.StatusServiceUnavailable)
				return
			}
			_, _ = io.WriteString(w, "ok")
		})
		mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
			if broken() {
				http.Error(w, s.name+" is failing", http.StatusServiceUnavailable)
				return
			}
			time.Sleep(s.delay)
			fmt.Fprintf(w, "hello from %s (request id %s)\n", s.name, r.Header.Get("X-Request-Id"))
		})
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			return nil, nil, err
		}
		srv := serverFor(mux)
		go func() { _ = srv.Serve(ln) }()
		servers = append(servers, srv)
		b, err := lb.NewHTTPBackend(s.name, 1, "http://"+ln.Addr().String())
		if err != nil {
			return nil, nil, err
		}
		out = append(out, b)
	}
	stop := func() {
		for _, s := range servers {
			_ = s.Close()
		}
	}
	return out, stop, nil
}
