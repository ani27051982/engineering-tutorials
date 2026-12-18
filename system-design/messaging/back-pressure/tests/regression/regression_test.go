//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations), the named bug regressions and the
// consistency anomaly tests of the back-pressure lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"sync"
	"testing"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
	"tutorials/system-design/messaging/back-pressure/internal/scenarios"
	"tutorials/system-design/messaging/back-pressure/internal/sim"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: memory was refilled from disk only once it was empty, and a new
// message went to memory whenever memory had room, so after one Poll it
// overtook the older messages still on disk.
func TestRegression_SpillQueueDoesNotLetNewMessagesOvertakeSpilledOnes(t *testing.T) {
	q := bp.NewSpillQueue(2, 10, bp.NewMemStore())
	for id := uint64(1); id <= 4; id++ { // 1, 2 in memory; 3, 4 on disk
		q.Offer(bp.Message{ID: id})
	}
	if m, _ := q.Poll(); m.ID != 1 {
		t.Fatal(m.ID)
	}
	q.Offer(bp.Message{ID: 5})
	var got []uint64
	for {
		m, ok := q.Poll()
		if !ok {
			break
		}
		got = append(got, m.ID)
	}
	if !reflect.DeepEqual(got, []uint64{2, 3, 4, 5}) {
		t.Fatalf("order %v", got)
	}
}

// Bug: when a full stage freed a slot, the simulation resumed the held
// workers by index, not in the order they blocked, and reordered messages
// of the same partition under the block policy.
func TestRegression_BlockedWorkersResumeInFIFOOrder(t *testing.T) {
	r := sim.Run(sim.Overload("block", sim.Block))
	if r.Reordered != 0 || r.Lost != 0 {
		t.Fatalf("block reordered %d and lost %d", r.Reordered, r.Lost)
	}
}

// Bug: the enrich workers offered to the sink queue whenever they finished,
// and a full Block queue answers Full, so messages were silently dropped
// between stages. Credits (request(n)) make that impossible.
func TestRegression_CreditsNeverLetEnrichOverflowTheSinkQueue(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 1, Base: time.Millisecond})
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.Block, EntryCapacity: 50, StageCapacity: 2, EnrichWorkers: 4,
		Limit: &bp.StaticLimit{N: 1}, Sink: sink})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	for i := 0; i < 200; i++ {
		if r := p.Submit(context.Background(), bp.Message{ID: uint64(i)}, 5*time.Second); r != bp.Accepted {
			t.Fatal(r)
		}
		if s := p.Snapshot(); s.SinkQueueDepth > s.StageCapacity {
			t.Fatalf("sink queue %d over its capacity", s.SinkQueueDepth)
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	if s := p.Snapshot(); s.Delivered != 200 || s.Sink.Writes != 200 {
		t.Fatalf("delivered %d of 200", s.Delivered)
	}
}

// Bug: Retry-After was the wait truncated to whole seconds, so a wait of
// 300 ms became "Retry-After: 0" and every client retried at once.
func TestRegression_RetryAfterIsNeverZero(t *testing.T) {
	for _, d := range []time.Duration{0, time.Nanosecond, 300 * time.Millisecond, 999 * time.Millisecond} {
		if got := bp.RetryAfterSeconds(d); got != 1 {
			t.Fatalf("%v -> %d", d, got)
		}
	}
}

// Bug: Vegas grew its limit on samples taken while the writer had only a
// few writes in flight (no queue because there was no load), and reached
// its maximum during a quiet period, so the next burst overloaded the sink.
func TestRegression_VegasIgnoresAppLimitedSamples(t *testing.T) {
	v := bp.NewVegasLimit(20, 200)
	for i := 0; i < 100; i++ {
		v.Update(bp.RTTSample{RTT: 20 * time.Millisecond, Inflight: 2})
	}
	if v.Current() != 20 {
		t.Fatalf("limit %d after 100 app-limited samples", v.Current())
	}
}

// Bug: a tenant whose queue ran empty kept its deficit, came back later
// with credit saved up and got a burst ahead of everyone else.
func TestRegression_IdleTenantKeepsNoDeficit(t *testing.T) {
	f := bp.NewFairQueue[int](100, map[string]float64{"a": 3})
	f.Offer("a", 1)
	f.Poll() // a served once with deficit 3: 2 left, then emptied
	for i := 0; i < 4; i++ {
		f.Offer("a", i)
		f.Offer("b", i)
	}
	var order []string
	for i := 0; i < 4; i++ {
		_, t, _ := f.Poll()
		order = append(order, t)
	}
	// a starts a fresh round (3), then b: no leftover credit from before.
	if !reflect.DeepEqual(order, []string{"a", "a", "a", "b"}) {
		t.Fatalf("order %v", order)
	}
}

// Bug: messages evicted by drop-oldest had been counted as accepted but
// were never delivered, so Drain waited for them forever.
func TestRegression_DropOldestEvictionsDoNotHangDrain(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 2, Base: 100 * time.Microsecond})
	sink.Pause()
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.DropOldest, EntryCapacity: 3, StageCapacity: 2,
		Limit: &bp.StaticLimit{N: 1}, Sink: sink})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	for i := 0; i < 40; i++ {
		p.Submit(context.Background(), bp.Message{ID: uint64(i)}, 0)
	}
	sink.Resume()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	s := p.Snapshot()
	if s.Evicted == 0 || s.Delivered+s.Evicted != s.Accepted {
		t.Fatalf("accepted %d delivered %d evicted %d", s.Accepted, s.Delivered, s.Evicted)
	}
}

