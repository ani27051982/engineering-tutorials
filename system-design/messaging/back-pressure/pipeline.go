// The real pipeline behind the HTTP service: ingest -> enrich -> write to
// the slow sink, with goroutines and the same Queue, SpillQueue, Credits
// and Limiter types the simulation drives on a virtual clock.
//
//	Submit --entry queue--> ingest --enrich queue--> enrich workers
//	   --(credits, request(n))--> sink queue --> writer (concurrency limit) --> Sink
//
// Back-pressure runs right to left. The writer takes one message, returns
// one credit for it to the enrich stage (request(1)) and holds it until the
// limiter has a free slot, taking no other; enrich workers wait for a credit
// before they hand a message on, so they stop taking from the enrich queue; that
// queue fills and the ingest worker blocks on it; the entry queue fills,
// and then its policy decides: Block makes Submit wait (the HTTP handler
// answers 503 with Retry-After when the wait runs out), the drop policies
// lose messages, spill writes them to disk.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"fmt"
	"sync"
	"sync/atomic"
	"time"
)

// PipelineConfig configures NewPipeline.
type PipelineConfig struct {
	EntryPolicy   Policy // what a full entry queue does (ignored with Spill)
	EntryCapacity int    // messages in memory at the entry (default 1,000)
	StageCapacity int    // enrich queue and sink queue (default 128)
	// Spill puts a SpillQueue at the entry: EntryCapacity in memory and up
	// to SpillCapacity more in a file in SpillDir.
	Spill         bool
	SpillDir      string
	SpillCapacity int
	EnrichWorkers int   // default 2
	Limit         Limit // writer concurrency limit (default Vegas in a window of 20 writes, start 20)
	Sink          *Sink
	WriteTimeout  time.Duration // per write (default 2 s)
	Clock         Clock
	// OnDelivered is called once per message written, with its end-to-end
	// latency (from Created). OnDropped is called for every lost message
	// (with an empty Message when a spilled one could not be read back).
	OnDelivered func(m Message, latency time.Duration)
	OnDropped   func(m Message, reason string)
}

type entryQueue interface {
	Offer(m Message) (OfferResult, Message)
	Take(ctx context.Context) (Message, error)
	Len() int
}

// Pipeline is the running pipeline.
type Pipeline struct {
	cfg     PipelineConfig
	clock   Clock
	entry   entryQueue
	block   *Queue[Message] // entry when it is a Block queue (Put waits)
	spill   *SpillQueue
	enrichQ *Queue[Message]
	sinkQ   *Queue[Message]
	credits *Credits
	limiter *Limiter
	sink    *Sink

	cancel    context.CancelFunc
	wg        sync.WaitGroup
	busy      atomic.Int64 // messages held by a stage worker between queues
	delivered atomic.Uint64
	retries   atomic.Uint64
	submitted atomic.Uint64
	accepted  atomic.Uint64
	evicted   atomic.Uint64 // accepted, then dropped by drop-oldest
	diskLost  atomic.Uint64 // accepted, then unreadable in the spill store
}

// NewPipeline builds (but does not start) a pipeline.
func NewPipeline(cfg PipelineConfig) (*Pipeline, error) {
	if cfg.EntryCapacity <= 0 {
		cfg.EntryCapacity = 1000
	}
	if cfg.StageCapacity <= 0 {
		cfg.StageCapacity = 128
	}
	if cfg.EnrichWorkers <= 0 {
		cfg.EnrichWorkers = 2
	}
	if cfg.Limit == nil {
		cfg.Limit = NewWindowedLimit(NewVegasLimit(20, 200), 20)
	}
	if cfg.Sink == nil {
		cfg.Sink = NewSink(SinkConfig{})
	}
	if cfg.WriteTimeout <= 0 {
		cfg.WriteTimeout = 2 * time.Second
	}
	p := &Pipeline{cfg: cfg, clock: clockOrReal(cfg.Clock), sink: cfg.Sink}
	switch {
	case cfg.Spill:
		var store SpillStore = NewMemStore()
		if cfg.SpillDir != "" {
			fs, err := NewFileStore(cfg.SpillDir, "spill.log")
			if err != nil {
				return nil, fmt.Errorf("spill store: %w", err)
			}
			store = fs
		}
		if cfg.SpillCapacity <= 0 {
			cfg.SpillCapacity = 10 * cfg.EntryCapacity
		}
		p.spill = NewSpillQueue(cfg.EntryCapacity, cfg.SpillCapacity, store)
		p.spill.onLost = func(n int) {
			for i := 0; i < n; i++ {
				p.dropped(Message{}, "disk_error")
			}
			p.diskLost.Add(uint64(n))
		}
		p.entry = p.spill
	default:
		q := NewQueue[Message](QueueConfig{Name: "entry", Capacity: cfg.EntryCapacity, Policy: cfg.EntryPolicy})
		p.entry = q
		if cfg.EntryPolicy == Block {
			p.block = q
		}
	}
	p.cfg = cfg
	p.enrichQ = NewQueue[Message](QueueConfig{Name: "enrich", Capacity: cfg.StageCapacity, Policy: Block})
	p.sinkQ = NewQueue[Message](QueueConfig{Name: "sink", Capacity: cfg.StageCapacity, Policy: Block})
	p.credits = NewCredits(cfg.StageCapacity)
	p.limiter = NewLimiter(cfg.Limit)
	return p, nil
}

