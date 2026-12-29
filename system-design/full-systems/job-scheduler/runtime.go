// The real-time runtime behind the HTTP server: scheduler nodes ticking on
// the wall clock and workers that lease runs, heartbeat, honour timeouts
// and cancellation, apply the effect through the execution record and
// report back. The simulation (internal/sim) drives the same store and
// nodes on a virtual clock instead.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"sync"
	"sync/atomic"
	"time"
)

// quietHandler drops every log record without formatting it.
type quietHandler struct{}

func (quietHandler) Enabled(context.Context, slog.Level) bool  { return false }
func (quietHandler) Handle(context.Context, slog.Record) error { return nil }
func (h quietHandler) WithAttrs([]slog.Attr) slog.Handler      { return h }
func (h quietHandler) WithGroup(string) slog.Handler           { return h }

// QuietLogger is a logger that discards everything (cheaply).
func QuietLogger() *slog.Logger { return slog.New(quietHandler{}) }

// ErrSimulatedFailure is what DefaultExecute returns for a failing attempt.
var ErrSimulatedFailure = errors.New("simulated failure")

// DefaultExecute is the lesson's stand-in for real work: wait for
// Work.Duration (or until the context ends), then fail if the spec says so.
func DefaultExecute(ctx context.Context, l RunLease) error {
	if l.Work.Duration > 0 {
		t := time.NewTimer(l.Work.Duration)
		defer t.Stop()
		select {
		case <-t.C:
		case <-ctx.Done():
			return ctx.Err()
		}
	} else if err := ctx.Err(); err != nil {
		return err
	}
	if l.Work.AlwaysFail || l.Attempt <= l.Work.FailAttempts {
		return fmt.Errorf("%w (attempt %d)", ErrSimulatedFailure, l.Attempt)
	}
	return nil
}

// WorkerConfig configures a worker.
type WorkerConfig struct {
	ID        string
	Store     *Store
	Heartbeat time.Duration // default Visibility / 4
	Poll      time.Duration // idle wait between empty leases, default 5 ms
	Execute   func(ctx context.Context, l RunLease) error
	Logger    *slog.Logger
}

// Worker executes runs.
type Worker struct {
	cfg      WorkerConfig
	executed atomic.Int64
}

// NewWorker creates a worker.
func NewWorker(cfg WorkerConfig) *Worker {
	if cfg.Heartbeat <= 0 {
		cfg.Heartbeat = cfg.Store.cfg.Visibility / 4
	}
	if cfg.Poll <= 0 {
		cfg.Poll = 5 * time.Millisecond
	}
	if cfg.Execute == nil {
		cfg.Execute = DefaultExecute
	}
	if cfg.Logger == nil {
		cfg.Logger = QuietLogger()
	}
	return &Worker{cfg: cfg}
}

// Run leases and executes runs until ctx ends.
func (w *Worker) Run(ctx context.Context) {
	for ctx.Err() == nil {
		l, ok, err := w.cfg.Store.LeaseRun(w.cfg.ID)
		if err != nil || !ok {
			select {
			case <-ctx.Done():
				return
			case <-time.After(w.cfg.Poll):
			}
			continue
		}
		w.execute(ctx, l)
	}
}

func (w *Worker) execute(ctx context.Context, l RunLease) {
	st := w.cfg.Store
	runCtx, cancel := context.WithTimeout(ctx, l.Timeout)
	defer cancel()
	var cancelled, lost atomic.Bool
	hbDone := make(chan struct{})
	var hbWG sync.WaitGroup
	hbWG.Add(1)
	go func() {
		defer hbWG.Done()
		t := time.NewTicker(w.cfg.Heartbeat)
		defer t.Stop()
		for {
			select {
			case <-hbDone:
				return
			case <-t.C:
				c, err := st.Heartbeat(l.RunID, l.Token)
				if c {
					cancelled.Store(true)
					cancel()
				}
				if errors.Is(err, ErrStaleLease) {
					lost.Store(true)
					cancel()
				}
			}
		}
	}()
	start := st.Now()
	err := w.cfg.Execute(runCtx, l)
	close(hbDone)
	hbWG.Wait()
	took := st.Now().Sub(start)
	w.executed.Add(1)
	log := w.cfg.Logger.With("worker", w.cfg.ID, "job_id", l.JobID, "run_id", l.RunID, "attempt", l.Attempt)
	switch {
	case ctx.Err() != nil:
		return // shutting down: the lease expires and the run is redelivered
	case lost.Load():
		log.Warn("lease lost while running; result dropped")
		return
	case cancelled.Load():
		_ = st.Complete(l.RunID, l.Token, OutcomeCancelled, "", took)
	case err == nil:
		applied, aerr := st.ApplyEffect(l.RunID, l.Token, l.IdemKey, l.Attempt)
		if aerr != nil {
			log.Warn("effect not applied; the run is redelivered if it is still due", "error", aerr.Error())
			return
		}
		if l.Attempt <= l.Work.CrashAttempts {
			log.Warn("worker crashed after the effect, before the ack (simulated)", "effect_applied", applied)
			return
		}
		_ = st.Complete(l.RunID, l.Token, OutcomeOK, "", took)
		log.Info("run succeeded", "effect_applied", applied, "lateness_ms", l.Lateness.Milliseconds())
	case errors.Is(runCtx.Err(), context.DeadlineExceeded):
		_ = st.Complete(l.RunID, l.Token, OutcomeTimeout, "timed out after "+l.Timeout.String(), took)
		log.Warn("run timed out")
	default:
		_ = st.Complete(l.RunID, l.Token, OutcomeError, err.Error(), took)
		log.Warn("run failed", "error", err.Error())
	}
}

