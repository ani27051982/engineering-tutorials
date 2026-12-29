// Package sim is a deterministic discrete-event simulation of a fleet of
// API gateway instances behind an L4 load balancer, on a virtual clock.
//
// It drives the real code of this lesson: the compiled route table
// (gateway.Compile and Table.Match), HMAC token verification (KeyRing),
// the per-client limiters (LocalLimiter, SyncedLimiter with a SyncStore,
// CentralLimiter with a CentralStore), the response cache (ResponseCache
// and TTLFor), one circuit breaker and one bulkhead per upstream per
// instance, the retry budget and the jittered backoff. Around that it
// models what code cannot give on a laptop: gateway CPU (a few cores per
// instance with a mean cost per request), upstream services (workers and
// exponential service times, an error rate, a slow period), a network
// round trip to a central rate-limit store, the cost of a new upstream
// connection when pooling is off, and an L4 balancer that hashes each
// client connection to an instance (rendezvous hashing over live
// instances, with a health-check delay before a dead one is removed).
//
// Nothing sleeps and nothing touches the network: 30 s of traffic at
// 3,000 requests per second runs in well under a second per configuration,
// with the same numbers on every run.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"hash/fnv"
	"math"
	"math/rand/v2"
	"net/http"
	"sort"
	"strings"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
)

// UpstreamModel is one simulated service (shared by every gateway instance).
type UpstreamModel struct {
	Name        string        `json:"name"`
	Workers     int           `json:"workers"`
	MeanService time.Duration `json:"-"`
	ErrorRate   float64       `json:"error_rate"`
	// During [SlowFrom, SlowUntil) the mean service time is SlowMean.
	SlowFrom, SlowUntil, SlowMean time.Duration `json:"-"`
	CacheControl                  string        `json:"-"`
}

// Config is one simulated run.
type Config struct {
	Name             string
	Instances        int
	CoresPerInstance int
	GatewayCPU       time.Duration // mean CPU per request at the gateway (exponential)
	MaxInflight      int           // per instance; above it new requests are shed with 503
	Duration         time.Duration
	Rate             float64 // normal requests per second (Poisson), spread over Clients
	Clients          int
	AbuserRate       float64 // one client sending this many requests per second
	AbuserConns      int     // ... over this many connections
	Limit            gw.Limits
	LimiterMode      string        // local, synced or central
	SyncInterval     time.Duration // synced mode
	CentralRTT       time.Duration // central mode: one round trip per request
	NoPooling        bool          // pay HandshakeCost on every upstream attempt
	HandshakeCost    time.Duration
	Timeouts         bool // use the routes' timeouts (else 30 s, like having none)
	Retries          bool
	Breaker          bool
	BulkheadOrders   int // per instance cap on in-flight orders calls (0: none)
	Cache            bool
	KillInstanceAt   time.Duration // 0: never; instance 0 crashes at this time
	DetectAfter      time.Duration // L4 health checks notice after this long
	Upstreams        []UpstreamModel
	Seed             uint64
}

// RouteStats are per-route numbers for normal (non-abusive) clients.
type RouteStats struct {
	Requests   int     `json:"requests"`
	ErrorPct   float64 `json:"error_pct"`
	P99Ms      float64 `json:"p99_ms"`
	PartialPct float64 `json:"partial_pct,omitempty"`
}

// Result is what one run measured. Latency is over successful (2xx)
// responses to normal clients; overhead (time spent in the gateway itself:
// CPU queue and work, the central limiter's round trip, new-connection
// handshakes) is over every normal request an instance admitted.
type Result struct {
	Name              string                `json:"name"`
	Instances         int                   `json:"instances"`
	Requests          int                   `json:"requests"`
	GoodputRPS        float64               `json:"goodput_rps"`
	ErrorPct          float64               `json:"error_pct"`
	ShedPct           float64               `json:"shed_pct"`
	OverheadP50Ms     float64               `json:"overhead_p50_ms"`
	OverheadP95Ms     float64               `json:"overhead_p95_ms"`
	OverheadP99Ms     float64               `json:"overhead_p99_ms"`
	LatencyP50Ms      float64               `json:"latency_p50_ms"`
	LatencyP99Ms      float64               `json:"latency_p99_ms"`
	CacheHitPct       float64               `json:"cache_hit_pct"`
	AbuserSent        int                   `json:"abuser_sent"`
	AbuserAllowedRPS  float64               `json:"abuser_allowed_rps"`
	LimitRPS          float64               `json:"limit_rps"`
	Accuracy          float64               `json:"rate_limit_accuracy"`
	NormalLimited     int                   `json:"normal_clients_rate_limited"`
	LimiterStoreCalls int                   `json:"limiter_store_calls"`
	HealthyErrorPct   float64               `json:"healthy_routes_error_pct"`
	HealthyP99Ms      float64               `json:"healthy_routes_p99_ms"`
	OrdersTriesPerReq float64               `json:"orders_tries_per_call"`
	BreakerOpens      int                   `json:"breaker_opens"`
	OrdersBacklog     int                   `json:"orders_backlog_when_slow_ends,omitempty"`
	RecoverySeconds   int                   `json:"orders_recovery_s,omitempty"`
	LostToCrash       int                   `json:"lost_to_instance_crash"`
	Routes            map[string]RouteStats `json:"routes"`
}

