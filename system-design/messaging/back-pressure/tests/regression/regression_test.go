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
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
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

// swinging is an adaptive limit at its worst: it swings between 1 and 2
// with every sample.
type swinging struct{ n int }

func (l *swinging) Name() string          { return "swinging" }
func (l *swinging) Current() int          { return 1 + l.n%2 }
func (l *swinging) Update(_ bp.RTTSample) { l.n++ }

// Bug: a write that timed out gave its slot back and waited for a new one,
// and the writer put a new message into that slot. While the sink stood
// still, every round of timeouts let more messages into memory.
func TestRegression_TimedOutWritesDoNotLetMoreMessagesIn(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 2, Base: time.Millisecond})
	sink.Pause()
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.DropNewest, EntryCapacity: 4, StageCapacity: 3,
		Limit: &swinging{n: 1}, Sink: sink, WriteTimeout: time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	// Entry 4, enrich and sink queues 3 each, 4 held by the workers, 2 in flight.
	const fits = 4 + 3 + 3 + 4 + 2
	deadline := time.Now().Add(20 * time.Second)
	for i := uint64(1); p.Snapshot().WriteRetries < 500; i++ {
		p.Submit(context.Background(), bp.Message{ID: i}, 0)
		if s := p.Snapshot(); s.Backlog() > fits {
			t.Fatalf("%d messages in a pipeline with room for %d after %d retries", s.Backlog(), fits, s.WriteRetries)
		}
		if time.Now().After(deadline) {
			t.Fatal("fewer than 500 retries in 20 s")
		}
		time.Sleep(50 * time.Microsecond)
	}
}

