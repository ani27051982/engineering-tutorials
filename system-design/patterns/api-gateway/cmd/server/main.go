// Command server runs the API gateway on 127.0.0.1:18107 in front of the
// three fake services (users, orders, catalog), which listen on loopback
// ports chosen by the OS. It writes one JSON log line per request (with the
// request id) and serves GET /health, GET /metrics and the admin API.
//
//	go run ./cmd/server                       # or: make run
//	go run ./cmd/server -addr 127.0.0.1:9000 -quiet
//
// Get a token, call a route, look at the metrics:
//
//	TOKEN=$(curl -s -X POST -H 'X-Admin-Token: dev-admin-token' \
//	  'http://127.0.0.1:18107/admin/tokens?sub=alice' | sed -n 's/.*"token": "\(.*\)".*/\1/p')
//	curl -H "Authorization: Bearer $TOKEN" http://127.0.0.1:18107/api/v1/users/7
//	curl http://127.0.0.1:18107/metrics
//
// Fault injection for the fake services: -slow orders=800ms makes orders
// answer slowly, -fail-every users=3 fails every third users request.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"crypto/rand"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
	"tutorials/system-design/patterns/api-gateway/internal/services"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18107", "listen address")
	quiet := flag.Bool("quiet", false, "no request logs")
	admin := flag.String("admin-token", "dev-admin-token", "token for /admin/* (empty disables the admin API)")
	slow := flag.String("slow", "", "make a service slow, e.g. orders=800ms")
	failEvery := flag.String("fail-every", "", "make a service fail every k-th request, e.g. users=3")
	flag.Parse()

	svc := services.NewSet()
	if err := applyFaults(svc, *slow, *failEvery); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	urls, stop := svc.Servers()
	defer stop()

	var logOut io.Writer = os.Stdout
	if *quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))
	keys := gw.NewKeyRing(nil)
	secret := make([]byte, 32)
	_, _ = rand.Read(secret)
	if err := keys.Rotate("k1", secret, 0); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	syncStore := gw.NewSyncStore() // one instance here; several would share a Redis-like store
	g, err := gw.New(gw.DemoConfig(urls["users"], urls["orders"], urls["catalog"]), gw.Options{
		Instance:    "gw-1",
		Keys:        keys,
		Limiter:     gw.NewSyncedLimiter("gw-1", gw.Limits{Rate: 50, Burst: 100}, syncStore, time.Second),
		Cache:       gw.NewResponseCache(10_000, 256<<10, nil),
		RetryBudget: gw.NewRetryBudget(0.2, 100),
		Logger:      logger,
		AdminToken:  *admin,
	})
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	srv := &http.Server{Addr: *addr, Handler: g.Handler(), ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 120 * time.Second}
	fmt.Printf("API gateway on http://%s (users %s, orders %s, catalog %s)\n", *addr, urls["users"], urls["orders"], urls["catalog"])
	fmt.Println("try: curl http://" + *addr + "/api/v1/catalog/sku-1   and   curl http://" + *addr + "/metrics")

	errc := make(chan error, 1)
	go func() { errc <- srv.ListenAndServe() }()
	sig := make(chan os.Signal, 1)
	signal.Notify(sig, os.Interrupt, syscall.SIGTERM)
	select {
	case err := <-errc:
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	case <-sig:
	}
	// Stop taking new connections and let in-flight requests finish: a
	// rolling restart of gateway instances drops nothing.
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = srv.Shutdown(ctx)
}

func applyFaults(svc *services.Set, slow, failEvery string) error {
	for _, kv := range splitPairs(slow) {
		d, err := time.ParseDuration(kv[1])
		s := svc.All()[kv[0]]
		if err != nil || s == nil {
			return fmt.Errorf("bad -slow %q", slow)
		}
		s.Faults.SetDelay(d)
	}
	for _, kv := range splitPairs(failEvery) {
		k, err := strconv.Atoi(kv[1])
		s := svc.All()[kv[0]]
		if err != nil || s == nil {
			return fmt.Errorf("bad -fail-every %q", failEvery)
		}
		s.Faults.FailEvery(k)
	}
	return nil
}

func splitPairs(s string) [][2]string {
	var out [][2]string
	for _, part := range strings.Split(s, ",") {
		if k, v, ok := strings.Cut(strings.TrimSpace(part), "="); ok {
			out = append(out, [2]string{k, v})
		}
	}
	return out
}