// ---------------------------------------------------------------------------
// event queue

type event struct {
	at  time.Duration
	seq int
	fn  func()
}

type eventQueue []*event

func (q eventQueue) Len() int { return len(q) }
func (q eventQueue) Less(i, j int) bool {
	if q[i].at != q[j].at {
		return q[i].at < q[j].at
	}
	return q[i].seq < q[j].seq
}
func (q eventQueue) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *eventQueue) Push(x any)   { *q = append(*q, x.(*event)) }
func (q *eventQueue) Pop() any {
	old := *q
	e := old[len(old)-1]
	*q = old[:len(old)-1]
	return e
}

// ---------------------------------------------------------------------------
// model state

type request struct {
	id       int
	abuser   bool
	client   string
	token    string
	conn     int
	method   string
	path     string
	arrival  time.Duration
	overhead time.Duration
	shaken   time.Duration // end of the latest connection handshake
	inst     *instance
	done     bool
	cacheKey string
	lookup   bool // a cacheable GET that looked in the cache
}

type job struct{ done func(code int) }

type upstream struct {
	model    UpstreamModel
	busy     int
	queue    []*job
	head     int
	attempts int
	calls    int
}

type instance struct {
	id        int
	dead      bool
	cores     int
	busyCores int
	cpuQueue  []*request
	cpuHead   int
	inflight  int
	limiter   gw.Limiter
	cache     *gw.ResponseCache
	breakers  map[string]*gw.Breaker
	bulkheads map[string]*gw.Bulkhead
	budget    *gw.RetryBudget
	backoff   *gw.Backoff
	reqs      map[int]*request
}

type world struct {
	cfg    Config
	vt     time.Duration
	seq    int
	events eventQueue
	rng    *rand.Rand
	table  *gw.Table
	keys   *gw.KeyRing
	ups    map[string]*upstream
	insts  []*instance
	syncS  *gw.SyncStore
	centS  *gw.CentralStore
	tokens []string
	nextID int

	// measurements
	latency, overhead    []float64
	routeLat             map[string][]float64
	routeReq, routeErr   map[string]int
	partial              int
	normal, ok, errs     int
	shed                 int
	normalLimited        int
	lookups, hits        int
	abuserSent, abuserOK int
	lost                 int
	opens                int
	secReq, secErr       map[int]int // orders route by arrival second
	backlogAt            int         // orders queue length when the slow period ends
}

func (w *world) schedule(at time.Duration, fn func()) {
	w.seq++
	heap.Push(&w.events, &event{at: at, seq: w.seq, fn: fn})
}

func (w *world) exp(mean time.Duration) time.Duration {
	return time.Duration(w.rng.ExpFloat64() * float64(mean))
}

// DefaultUpstreams are the three services of the demo, sized so that a
// healthy fleet runs them at about 15% of capacity.
func DefaultUpstreams() []UpstreamModel {
	return []UpstreamModel{
		{Name: "users", Workers: 64, MeanService: 8 * time.Millisecond, ErrorRate: 0.005, CacheControl: "max-age=60"},
		{Name: "orders", Workers: 48, MeanService: 15 * time.Millisecond, ErrorRate: 0.002, CacheControl: "no-store"},
		{Name: "catalog", Workers: 64, MeanService: 5 * time.Millisecond, ErrorRate: 0.001, CacheControl: "public, max-age=30"},
	}
}