// Start runs the stage goroutines until Stop.
func (p *Pipeline) Start() {
	ctx, cancel := context.WithCancel(context.Background())
	p.cancel = cancel
	p.wg.Add(2 + p.cfg.EnrichWorkers)
	go p.ingest(ctx)
	for i := 0; i < p.cfg.EnrichWorkers; i++ {
		go p.enrich(ctx)
	}
	go p.writer(ctx)
}

// Stop ends every stage and waits for in-flight writes to give up.
func (p *Pipeline) Stop() {
	if p.cancel != nil {
		p.cancel()
	}
	p.wg.Wait()
	if p.spill != nil {
		_ = p.spill.Close()
	}
}

func (p *Pipeline) dropped(m Message, reason string) {
	if p.cfg.OnDropped != nil {
		p.cfg.OnDropped(m, reason)
	}
}

// Submit offers m to the entry queue. A Block entry waits up to wait for
// room and answers Full if there is none by then (nothing is lost: the
// caller still has the message). Every other policy answers at once.
func (p *Pipeline) Submit(ctx context.Context, m Message, wait time.Duration) OfferResult {
	p.submitted.Add(1)
	if p.block != nil {
		wctx, cancel := context.WithTimeout(ctx, wait)
		defer cancel()
		res, _ := p.block.Put(wctx, m)
		if res.Admitted() {
			p.accepted.Add(1)
		}
		return res
	}
	res, evicted := p.entry.Offer(m)
	if res.Admitted() {
		p.accepted.Add(1)
	}
	switch res {
	case AcceptedDroppedOldest:
		p.evicted.Add(1)
		p.dropped(evicted, "dropped_oldest")
	case DroppedDiskError:
		p.dropped(m, "disk_error")
	case DroppedNewest:
		if p.spill != nil {
			p.dropped(m, "spill_full")
		} else {
			p.dropped(m, "dropped_newest")
		}
	case Sampled:
		p.dropped(m, "sampled")
	}
	return res
}

func (p *Pipeline) ingest(ctx context.Context) {
	defer p.wg.Done()
	for {
		m, err := p.entry.Take(ctx)
		if err != nil {
			return
		}
		p.busy.Add(1)
		if m.Tenant == "" {
			m.Tenant = "default"
		}
		_, err = p.enrichQ.Put(ctx, m) // Block: waits while enrich is behind
		p.busy.Add(-1)
		if err != nil {
			return
		}
	}
}

func (p *Pipeline) enrich(ctx context.Context) {
	defer p.wg.Done()
	for {
		m, err := p.enrichQ.Take(ctx)
		if err != nil {
			return
		}
		p.busy.Add(1)
		m.Enriched = fmt.Sprintf("partition=%d;tier=standard", m.Partition)
		// request(n): one credit per free slot in the sink queue, so the
		// Offer below can never find it full.
		if err := p.credits.Acquire(ctx); err != nil {
			p.busy.Add(-1)
			return
		}
		p.sinkQ.Offer(m)
		p.busy.Add(-1)
	}
}

func (p *Pipeline) writer(ctx context.Context) {
	defer p.wg.Done()
	var writes sync.WaitGroup
	defer writes.Wait()
	for {
		m, err := p.sinkQ.Take(ctx)
		if err != nil {
			return
		}
		p.credits.Request(1) // one free slot in the sink queue again
		p.busy.Add(1)
		// Pull: the writer holds this one message until the limiter has a
		// free slot, and takes no other, so the sink queue fills behind it.
		inflight, err := p.acquire(ctx, p.limiter.TryAcquire)
		p.busy.Add(-1)
		if err != nil {
			return
		}
		writes.Add(1)
		go func() {
			defer writes.Done()
			p.write(ctx, m, inflight)
		}()
	}
}

// acquire waits until try (TryAcquire or TryReacquire) gets a slot in the
// limiter. It takes the wake-up channel before trying, so a Release between
// the try and the wait is never missed.
func (p *Pipeline) acquire(ctx context.Context, try func() (int, bool)) (int, error) {
	for {
		wake := p.limiter.Wait()
		if inflight, ok := try(); ok {
			return inflight, nil
		}
		select {
		case <-wake:
		case <-ctx.Done():
			return 0, ctx.Err()
		}
	}
}

