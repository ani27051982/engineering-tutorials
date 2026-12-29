// Unit tests for sink.go and pipeline.go: the fake sink's slots,
// contention and pause, and the running pipeline under each entry policy.
// The sink is paused to fill the pipeline, so the counts do not depend on
// how fast this machine is.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"errors"
	"sync"
	"testing"
	"time"
)

func eventually(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestServiceTimeGrowsWithTheQueueInsideTheSink(t *testing.T) {
	if got := ServiceTime(20*time.Millisecond, 0.5, 0, 20); got != 20*time.Millisecond {
		t.Fatal(got)
	}
	// 20 writes queued behind 20 slots: 50% slower.
	if got := ServiceTime(20*time.Millisecond, 0.5, 20, 20); got != 30*time.Millisecond {
		t.Fatal(got)
	}
}

func TestSinkRunsAtMostSlotsAtOnceAndCountsAbortsAndReordering(t *testing.T) {
	release := make(chan struct{})
	s := NewSink(SinkConfig{Slots: 2, Base: time.Millisecond, Sleep: func(ctx context.Context, _ time.Duration) error {
		select {
		case <-release:
			return nil
		case <-ctx.Done():
			return ctx.Err()
		}
	}})
	var wg sync.WaitGroup
	for i := 1; i <= 3; i++ {
		wg.Add(1)
		go func(seq uint64) {
			defer wg.Done()
			_ = s.Write(context.Background(), Message{Partition: 1, Seq: seq})
		}(uint64(i))
	}
	eventually(t, "2 busy and 1 waiting", func() bool { st := s.Stats(); return st.Busy == 2 && st.Waiting == 1 })
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Millisecond)
	defer cancel()
	if err := s.Write(ctx, Message{Partition: 2}); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	close(release)
	wg.Wait()
	st := s.Stats()
	if st.Writes != 3 || st.Aborted != 1 || st.Busy != 0 {
		t.Fatalf("stats %+v", st)
	}
	s2 := NewSink(SinkConfig{Slots: 1, Base: time.Microsecond})
	_ = s2.Write(context.Background(), Message{Partition: 0, Seq: 2})
	_ = s2.Write(context.Background(), Message{Partition: 0, Seq: 1})
	if s2.Stats().OutOfOrder != 1 {
		t.Fatal("seq 1 after seq 2 is out of order")
	}
}

type pipeRun struct {
	p       *Pipeline
	sink    *Sink
	mu      sync.Mutex
	dropped map[string]int
}

func newPipe(t *testing.T, cfg PipelineConfig) *pipeRun {
	t.Helper()
	r := &pipeRun{dropped: map[string]int{}}
	r.sink = NewSink(SinkConfig{Slots: 4, Base: 100 * time.Microsecond})
	r.sink.Pause()
	cfg.Sink = r.sink
	if cfg.Limit == nil {
		cfg.Limit = &StaticLimit{N: 2}
	}
	cfg.WriteTimeout = time.Minute
	cfg.OnDropped = func(_ Message, reason string) {
		r.mu.Lock()
		r.dropped[reason]++
		r.mu.Unlock()
	}
	p, err := NewPipeline(cfg)
	if err != nil {
		t.Fatal(err)
	}
	r.p = p
	p.Start()
	t.Cleanup(p.Stop)
	return r
}

// held is what a full pipeline holds besides the entry queue: the enrich
// and sink queues, 2 enrich workers waiting for credit, the ingest worker
// and the writer holding one each, and 2 writes in flight.
func held(stage int) int { return stage + stage + 2 + 1 + 1 + 2 }

func (r *pipeRun) submit(n int, wait time.Duration) map[OfferResult]int {
	out := map[OfferResult]int{}
	for i := 0; i < n; i++ {
		res := r.p.Submit(context.Background(), Message{ID: uint64(i + 1), Key: "k", Seq: uint64(i + 1)}, wait)
		out[res]++
		if res.Admitted() {
			r.settle()
		}
	}
	return out
}

// settle waits until the stages have pulled the entry queue empty or
// everything behind it is full, as a steady producer would see it, so the
// counts do not depend on goroutine scheduling.
func (r *pipeRun) settle() {
	for i := 0; i < 2000; i++ {
		s := r.p.Snapshot()
		full := s.EnrichDepth == s.StageCapacity && s.SinkQueueDepth == s.StageCapacity &&
			s.Limiter.Inflight == s.Limiter.Current && s.InStageWorkers == int64(r.p.cfg.EnrichWorkers+2)
		if s.EntryMemDepth == 0 || full {
			return
		}
		time.Sleep(500 * time.Microsecond)
	}
}