// Run executes one configuration.
func Run(cfg Config) Result {
	base := time.Unix(1_700_000_000, 0)
	w := &world{cfg: cfg, rng: rand.New(rand.NewPCG(cfg.Seed, 0x5eed)), ups: map[string]*upstream{},
		routeLat: map[string][]float64{}, routeReq: map[string]int{}, routeErr: map[string]int{},
		secReq: map[int]int{}, secErr: map[int]int{}}
	now := func() time.Time { return base.Add(w.vt) }

	u := map[string]string{"users": "http://users.internal", "orders": "http://orders.internal", "catalog": "http://catalog.internal"}
	t, err := gw.Compile(gw.DemoConfig(u["users"], u["orders"], u["catalog"]))
	if err != nil {
		panic(err)
	}
	w.table = t
	w.keys = gw.NewKeyRing(now)
	if err := w.keys.Rotate("k1", []byte("simulation-secret-0001"), 0); err != nil {
		panic(err)
	}
	for i := 0; i <= cfg.Clients; i++ { // the last one is the abuser
		tok, _ := w.keys.Sign(gw.Claims{Subject: clientName(i, cfg.Clients), Expiry: base.Add(time.Hour).Unix()})
		w.tokens = append(w.tokens, tok)
	}
	for _, m := range cfg.Upstreams {
		w.ups[m.Name] = &upstream{model: m}
	}
	w.syncS, w.centS = gw.NewSyncStore(), gw.NewCentralStore()
	for i := 0; i < cfg.Instances; i++ {
		in := &instance{id: i, cores: cfg.CoresPerInstance, breakers: map[string]*gw.Breaker{}, bulkheads: map[string]*gw.Bulkhead{},
			budget: gw.NewRetryBudget(0.2, 100), backoff: gw.NewBackoff(25*time.Millisecond, time.Second, cfg.Seed+uint64(i)),
			reqs: map[int]*request{}}
		switch cfg.LimiterMode {
		case "synced":
			in.limiter = gw.NewSyncedLimiter(fmt.Sprintf("gw%d", i), cfg.Limit, w.syncS, cfg.SyncInterval)
		case "central":
			in.limiter = gw.NewCentralLimiter(w.centS, cfg.Limit, cfg.Instances)
		default:
			in.limiter = gw.NewLocalLimiter(cfg.Limit)
		}
		if cfg.Cache {
			in.cache = gw.NewResponseCache(50_000, 64<<10, now)
		}
		for _, m := range cfg.Upstreams {
			if cfg.Breaker {
				b := gw.NewBreaker(gw.DefaultBreakerConfig(), now)
				b.OnChange(func(tr gw.Transition) {
					if tr.To == gw.Open {
						w.opens++
					}
				})
				in.breakers[m.Name] = b
			}
			if m.Name == "orders" && cfg.BulkheadOrders > 0 {
				in.bulkheads[m.Name] = gw.NewBulkhead(cfg.BulkheadOrders)
			}
		}
		w.insts = append(w.insts, in)
	}

	w.schedule(w.exp(time.Duration(float64(time.Second)/cfg.Rate)), w.normalArrival)
	if cfg.AbuserRate > 0 {
		w.schedule(w.exp(time.Duration(float64(time.Second)/cfg.AbuserRate)), w.abuserArrival)
	}
	if cfg.KillInstanceAt > 0 {
		w.schedule(cfg.KillInstanceAt, w.kill)
	}
	if o, ok := w.ups["orders"]; ok && o.model.SlowUntil > 0 {
		w.schedule(o.model.SlowUntil, func() { w.backlogAt = len(o.queue) - o.head })
	}
	for w.events.Len() > 0 {
		e := heap.Pop(&w.events).(*event)
		w.vt = e.at
		e.fn()
	}
	return w.result()
}

func clientName(i, n int) string {
	if i == n {
		return "abuser"
	}
	return fmt.Sprintf("c%04d", i)
}

// ---------------------------------------------------------------------------
// arrivals and the L4 balancer

var routeMix = []struct {
	share  float64
	method string
	kind   string
}{
	{0.40, "GET", "catalog"},
	{0.25, "GET", "user"},
	{0.15, "GET", "orders"},
	{0.10, "GET", "profile"},
	{0.05, "PUT", "user"},
	{0.05, "POST", "orders"},
}