// ClusterConfig configures the in-process cluster the HTTP server runs.
type ClusterConfig struct {
	Store            *Store
	Nodes            int           // scheduler nodes, default 3
	Workers          int           // workers, default 8
	Tick             time.Duration // scheduler tick, default 25 ms
	LeaseTTL         time.Duration // default 1 s
	MisfireThreshold time.Duration // default 5 s
	SmearWindow      time.Duration
	Execute          func(ctx context.Context, l RunLease) error
	Logger           *slog.Logger
}

// Cluster runs scheduler nodes and workers as goroutines.
type Cluster struct {
	cfg     ClusterConfig
	nodes   []*Node
	workers []*Worker
	cancel  context.CancelFunc
	wg      sync.WaitGroup
}

// NewCluster creates the nodes and workers (not started).
func NewCluster(cfg ClusterConfig) *Cluster {
	if cfg.Nodes <= 0 {
		cfg.Nodes = 3
	}
	if cfg.Workers <= 0 {
		cfg.Workers = 8
	}
	if cfg.Tick <= 0 {
		cfg.Tick = 25 * time.Millisecond
	}
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = time.Second
	}
	if cfg.MisfireThreshold <= 0 {
		cfg.MisfireThreshold = 5 * time.Second
	}
	if cfg.Logger == nil {
		cfg.Logger = QuietLogger()
	}
	c := &Cluster{cfg: cfg}
	for i := 1; i <= cfg.Nodes; i++ {
		c.nodes = append(c.nodes, NewNode(NodeConfig{ID: fmt.Sprintf("sched-%d", i), Store: cfg.Store,
			LeaseTTL: cfg.LeaseTTL, MisfireThreshold: cfg.MisfireThreshold, SmearWindow: cfg.SmearWindow,
			Logger: cfg.Logger}))
	}
	for i := 1; i <= cfg.Workers; i++ {
		c.workers = append(c.workers, NewWorker(WorkerConfig{ID: fmt.Sprintf("worker-%d", i), Store: cfg.Store,
			Execute: cfg.Execute, Logger: cfg.Logger}))
	}
	return c
}

// Start launches every node and worker.
func (c *Cluster) Start(ctx context.Context) {
	ctx, c.cancel = context.WithCancel(ctx)
	for _, n := range c.nodes {
		c.wg.Add(1)
		go func(n *Node) {
			defer c.wg.Done()
			t := time.NewTicker(c.cfg.Tick)
			defer t.Stop()
			for {
				n.Tick()
				select {
				case <-ctx.Done():
					return
				case <-t.C:
				}
			}
		}(n)
	}
	for _, w := range c.workers {
		c.wg.Add(1)
		go func(w *Worker) {
			defer c.wg.Done()
			w.Run(ctx)
		}(w)
	}
}

// Stop stops everything and waits.
func (c *Cluster) Stop() {
	if c.cancel != nil {
		c.cancel()
	}
	c.wg.Wait()
}

// Nodes returns the scheduler nodes.
func (c *Cluster) Nodes() []*Node { return c.nodes }

// Node returns a node by id.
func (c *Cluster) Node(id string) *Node {
	for _, n := range c.nodes {
		if n.ID() == id {
			return n
		}
	}
	return nil
}
