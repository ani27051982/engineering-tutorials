// Command server runs one API gateway node with hierarchical rate limits on
// 127.0.0.1:18002 (the port assigned to this lesson) until stopped.
//
//	go run ./cmd/server -fault-injection                      # or: make serve
//	go run ./cmd/server -fault-injection -fail-mode closed    # reject when the store is down
//
// Routes: GET /api/<endpoint> (headers X-Tenant, X-User, X-Request-Id),
// GET /metrics (Prometheus text), GET /health, and, only with
// -fault-injection, POST /admin/store?down=true|false to take the in-process
// store down and watch the fail mode and the circuit breaker at work. That
// route has no login, so anyone who can call the API could turn the limits
// off with it: it is for demos.
//
// With -smoke it starts, checks /health, one API call and /metrics on its
// own address, prints OK and exits (make run-all uses this).
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/gateway"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18002", "listen address")
	mode := flag.String("fail-mode", "open", "when the store is down: open, closed or local")
	faults := flag.Bool("fault-injection", false, "demo only: serve POST /admin/store, which takes the store down")
	smoke := flag.Bool("smoke", false, "start, check the routes once, exit")
	flag.Parse()
	if err := run(*addr, *mode, *faults, *smoke); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr, modeName string, faults, smoke bool) error {
	mode, err := gateway.ParseFailMode(modeName)
	if err != nil {
		return err
	}
	logs := io.Writer(os.Stderr)
	if smoke {
		logs = io.Discard
	}
	cfg := gateway.DefaultConfig(ratelimit.SystemClock{}, mode, logs)
	if !faults {
		cfg.Net = distributed.Healthy{}
	}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	srv := gateway.NewServer(gateway.New(cfg))
	go func() { _ = srv.Serve(ln) }()
	base := "http://" + ln.Addr().String()
	if smoke {
		defer srv.Close()
		return check(base)
	}
	fmt.Fprintf(os.Stderr, "rate-limit gateway on %s (fail mode %s); try: curl -i -H 'X-Tenant: acme' -H 'X-User: u1' %s/api/search\n",
		base, mode, base)
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt, syscall.SIGTERM)
	<-stop
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return srv.Shutdown(ctx)
}

// check is the smoke test behind make run-all.
func check(base string) error {
	get := func(path string, header map[string]string) (*http.Response, string, error) {
		req, _ := http.NewRequest(http.MethodGet, base+path, nil)
		for k, v := range header {
			req.Header.Set(k, v)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			return nil, "", err
		}
		defer resp.Body.Close()
		body, err := io.ReadAll(resp.Body)
		return resp, string(body), err
	}
	if resp, _, err := get("/health", nil); err != nil || resp.StatusCode != 200 {
		return fmt.Errorf("/health: %v %v", resp, err)
	}
	resp, _, err := get("/api/search", map[string]string{"X-Tenant": "acme", "X-User": "u1"})
	if err != nil || resp.StatusCode != 200 || resp.Header.Get("RateLimit-Limit") == "" {
		return fmt.Errorf("/api/search: %v %v", resp, err)
	}
	fmt.Printf("GET %s/api/search -> %d RateLimit-Limit=%s RateLimit-Remaining=%s RateLimit-Reset=%s\n", base,
		resp.StatusCode, resp.Header.Get("RateLimit-Limit"), resp.Header.Get("RateLimit-Remaining"), resp.Header.Get("RateLimit-Reset"))
	resp, body, err := get("/metrics", nil)
	if err != nil || resp.StatusCode != 200 || !strings.Contains(body, `ratelimit_requests_total{tenant="acme",decision="allowed"} 1`) {
		return errors.New("/metrics did not count the request")
	}
	fmt.Printf("OK: the server answered %s/metrics\n", base)
	return nil
}