func (w *world) normalArrival() {
	if w.vt >= w.cfg.Duration {
		return
	}
	w.schedule(w.vt+w.exp(time.Duration(float64(time.Second)/w.cfg.Rate)), w.normalArrival)
	c := w.rng.IntN(w.cfg.Clients)
	name := clientName(c, w.cfg.Clients)
	x, method, kind := w.rng.Float64(), "", ""
	for _, m := range routeMix {
		if x < m.share {
			method, kind = m.method, m.kind
			break
		}
		x -= m.share
	}
	var path string
	switch kind {
	case "catalog":
		// Popular items are requested more: a Zipf-like skew over 2,000 SKUs.
		path = fmt.Sprintf("/api/v1/catalog/sku-%d", int(math.Pow(2000, w.rng.Float64())))
	case "user":
		path = "/api/v1/users/" + name
	case "orders":
		path = "/api/v1/orders"
	case "profile":
		path = "/api/v1/profile/" + name
	}
	w.arrive(&request{client: name, token: w.tokens[c], method: method, path: path})
}

func (w *world) abuserArrival() {
	if w.vt >= w.cfg.Duration {
		return
	}
	w.schedule(w.vt+w.exp(time.Duration(float64(time.Second)/w.cfg.AbuserRate)), w.abuserArrival)
	w.abuserSent++
	w.arrive(&request{abuser: true, client: "abuser", token: w.tokens[w.cfg.Clients], conn: w.abuserSent % w.cfg.AbuserConns,
		method: "GET", path: "/api/v1/users/abuser"})
}

// pick is rendezvous hashing of the connection over live instances: when
// an instance is removed only its own connections move.
func (w *world) pick(r *request) *instance {
	var best *instance
	var bestScore uint64
	for _, in := range w.insts {
		if in.dead && w.vt >= w.cfg.KillInstanceAt+w.cfg.DetectAfter {
			continue // the balancer's health check has removed it
		}
		h := fnv.New64a()
		fmt.Fprintf(h, "%s|%d|%d", r.client, r.conn, in.id)
		if s := h.Sum64(); best == nil || s > bestScore {
			best, bestScore = in, s
		}
	}
	return best
}

func (w *world) arrive(r *request) {
	w.nextID++
	r.id = w.nextID
	r.arrival = w.vt
	if !r.abuser {
		w.normal++
	}
	in := w.pick(r)
	if in.dead { // crashed but not yet noticed by the balancer: connection refused
		w.lost++
		w.finish(r, 502, false)
		return
	}
	if in.inflight >= w.cfg.MaxInflight {
		if !r.abuser {
			w.shed++
		}
		w.finish(r, 503, false)
		return
	}
	r.inst = in
	in.inflight++
	in.reqs[r.id] = r
	w.cpu(in, r)
}

func (w *world) kill() {
	in := w.insts[0]
	in.dead = true
	ids := make([]int, 0, len(in.reqs))
	for id := range in.reqs {
		ids = append(ids, id)
	}
	sort.Ints(ids)
	for _, id := range ids {
		w.lost++
		w.respond(in.reqs[id], 502, false)
	}
}

// ---------------------------------------------------------------------------
// gateway CPU and the edge pipeline

func (w *world) cpu(in *instance, r *request) {
	if in.busyCores < in.cores {
		in.busyCores++
		w.serveCPU(in, r)
		return
	}
	in.cpuQueue = append(in.cpuQueue, r)
}

func (w *world) serveCPU(in *instance, r *request) {
	d := w.exp(w.cfg.GatewayCPU)
	w.schedule(w.vt+d, func() {
		r.overhead += w.vt - r.arrival // CPU queue wait plus work
		in.busyCores--
		if in.cpuHead < len(in.cpuQueue) {
			next := in.cpuQueue[in.cpuHead]
			in.cpuQueue[in.cpuHead] = nil
			in.cpuHead++
			in.busyCores++
			w.serveCPU(in, next)
		}
		if !r.done {
			w.edge(in, r)
		}
	})
}