// Bug: a message whose write had timed out and that waited for a slot under
// a smaller limit was in no queue, not in flight and not in the memory gauge.
func TestRegression_WaitingRetriesCountAsMemory(t *testing.T) {
	sink := bp.NewSink(bp.SinkConfig{Slots: 4, Base: time.Millisecond})
	sink.Pause()
	p, err := bp.NewPipeline(bp.PipelineConfig{EntryPolicy: bp.Block, Limit: bp.NewVegasLimit(4, 10), Sink: sink,
		WriteTimeout: 2 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	for i := uint64(1); i <= 4; i++ {
		p.Submit(context.Background(), bp.Message{ID: i}, time.Second)
	}
	deadline := time.Now().Add(20 * time.Second)
	for {
		s := p.Snapshot()
		if s.Limiter.Current == 1 && s.MemoryBytes == 4*bp.MessageBytes {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("limit %d, %d messages in memory by the gauge; want 1 and 4", s.Limiter.Current, s.MemoryBytes/bp.MessageBytes)
		}
		time.Sleep(time.Millisecond)
	}
}

// Bug: read records were cleared away only when the spill file was empty,
// so a spill that never got quite empty filled the disk in spite of its cap.
func TestRegression_SpillFileStaysBoundedWhenItIsNeverEmpty(t *testing.T) {
	dir := t.TempDir()
	fs, err := bp.NewFileStore(dir, "spill.log")
	if err != nil {
		t.Fatal(err)
	}
	q := bp.NewSpillQueue(2, 20, fs)
	defer q.Close()
	payload := strings.Repeat("x", 1000)
	next := uint64(1)
	for id := uint64(1); id <= 10; id++ {
		q.Offer(bp.Message{ID: id, Payload: payload})
	}
	for id := uint64(11); id <= 10000; id++ {
		q.Offer(bp.Message{ID: id, Payload: payload})
		if m, ok := q.Poll(); !ok || m.ID != next {
			t.Fatalf("got message %d (%v), want %d", m.ID, ok, next)
		}
		next++
	}
	info, err := os.Stat(filepath.Join(dir, "spill.log"))
	if err != nil {
		t.Fatal(err)
	}
	// 10 MB went through; at most twice the unread records plus 1 MiB stay.
	if info.Size() > 3<<19 || info.Size() != q.DiskBytes() {
		t.Fatalf("%d messages wait in a file of %d bytes; DiskBytes says %d", q.Len(), info.Size(), q.DiskBytes())
	}
}

// Bug: a spilled record that could not be read stayed at the head of the
// file, and the pipeline stood still for ever behind it. The length in front
// of a damaged record was believed, too (up to 4 GiB of memory).
func TestRegression_DamagedSpillRecordIsSkippedAndCounted(t *testing.T) {
	dir := t.TempDir()
	sink := bp.NewSink(bp.SinkConfig{Slots: 1, Base: time.Microsecond})
	sink.Pause()
	var mu sync.Mutex
	dropped := map[string]int{}
	p, err := bp.NewPipeline(bp.PipelineConfig{Spill: true, SpillDir: dir, SpillCapacity: 100, EntryCapacity: 2, StageCapacity: 1,
		Limit: &bp.StaticLimit{N: 1}, Sink: sink, WriteTimeout: time.Minute, OnDropped: func(_ bp.Message, reason string) {
			mu.Lock()
			dropped[reason]++
			mu.Unlock()
		}})
	if err != nil {
		t.Fatal(err)
	}
	p.Start()
	defer p.Stop()
	for i := uint64(1); i <= 40; i++ {
		p.Submit(context.Background(), bp.Message{ID: i, Payload: "payload"}, 0)
	}
	// Overwrite the newest record, length included, with rubbish.
	f, err := os.OpenFile(filepath.Join(dir, "spill.log"), os.O_RDWR, 0)
	if err != nil {
		t.Fatal(err)
	}
	size, _ := f.Seek(0, io.SeekEnd)
	if _, err := f.WriteAt(bytes.Repeat([]byte{0xff}, 100), size-100); err != nil {
		t.Fatal(err)
	}
	f.Close()
	sink.Resume()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := p.Drain(ctx); err != nil {
		t.Fatal(err)
	}
	s := p.Snapshot()
	mu.Lock()
	defer mu.Unlock()
	if s.Delivered != 39 || s.DiskLost != 1 || dropped["disk_error"] != 1 {
		t.Fatalf("delivered %d, lost on disk %d, dropped %v; want 39, 1 and one disk_error", s.Delivered, s.DiskLost, dropped)
	}
}

// Bug: who gets one partition more was decided by name alone, so a balanced
// group moved a partition, and a consumer with a small name that joined
// moved more than its share.
func TestRegression_StickyRebalanceDoesNotDependOnNames(t *testing.T) {
	balanced := map[string][]int{"a": {0, 1}, "b": {2, 3, 4}}
	if next := bp.AssignSticky(balanced, 5, []string{"a", "b"}); bp.Moved(balanced, next) != 0 {
		t.Fatalf("a balanced group moved %d partitions: %v", bp.Moved(balanced, next), next)
	}
	two := map[string][]int{"c2": {0, 1, 2, 3}, "c3": {4, 5, 6, 7}}
	if three := bp.AssignSticky(two, 8, []string{"c1", "c2", "c3"}); bp.Moved(two, three) != 2 {
		t.Fatalf("c1 joined and %d partitions moved, want 2: %v", bp.Moved(two, three), three)
	}
}

// Bug: a limit of 0 was accepted. No write ever ran, so no RTT ever raised
// the limit, and the pipeline took events and never wrote one.
func TestRegression_LimitBelowOneIsRefused(t *testing.T) {
	for _, kind := range []string{"static", "vegas", "gradient"} {
		for _, n := range []int{0, -1} {
			if _, err := bp.NewLimit(kind, n, 200); err == nil {
				t.Errorf("%s limit of %d was accepted", kind, n)
			}
		}
	}
	if _, err := bp.NewLimit("vegas", 300, 200); err == nil {
		t.Error("a start above the maximum was accepted")
	}
}

// slowWriter is a client that has asked for something and does not read it.
type slowWriter struct {
	header  http.Header
	started chan struct{}
	release chan struct{}
	once    sync.Once
}

func (w *slowWriter) Header() http.Header { return w.header }
func (w *slowWriter) WriteHeader(int)     {}
func (w *slowWriter) Write(p []byte) (int, error) {
	w.once.Do(func() { close(w.started) })
	<-w.release
	return len(p), nil
}

// Bug: /metrics was written to the client with the lock of each metric
// held, so a scraper that did not read stopped every request.
func TestRegression_SlowScraperDoesNotStopRequests(t *testing.T) {
	svc, err := bp.NewService(bp.ServiceConfig{})
	if err != nil {
		t.Fatal(err)
	}
	h := svc.Handler()
	svc.Metrics().Requests.Inc("/stats", "200") // something to write
	w := &slowWriter{header: http.Header{}, started: make(chan struct{}), release: make(chan struct{})}
	scraped := make(chan struct{})
	go func() {
		defer close(scraped)
		h.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	}()
	<-w.started
	counted := make(chan struct{})
	go func() {
		defer close(counted)
		for _, c := range []*bp.CounterVec{svc.Metrics().Requests, svc.Metrics().Edge} {
			c.Add(1, "x", "y")
		}
	}()
	select {
	case <-counted:
	case <-time.After(5 * time.Second):
		t.Error("counting waits for a client that does not read /metrics")
	}
	close(w.release)
	<-scraped
}

// Bug: a send while the process was down was not counted, so clients that
// send every message once showed 0.92 sends per message.
func TestRegression_SendsCountWhileTheProcessIsDown(t *testing.T) {
	c := sim.Overload("unbounded", sim.Unbounded)
	c.BaseRate, c.BurstRate = 1500, 1500
	c.Horizon = 40 * time.Second
	r := sim.Run(c)
	if r.Crashes == 0 || r.DropEvents["refused_while_down"] == 0 {
		t.Fatalf("the run was meant to crash: %+v", r.DropEvents)
	}
	if r.Sends != r.Offered {
		t.Fatalf("%d sends of %d messages that are sent once each", r.Sends, r.Offered)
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