// write stores m, retrying after a timeout (at-least-once: the fake sink
// aborts a timed-out write, a real one might have written it, so the sink
// must be idempotent by message id).
func (p *Pipeline) write(ctx context.Context, m Message, inflight int) {
	for attempt := 0; ; attempt++ {
		start := time.Now()
		wctx, cancel := context.WithTimeout(ctx, p.cfg.WriteTimeout)
		err := p.sink.Write(wctx, m)
		cancel()
		rtt := time.Since(start)
		if err == nil {
			p.limiter.Release(inflight, rtt, false)
			p.delivered.Add(1)
			if p.cfg.OnDelivered != nil {
				p.cfg.OnDelivered(m, p.clock.Now().Sub(m.Created))
			}
			return
		}
		if ctx.Err() != nil {
			p.limiter.Release(inflight, rtt, true)
			return
		}
		// Timed out: tell the limit (it shrinks) and try again, in the
		// same slot if the smaller limit still has room for it. If not,
		// wait for a slot ahead of new messages: were the writer allowed
		// to take the slot for a new message, every timeout would let one
		// more into memory while nothing gets out.
		p.retries.Add(1)
		var ok bool
		if inflight, ok = p.limiter.Retry(inflight, rtt); !ok {
			if inflight, err = p.acquire(ctx, p.limiter.TryReacquire); err != nil {
				return
			}
		}
	}
}

// Drain waits until every accepted message has been written or ctx ends.
func (p *Pipeline) Drain(ctx context.Context) error {
	for {
		s := p.Snapshot()
		if s.Backlog() == 0 {
			return nil
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("drain: %d messages still in the pipeline: %w", s.Backlog(), ctx.Err())
		case <-time.After(2 * time.Millisecond):
		}
	}
}

// PipelineSnapshot is the state of every stage.
type PipelineSnapshot struct {
	EntryPolicy    string       `json:"entry_policy"`
	EntryDepth     int          `json:"entry_depth"`
	EntryMemDepth  int          `json:"entry_mem_depth"`
	EntryCapacity  int          `json:"entry_capacity"`
	SpillDiskDepth int          `json:"spill_disk_depth,omitempty"`
	SpillDiskBytes int64        `json:"spill_disk_bytes,omitempty"`
	EnrichDepth    int          `json:"enrich_depth"`
	SinkQueueDepth int          `json:"sink_queue_depth"`
	StageCapacity  int          `json:"stage_capacity"`
	InStageWorkers int64        `json:"in_stage_workers"`
	Credits        CreditStats  `json:"credits"`
	Limiter        LimiterStats `json:"limiter"`
	Sink           SinkStats    `json:"sink"`
	Submitted      uint64       `json:"submitted"`
	Accepted       uint64       `json:"accepted"`
	Evicted        uint64       `json:"evicted"`
	Delivered      uint64       `json:"delivered"`
	DiskLost       uint64       `json:"disk_lost,omitempty"` // spilled, but not readable any more
	WriteRetries   uint64       `json:"write_retries"`
	EntryStats     *QueueStats  `json:"entry_stats,omitempty"`
	SpillStats     *SpillStats  `json:"spill_stats,omitempty"`
	MemoryBytes    int64        `json:"memory_bytes"`
}

// Backlog is every message accepted but neither written nor lost yet
// (counted from totals, so a message moving between stages is never missed).
func (s PipelineSnapshot) Backlog() int {
	return int(s.Accepted) - int(s.Delivered) - int(s.Evicted) - int(s.DiskLost)
}

// Snapshot reads every stage (not atomically across stages; good enough
// for metrics and tests that wait for a quiet pipeline).
func (p *Pipeline) Snapshot() PipelineSnapshot {
	// Read the outflow before the inflow: a message that moves while we
	// read can only make the backlog look larger, never negative, and a
	// backlog of 0 means everything accepted so far has left.
	delivered, evicted, diskLost := p.delivered.Load(), p.evicted.Load(), p.diskLost.Load()
	s := PipelineSnapshot{
		Accepted:       p.accepted.Load(),
		EntryCapacity:  p.cfg.EntryCapacity,
		EnrichDepth:    p.enrichQ.Len(),
		SinkQueueDepth: p.sinkQ.Len(),
		StageCapacity:  p.cfg.StageCapacity,
		InStageWorkers: p.busy.Load(),
		Credits:        p.credits.Stats(),
		Limiter:        p.limiter.Stats(),
		Sink:           p.sink.Stats(),
		Submitted:      p.submitted.Load(),
		Evicted:        evicted,
		Delivered:      delivered,
		DiskLost:       diskLost,
		WriteRetries:   p.retries.Load(),
	}
	if p.spill != nil {
		st := p.spill.Stats()
		s.EntryPolicy = "spill"
		s.EntryDepth, s.EntryMemDepth, s.SpillDiskDepth = st.MemDepth+st.DiskDepth, st.MemDepth, st.DiskDepth
		s.SpillDiskBytes = p.spill.DiskBytes()
		s.SpillStats = &st
	} else {
		q := p.entry.(*Queue[Message])
		st := q.Stats()
		s.EntryPolicy = st.Policy
		s.EntryDepth, s.EntryMemDepth = st.Depth, st.Depth
		s.EntryStats = &st
	}
	inMemory := s.EntryMemDepth + s.EnrichDepth + s.SinkQueueDepth + int(s.InStageWorkers) + s.Limiter.Inflight + s.Limiter.RetryWaiting
	s.MemoryBytes = int64(inMemory) * MessageBytes
	return s
}