func (w *world) edge(in *instance, r *request) {
	route, err := w.table.Match("", r.method, r.path)
	if err != nil {
		w.respond(r, 404, false)
		return
	}
	if !route.Public {
		if _, err := w.keys.Verify(r.token); err != nil {
			w.respond(r, 401, false)
			return
		}
	}
	d := in.limiter.Allow(r.client, "", w.now())
	if d.Allowed && r.abuser {
		w.abuserOK++
	}
	next := func() {
		if r.done {
			return
		}
		if !d.Allowed {
			w.respond(r, 429, false)
			return
		}
		w.afterLimit(in, r, route)
	}
	if w.cfg.LimiterMode == "central" {
		r.overhead += w.cfg.CentralRTT
		w.schedule(w.vt+w.cfg.CentralRTT, next)
		return
	}
	next()
}

func (w *world) now() time.Time { return time.Unix(1_700_000_000, 0).Add(w.vt) }

func (w *world) afterLimit(in *instance, r *request, route *gw.Route) {
	if in.cache != nil && r.method == http.MethodGet && route.CacheTTLMs > 0 {
		scope := r.client
		if route.Public {
			scope = ""
		}
		r.cacheKey = gw.CacheKey(route.Name, "", r.path, "", scope)
		r.lookup = true
		if _, ok := in.cache.Get(r.cacheKey); ok {
			w.respond(r, 200, true)
			return
		}
	}
	timeout := route.Timeout()
	if !w.cfg.Timeouts {
		timeout = 30 * time.Second
	}
	deadline := w.vt + timeout
	if len(route.Aggregate) > 0 {
		w.aggregate(in, r, route, deadline)
		return
	}
	w.call(in, r, route, route.Upstream, deadline, func(code int) {
		if r.done {
			return
		}
		if r.cacheKey != "" && code == 200 {
			hdr := http.Header{"Cache-Control": {w.ups[route.Upstream].model.CacheControl}}
			in.cache.Put(r.cacheKey, r.path, &gw.CachedResponse{Status: 200}, gw.TTLFor(time.Duration(route.CacheTTLMs)*time.Millisecond, 200, hdr))
		}
		if in.cache != nil && r.method != http.MethodGet && code < 400 {
			in.cache.InvalidatePath(r.path)
		}
		w.respond(r, code, false)
	})
}

func (w *world) aggregate(in *instance, r *request, route *gw.Route, deadline time.Duration) {
	codes := make([]int, len(route.Aggregate))
	left := len(route.Aggregate)
	for i, p := range route.Aggregate {
		i, p := i, p
		w.call(in, r, route, p.Upstream, deadline, func(code int) {
			codes[i] = code
			left--
			if left > 0 || r.done {
				return
			}
			status, partial := 200, false
			for j, part := range route.Aggregate {
				if codes[j] != 200 {
					partial = true
					if part.Required {
						status = codes[j]
					}
				}
			}
			if status == 200 && partial {
				w.partial++
			}
			w.respond(r, status, false)
		})
	}
}

// call makes one logical upstream call with the route's retries.
func (w *world) call(in *instance, r *request, route *gw.Route, upName string, deadline time.Duration, cb func(code int)) {
	up := w.ups[upName]
	up.calls++
	maxAttempts := 1
	if w.cfg.Retries && gw.IsIdempotent(r.method, nil) {
		maxAttempts += route.Retries
	}
	in.budget.Deposit()
	var try func(n int)
	try = func(n int) {
		remaining := deadline - w.vt
		if remaining <= 0 {
			cb(504)
			return
		}
		tt := route.TryTimeout()
		if !w.cfg.Timeouts {
			tt = 30 * time.Second
		}
		if tt > remaining {
			tt = remaining
		}
		w.attempt(in, r, up, tt, func(code int, fastFail bool) {
			if code < 500 {
				cb(code)
				return
			}
			if n >= maxAttempts || fastFail || !gw.RetryableStatus(code) || w.vt >= deadline || r.done {
				cb(code)
				return
			}
			if !in.budget.Withdraw() {
				cb(code)
				return
			}
			w.schedule(w.vt+in.backoff.Delay(n), func() { try(n + 1) })
		})
	}
	try(1)
}