// Bug: the writer took a limiter slot before it had a message, so an idle
// pipeline showed one write in flight and its memory estimate never
// reached zero.
func TestRegression_IdleWriterHoldsNoSlot(t *testing.T) {
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.Block, Sink: bp.NewSink(bp.SinkConfig{Base: time.Millisecond})})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	p.Submit(context.Background(), bp.Message{ID: 1}, time.Second)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	time.Sleep(5 * time.Millisecond)
	if s := p.Snapshot(); s.Limiter.Inflight != 0 || s.MemoryBytes != 0 {
		t.Fatalf("idle pipeline: in flight %d, memory %d", s.Limiter.Inflight, s.MemoryBytes)
	}
}

// Bug: a waiter tried the limiter, then fetched the wake-up channel; a
// release in between was missed and the waiter slept forever.
func TestRegression_LimiterWakeUpIsNeverMissed(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 1, Base: time.Microsecond})
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.Block, Limit: &bp.StaticLimit{N: 1}, Sink: sink})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for i := 0; i < 250; i++ {
				p.Submit(context.Background(), bp.Message{ID: uint64(g*1000 + i)}, 10*time.Second)
			}
		}(g)
	}
	wg.Wait()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	if s := p.Snapshot(); s.Delivered != 2000 {
		t.Fatalf("delivered %d of 2000", s.Delivered)
	}
}

// Bug: the cooperative sticky assignor rebuilt the assignment from scratch
// when a consumer joined and moved partitions that could have stayed.
func TestRegression_StickyRebalanceMovesOnlyWhatItMust(t *testing.T) {
	two := bp.AssignRange(8, []string{"c1", "c2"})
	three := bp.AssignSticky(two, 8, []string{"c1", "c2", "c3"})
	if bp.Moved(two, three) != 2 {
		t.Fatalf("moved %d, want 2 (only c3's share)", bp.Moved(two, three))
	}
	back := bp.AssignSticky(three, 8, []string{"c1", "c2"})
	if bp.Moved(three, back) != 2 {
		t.Fatalf("moved %d when c3 left, want its 2", bp.Moved(three, back))
	}
}

// Bug: the edge strategy drew its retry jitter from the arrival random
// stream, so turning the edge limit on changed which messages arrived and
// the comparison with the other strategies was not like for like.
func TestRegression_RetryJitterDoesNotChangeTheArrivals(t *testing.T) {
	a := sim.Run(sim.Overload("edge", sim.EdgeLimit))
	b := sim.Run(sim.Overload("block", sim.Block))
	if a.Offered != b.Offered {
		t.Fatalf("edge offered %d, block %d", a.Offered, b.Offered)
	}
}

// Bug: messages being written when the run ended were counted as lost.
func TestRegression_MessagesInServiceAreNotCountedLost(t *testing.T) {
	c := sim.Overload("short", sim.Block)
	c.Horizon = 12 * time.Second // ends in the middle of the burst
	r := sim.Run(c)
	if r.Lost != 0 || r.StillQueued == 0 || r.Delivered+r.StillQueued != r.Offered {
		t.Fatalf("offered %d delivered %d still queued %d lost %d", r.Offered, r.Delivered, r.StillQueued, r.Lost)
	}
}

// Anomaly: each strategy's consistency, shown on the same overload. Only
// the strategies that keep the backlog somewhere (memory, the source, the
// disk) keep every message and its order; dropping loses data; clients
// retrying after 429 deliver out of order because a retried message lands
// behind newer ones; retries into unbounded queues duplicate as well.
func TestAnomaly_ConsistencyOfEachStrategy(t *testing.T) {
	want := map[sim.Strategy][3]bool{ // loses, duplicates, reorders
		sim.Unbounded:        {false, false, false},
		sim.UnboundedRetries: {true, true, true},
		sim.Block:            {false, false, false},
		sim.DropNewest:       {true, false, false},
		sim.DropOldest:       {true, false, false},
		sim.Sample:           {true, false, false},
		sim.Credits:          {false, false, false},
		sim.AIMD:             {false, false, false},
		sim.EdgeLimit:        {true, false, true},
		sim.Spill:            {true, false, false},
	}
	for _, r := range sim.RunAll(sim.StrategyComparison()) {
		got := [3]bool{r.Lost > 0, r.Duplicates > 0, r.Reordered > 0}
		if got != want[r.Strategy] {
			t.Errorf("%s: loses/duplicates/reorders %v, want %v", r.Name, got, want[r.Strategy])
		}
	}
}
