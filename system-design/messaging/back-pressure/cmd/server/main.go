// Command server runs the ingestion API in front of the back-pressured
// pipeline (ingest -> enrich -> slow sink) as a long-lived HTTP server, so
// you can overload it with curl and watch the queues, the credits and the
// concurrency limit in GET /metrics.
//
//	go run ./cmd/server                          # or: make run (127.0.0.1:18130)
//	go run ./cmd/server -policy drop-oldest -limit static -limit-n 20
//	go run ./cmd/server -policy spill -edge-rate 0
//
// Routes: POST /events (one event or an array; header X-Tenant),
// GET /stats, GET /metrics, GET /health, and
//
//	POST /admin/sink?slots=5&latency_ms=50&pause=true|false
//
// to slow the fake sink down. One JSON log line per request (with its
// request id). Ctrl-C stops taking events, drains the pipeline (up to
// 10 s) and exits.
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

	bp "tutorials/system-design/messaging/back-pressure"
)

type options struct {
	addr, policy, limit, spillDir string
	limitN, sinkSlots, entry      int
	stage, spillCap               int
	sinkLatency, submitWait       time.Duration
	contention, edgeRate, edgeBur float64
	quiet                         bool
}

func main() {
	var o options
	flag.StringVar(&o.addr, "addr", "127.0.0.1:18130", "listen address")
	flag.StringVar(&o.policy, "policy", "block", "entry queue policy: block, drop-newest, drop-oldest, sample, spill or unbounded")
	flag.StringVar(&o.limit, "limit", "vegas", "writer concurrency limit: vegas, gradient or static")
	flag.IntVar(&o.limitN, "limit-n", 20, "initial (or static) concurrency limit")
	flag.IntVar(&o.sinkSlots, "sink-slots", 20, "writes the fake sink can do at once")
	flag.DurationVar(&o.sinkLatency, "sink-latency", 20*time.Millisecond, "time of one write with no queue")
	flag.Float64Var(&o.contention, "contention", 0.5, "extra write time per queued write: latency x contention x waiting / slots")
	flag.IntVar(&o.entry, "entry", 1000, "entry queue capacity (in memory)")
	flag.IntVar(&o.stage, "stage", 128, "enrich and sink queue capacity")
	flag.IntVar(&o.spillCap, "spill-cap", 10000, "messages the spill file may hold (policy spill)")
	flag.StringVar(&o.spillDir, "spill-dir", "", "directory for the spill file (default: a temporary directory)")
	flag.DurationVar(&o.submitWait, "submit-wait", 200*time.Millisecond, "how long a blocked request waits for room before 503")
	flag.Float64Var(&o.edgeRate, "edge-rate", 1000, "events per second per tenant at the edge; 0 turns the limit off")
	flag.Float64Var(&o.edgeBur, "edge-burst", 500, "largest burst per tenant at the edge")
	flag.BoolVar(&o.quiet, "quiet", false, "do not log every request")
	flag.Parse()
	if err := run(o); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(o options) error {
	logOut := io.Writer(os.Stdout)
	if o.quiet {
		logOut = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(logOut, nil))

	pc := bp.PipelineConfig{
		EntryCapacity: o.entry,
		StageCapacity: o.stage,
		Sink:          bp.NewSink(bp.SinkConfig{Slots: o.sinkSlots, Base: o.sinkLatency, Contention: o.contention}),
	}
	if o.policy == "spill" {
		pc.Spill, pc.SpillCapacity = true, o.spillCap
		dir := o.spillDir
		if dir == "" {
			tmp, err := os.MkdirTemp("", "back-pressure-spill-")
			if err != nil {
				return err
			}
			defer os.RemoveAll(tmp)
			dir = tmp
		}
		pc.SpillDir = dir
	} else {
		pol, err := bp.ParsePolicy(o.policy)
		if err != nil {
			return err
		}
		pc.EntryPolicy = pol
	}
	limit, err := bp.NewLimit(o.limit, o.limitN, 200)
	if err != nil {
		return err
	}
	if o.limit != "static" {
		// One limit update per 20 writes (see WindowedLimit).
		limit = bp.NewWindowedLimit(limit, 20)
	}
	pc.Limit = limit
	svc, err := bp.NewService(bp.ServiceConfig{Pipeline: pc, EdgeRate: o.edgeRate, EdgeBurst: o.edgeBur,
		SubmitWait: o.submitWait, Logger: logger})
	if err != nil {
		return err
	}
	svc.Start()
	defer svc.Stop()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", o.addr)
	if err != nil {
		return err
	}
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second}
	edge := "off"
	if o.edgeRate > 0 {
		edge = fmt.Sprintf("%.0f/s per tenant, burst %.0f", o.edgeRate, o.edgeBur)
	}
	fmt.Printf("ingestion API on http://%s (entry policy %s, %s limit, sink %d slots x %s, edge limit %s); POST /events, GET /metrics\n",
		ln.Addr(), o.policy, o.limit, o.sinkSlots, o.sinkLatency, edge)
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
	if err := svc.Drain(shutdownCtx); err != nil {
		fmt.Println("stopping with messages still queued:", err)
		return nil
	}
	fmt.Println("drained, bye")
	return nil
}