// attempt is one try: bulkhead, breaker, optional handshake, then the
// upstream's queue, racing the try timeout.
func (w *world) attempt(in *instance, r *request, up *upstream, tryTimeout time.Duration, cb func(code int, fastFail bool)) {
	name := up.model.Name
	bh := in.bulkheads[name]
	if bh != nil && !bh.TryAcquire() {
		cb(503, true)
		return
	}
	release := func() {
		if bh != nil {
			bh.Release()
		}
	}
	br := in.breakers[name]
	var generation uint64
	if br != nil {
		var err error
		if generation, err = br.Allow(); err != nil {
			release()
			cb(503, true)
			return
		}
	}
	up.attempts++
	settled := false
	settle := func(code int) {
		if settled {
			return
		}
		settled = true
		if br != nil {
			br.Record(generation, code < 500)
		}
		release()
		cb(code, false)
	}
	start := func() {
		w.submit(up, &job{done: settle})
		w.schedule(w.vt+tryTimeout, func() { settle(504) })
	}
	if w.cfg.NoPooling {
		// The parts of a profile page open their connections at the same
		// time: count only what comes on top of a handshake already running.
		end := w.vt + w.cfg.HandshakeCost
		r.overhead += end - max(w.vt, r.shaken)
		r.shaken = end
		w.schedule(end, start)
		return
	}
	start()
}

// submit queues a job at the upstream. Work that the gateway has stopped
// waiting for still runs: the upstream does not know the caller gave up.
func (w *world) submit(up *upstream, j *job) {
	if up.busy < up.model.Workers {
		up.busy++
		w.serveUpstream(up, j)
		return
	}
	up.queue = append(up.queue, j)
}

func (w *world) serveUpstream(up *upstream, j *job) {
	mean := up.model.MeanService
	if w.vt >= up.model.SlowFrom && w.vt < up.model.SlowUntil {
		mean = up.model.SlowMean
	}
	d := w.exp(mean)
	code := 200
	if w.rng.Float64() < up.model.ErrorRate {
		code = 503
	}
	w.schedule(w.vt+d, func() {
		up.busy--
		if up.head < len(up.queue) {
			next := up.queue[up.head]
			up.queue[up.head] = nil
			up.head++
			up.busy++
			w.serveUpstream(up, next)
		}
		j.done(code)
	})
}

// ---------------------------------------------------------------------------
// responses and results

func (w *world) respond(r *request, code int, cacheHit bool) {
	if r.done {
		return
	}
	if r.inst != nil {
		r.inst.inflight--
		delete(r.inst.reqs, r.id)
	}
	w.finish(r, code, cacheHit)
}

func (w *world) finish(r *request, code int, cacheHit bool) {
	r.done = true
	if r.abuser {
		return
	}
	if r.lookup {
		w.lookups++
		if cacheHit {
			w.hits++
		}
	}
	route := routeName(r)
	w.routeReq[route]++
	if route == "orders" {
		sec := int(r.arrival / time.Second)
		w.secReq[sec]++
		if code >= 500 {
			w.secErr[sec]++
		}
	}
	if r.inst != nil {
		w.overhead = append(w.overhead, ms(r.overhead))
	}
	switch {
	case code == 429:
		w.normalLimited++
	case code >= 500:
		w.errs++
		w.routeErr[route]++
	case code < 300:
		w.ok++
		lat := ms(w.vt - r.arrival)
		w.latency = append(w.latency, lat)
		w.routeLat[route] = append(w.routeLat[route], lat)
	}
}

func routeName(r *request) string {
	switch {
	case strings.HasPrefix(r.path, "/api/v1/catalog"):
		return "catalog"
	case strings.HasPrefix(r.path, "/api/v1/users"):
		return "users"
	case strings.HasPrefix(r.path, "/api/v1/orders"):
		return "orders"
	default:
		return "profile"
	}
}

func ms(d time.Duration) float64 { return float64(d) / float64(time.Millisecond) }

func round(v float64, places int) float64 {
	p := math.Pow(10, float64(places))
	return math.Round(v*p) / p
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return round(100*float64(a)/float64(b), 2)
}