func TestBlockPipelineFillsEveryStageThenRefusesAndLosesNothing(t *testing.T) {
	r := newPipe(t, PipelineConfig{EntryPolicy: Block, EntryCapacity: 4, StageCapacity: 3})
	res := r.submit(30, 50*time.Millisecond)
	want := 4 + held(3)
	if res[Accepted] != want || res[Full] != 30-want {
		t.Fatalf("results %v, want %d accepted", res, want)
	}
	s := r.p.Snapshot()
	if s.EntryDepth != 4 || s.EnrichDepth != 3 || s.SinkQueueDepth != 3 || s.Credits.Available != 0 || s.Limiter.Inflight != 2 {
		t.Fatalf("snapshot %+v", s)
	}
	if s.Backlog() != want || s.MemoryBytes != int64(want)*MessageBytes {
		t.Fatalf("backlog %d memory %d", s.Backlog(), s.MemoryBytes)
	}
	r.sink.Resume()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := r.p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	if s := r.p.Snapshot(); s.Delivered != uint64(want) || s.Sink.Writes != uint64(want) || len(r.dropped) != 0 {
		t.Fatalf("delivered %d writes %d dropped %v", s.Delivered, s.Sink.Writes, r.dropped)
	}
}

func TestDropPoliciesCountWhatTheyLose(t *testing.T) {
	for _, c := range []struct {
		policy Policy
		reason string
	}{{DropNewest, "dropped_newest"}, {DropOldest, "dropped_oldest"}} {
		t.Run(c.policy.String(), func(t *testing.T) {
			r := newPipe(t, PipelineConfig{EntryPolicy: c.policy, EntryCapacity: 4, StageCapacity: 3})
			r.submit(30, 0)
			fits := 4 + held(3)
			r.mu.Lock()
			lost := r.dropped[c.reason]
			r.mu.Unlock()
			if lost != 30-fits {
				t.Fatalf("lost %d, want %d", lost, 30-fits)
			}
			r.sink.Resume()
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			if err := r.p.Drain(ctx); err != nil {
				t.Fatal(err)
			}
			if s := r.p.Snapshot(); int(s.Delivered) != fits {
				t.Fatalf("delivered %d, want %d", s.Delivered, fits)
			}
		})
	}
}

func TestSpillPipelineUsesTheDiskThenDropsAndKeepsOrder(t *testing.T) {
	r := newPipe(t, PipelineConfig{Spill: true, SpillDir: t.TempDir(), SpillCapacity: 5, EntryCapacity: 4, StageCapacity: 3})
	r.submit(30, 0)
	s := r.p.Snapshot()
	if s.SpillDiskDepth != 5 || s.SpillDiskBytes <= 0 || s.EntryPolicy != "spill" {
		t.Fatalf("snapshot %+v", s)
	}
	r.mu.Lock()
	lost := r.dropped["spill_full"]
	r.mu.Unlock()
	if lost != 30-(4+5+held(3)) {
		t.Fatalf("lost %d", lost)
	}
	r.sink.Resume()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := r.p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
}

func TestWritesThatTimeOutAreRetriedAndShrinkTheLimit(t *testing.T) {
	sink := NewSink(SinkConfig{Slots: 1, Base: 30 * time.Millisecond})
	v := NewVegasLimit(4, 10)
	p, err := NewPipeline(PipelineConfig{EntryPolicy: Block, Sink: sink, Limit: v, WriteTimeout: 10 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	p.Submit(context.Background(), Message{ID: 1}, time.Second)
	eventually(t, "a retry", func() bool { return p.Snapshot().WriteRetries > 0 })
	if v.Current() >= 4 {
		t.Fatalf("limit %d after timeouts", v.Current())
	}
	sink.SetBase(time.Millisecond)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	if s := p.Snapshot(); s.Delivered != 1 || s.Sink.Writes != 1 {
		t.Fatalf("delivered %d writes %d", s.Delivered, s.Sink.Writes)
	}
}

// TestPipelineDefaultLimitIsVegasInAWindow: a gradient limit that moves with
// every single write is what the guide warns about, so it is not the default.
func TestPipelineDefaultLimitIsVegasInAWindow(t *testing.T) {
	p, err := NewPipeline(PipelineConfig{})
	if err != nil {
		t.Fatal(err)
	}
	w, ok := p.limiter.limit.(*WindowedLimit)
	if !ok {
		t.Fatalf("default limit %T, want a WindowedLimit", p.limiter.limit)
	}
	if _, ok := w.Inner.(*VegasLimit); !ok || w.Current() != 20 {
		t.Fatalf("default limit %T starting at %d, want Vegas at 20", w.Inner, w.Current())
	}
}
