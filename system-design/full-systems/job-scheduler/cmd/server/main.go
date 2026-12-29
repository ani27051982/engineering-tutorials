// Command server runs the job scheduler as a long-lived HTTP service: an
// in-memory database, 3 scheduler nodes and 8 workers in one process, so you
// can create jobs with curl, crash a scheduler node and watch another take
// its partitions over.
//
//	go run ./cmd/server                      # or: make run (127.0.0.1:18149)
//	go run ./cmd/server -nodes 5 -workers 16 -fairness fifo
//
// Routes are listed in service.go and the README ("API design"). One JSON
// log line per request (request_id, route, status, job_id) and per run
// event. Ctrl-C stops it.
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

	js "tutorials/system-design/full-systems/job-scheduler"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18149", "listen address")
	nodes := flag.Int("nodes", 3, "scheduler nodes")
	workers := flag.Int("workers", 8, "workers")
	partitions := flag.Int("partitions", 64, "partitions")
	fairness := flag.String("fairness", js.FairWFQ, "dispatch fairness: wfq or fifo")
	quota := flag.Int("tenant-max-running", 0, "per-tenant cap on running runs (0: none; wfq only)")
	tick := flag.Duration("tick", 25*time.Millisecond, "scheduler tick")
	lease := flag.Duration("lease", time.Second, "partition lease TTL")
	vis := flag.Duration("visibility", time.Second, "run lease (visibility timeout)")
	misfire := flag.Duration("misfire-threshold", 5*time.Second, "a fire later than this is a misfire")
	smear := flag.Duration("smear", 0, "spread catch-up runs over this window (0: all at once)")
	quiet := flag.Bool("quiet", false, "do not log")
	flag.Parse()
	if err := run(*addr, *nodes, *workers, *partitions, *fairness, *quota, *tick, *lease, *vis, *misfire, *smear, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

// newHTTPServer bounds how long one connection can hold a goroutine: a
// request that never ends, an answer nobody reads, an idle keep-alive.
func newHTTPServer(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 30 * time.Second, IdleTimeout: 2 * time.Minute}
}

func run(addr string, nodes, workers, partitions int, fairness string, quota int, tick, lease, vis, misfire, smear time.Duration, quiet bool) error {
	if fairness != js.FairWFQ && fairness != js.FairFIFO {
		return fmt.Errorf("-fairness must be %s or %s, not %q", js.FairWFQ, js.FairFIFO, fairness)
	}
	var logOut io.Writer = os.Stdout
	if quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))
	store := js.NewStore(js.StoreConfig{Partitions: partitions, Fairness: fairness, TenantMaxRunning: quota,
		Visibility: vis, Backoff: js.Backoff{Base: 200 * time.Millisecond, Max: 5 * time.Second, Factor: 2, Jitter: js.JitterFull},
		Seed: uint64(time.Now().UnixNano()), Logger: logger})
	cluster := js.NewCluster(js.ClusterConfig{Store: store, Nodes: nodes, Workers: workers, Tick: tick,
		LeaseTTL: lease, MisfireThreshold: misfire, SmearWindow: smear, Logger: logger})
	svc := js.NewService(js.ServiceConfig{Store: store, Cluster: cluster, Logger: logger})
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	cluster.Start(ctx)
	defer cluster.Stop()
	srv := newHTTPServer(svc.Handler())
	fmt.Printf("job scheduler on http://%s: %d scheduler nodes, %d workers, %d partitions, fairness %s; GET /metrics, /stats\n",
		ln.Addr(), nodes, workers, partitions, fairness)
	errc := make(chan error, 1)
	go func() { errc <- srv.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	fmt.Println("stopped")
	return nil
}