func (w *world) result() Result {
	secs := w.cfg.Duration.Seconds()
	res := Result{
		Name: w.cfg.Name, Instances: w.cfg.Instances, Requests: w.normal,
		GoodputRPS:    round(float64(w.ok)/secs, 1),
		ErrorPct:      pct(w.errs, w.normal),
		ShedPct:       pct(w.shed, w.normal),
		OverheadP50Ms: round(gw.Percentile(w.overhead, 50), 3),
		OverheadP95Ms: round(gw.Percentile(w.overhead, 95), 3),
		OverheadP99Ms: round(gw.Percentile(w.overhead, 99), 3),
		LatencyP50Ms:  round(gw.Percentile(w.latency, 50), 2),
		LatencyP99Ms:  round(gw.Percentile(w.latency, 99), 2),
		CacheHitPct:   pct(w.hits, w.lookups),
		AbuserSent:    w.abuserSent, LimitRPS: w.cfg.Limit.Rate,
		AbuserAllowedRPS:  round(float64(w.abuserOK)/secs, 1),
		NormalLimited:     w.normalLimited,
		LimiterStoreCalls: w.syncS.Calls + w.centS.Calls,
		BreakerOpens:      w.opens,
		LostToCrash:       w.lost,
		Routes:            map[string]RouteStats{},
	}
	if w.cfg.Limit.Rate > 0 {
		res.Accuracy = round(res.AbuserAllowedRPS/w.cfg.Limit.Rate, 2)
	}
	res.OrdersBacklog = w.backlogAt
	if o := w.ups["orders"]; o != nil && o.model.SlowUntil > 0 {
		// Seconds after the slow period until the orders route answers
		// fewer than 1% errors again (the run length if it never does).
		end := int(o.model.SlowUntil / time.Second)
		res.RecoverySeconds = int(secs) - end
		for s := end; s < int(secs); s++ {
			if w.secReq[s] > 0 && float64(w.secErr[s]) < 0.01*float64(w.secReq[s]) {
				res.RecoverySeconds = s - end
				break
			}
		}
	}
	if o := w.ups["orders"]; o != nil && o.calls > 0 {
		res.OrdersTriesPerReq = round(float64(o.attempts)/float64(o.calls), 2)
	}
	for _, name := range []string{"catalog", "users", "orders", "profile"} {
		rs := RouteStats{Requests: w.routeReq[name], ErrorPct: pct(w.routeErr[name], w.routeReq[name]),
			P99Ms: round(gw.Percentile(w.routeLat[name], 99), 2)}
		if name == "profile" {
			rs.PartialPct = pct(w.partial, w.routeReq[name])
		}
		res.Routes[name] = rs
	}
	healthy := append(append([]float64(nil), w.routeLat["catalog"]...), w.routeLat["users"]...)
	res.HealthyP99Ms = round(gw.Percentile(healthy, 99), 2)
	res.HealthyErrorPct = pct(w.routeErr["catalog"]+w.routeErr["users"], w.routeReq["catalog"]+w.routeReq["users"])
	return res
}

// ---------------------------------------------------------------------------
// the three comparisons printed by make load-test

func baseConfig() Config {
	return Config{
		Instances: 4, CoresPerInstance: 2, GatewayCPU: 500 * time.Microsecond, MaxInflight: 200,
		Duration: 30 * time.Second, Rate: 2400, Clients: 2000, AbuserRate: 600, AbuserConns: 64,
		Limit: gw.Limits{Rate: 100, Burst: 100}, LimiterMode: "synced", SyncInterval: 100 * time.Millisecond,
		CentralRTT: 500 * time.Microsecond, HandshakeCost: time.Millisecond,
		Timeouts: true, Retries: true, Breaker: true, BulkheadOrders: 32, Cache: true,
		DetectAfter: 2 * time.Second, Upstreams: DefaultUpstreams(), Seed: 7,
	}
}

// Fleet compares one instance with four, four without connection pooling,
// and four that lose an instance in the middle of the run.
func Fleet() []Config {
	one := baseConfig()
	one.Name, one.Instances, one.MaxInflight, one.LimiterMode = "1 instance", 1, 1024, "local"
	four := baseConfig()
	four.Name = "4 instances"
	nopool := baseConfig()
	nopool.Name, nopool.NoPooling = "4, no connection pool", true
	crash := baseConfig()
	crash.Name, crash.KillInstanceAt = "4, one crashes at 10 s", 10*time.Second
	return []Config{one, four, nopool, crash}
}

// RateLimits compares how well a 100 req/s limit holds against one client
// sending 600 req/s over 64 connections.
func RateLimits() []Config {
	one := baseConfig()
	one.Name, one.Instances, one.MaxInflight, one.LimiterMode = "1 instance, local", 1, 1024, "local"
	local := baseConfig()
	local.Name, local.LimiterMode = "4, local buckets", "local"
	synced := baseConfig()
	synced.Name = "4, synced every 100 ms"
	central := baseConfig()
	central.Name, central.LimiterMode = "4, central counter", "central"
	return []Config{one, local, synced, central}
}

// Isolation slows the orders service down (mean 800 ms instead of 15 ms)
// from 5 s to 20 s and compares three levels of protection.
func Isolation() []Config {
	slow := func(c Config) Config {
		ups := DefaultUpstreams()
		for i := range ups {
			if ups[i].Name == "orders" {
				ups[i].SlowFrom, ups[i].SlowUntil, ups[i].SlowMean = 5*time.Second, 20*time.Second, 800*time.Millisecond
			}
		}
		c.Upstreams = ups
		return c
	}
	none := slow(baseConfig())
	none.Name, none.Timeouts, none.Breaker, none.BulkheadOrders = "no timeouts, no breaker", false, false, 0
	timeouts := slow(baseConfig())
	timeouts.Name, timeouts.Breaker, timeouts.BulkheadOrders = "timeouts + retries", false, 0
	full := slow(baseConfig())
	full.Name = "+ breaker + bulkhead"
	return []Config{none, timeouts, full}
}

// RunAll runs configurations in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	for i, c := range cfgs {
		out[i] = Run(c)
	}
	return out
}

// FleetTable formats the instances comparison.
func FleetTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-24s %9s %8s %22s %10s %7s %6s\n", "config", "goodput/s", "errors", "overhead p50/p95/p99", "latency p99", "cache", "lost")
	for _, r := range rs {
		fmt.Fprintf(&sb, "%-24s %9.0f %7.2f%% %8.2f/%5.2f/%5.2f ms %8.1f ms %6.1f%% %6d\n",
			r.Name, r.GoodputRPS, r.ErrorPct, r.OverheadP50Ms, r.OverheadP95Ms, r.OverheadP99Ms, r.LatencyP99Ms, r.CacheHitPct, r.LostToCrash)
	}
	return sb.String()
}

// RateLimitTable formats the rate-limit accuracy comparison.
func RateLimitTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-24s %14s %7s %9s %15s %12s %13s\n", "config", "abuser allowed", "limit", "accuracy", "normal limited", "store calls", "overhead p99")
	for _, r := range rs {
		fmt.Fprintf(&sb, "%-24s %10.1f/s %5.0f/s %8.2fx %15d %12d %10.2f ms\n",
			r.Name, r.AbuserAllowedRPS, r.LimitRPS, r.Accuracy, r.NormalLimited, r.LimiterStoreCalls, r.OverheadP99Ms)
	}
	return sb.String()
}

// IsolationTable formats the slow-upstream comparison.
func IsolationTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-24s %14s %12s %11s %15s %12s %8s %9s\n", "config", "healthy errors", "healthy p99", "orders err", "profile partial", "orders tries", "backlog", "recovery")
	for _, r := range rs {
		fmt.Fprintf(&sb, "%-24s %13.2f%% %9.1f ms %10.2f%% %14.2f%% %12.2f %8d %7d s\n",
			r.Name, r.HealthyErrorPct, r.HealthyP99Ms, r.Routes["orders"].ErrorPct, r.Routes["profile"].PartialPct, r.OrdersTriesPerReq, r.OrdersBacklog, r.RecoverySeconds)
	}
	return sb.String()
}

// Workload describes the modelled traffic, for the golden file and README.
func Workload() map[string]any {
	c := baseConfig()
	return map[string]any{
		"duration_s": c.Duration.Seconds(), "normal_rps": c.Rate, "clients": c.Clients,
		"abuser_rps": c.AbuserRate, "abuser_connections": c.AbuserConns, "limit_rps": c.Limit.Rate, "limit_burst": c.Limit.Burst,
		"gateway_cpu_ms": ms(c.GatewayCPU), "cores_per_instance": c.CoresPerInstance, "max_inflight_per_instance": c.MaxInflight,
		"max_inflight_single_instance": Fleet()[0].MaxInflight,
		"central_rtt_ms":               ms(c.CentralRTT), "handshake_ms": ms(c.HandshakeCost), "detect_after_s": c.DetectAfter.Seconds(),
		"route_mix":   "40% GET catalog, 25% GET user, 15% GET orders, 10% GET profile (users + orders), 5% PUT user, 5% POST orders",
		"slow_orders": "mean 800 ms instead of 15 ms from 5 s to 20 s (isolation table only)",
	}
}
