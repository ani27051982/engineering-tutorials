// The HTTP service of the lesson: three regions in one process, each with
// its own cache and database copy, one of them the main region. The rules
// (region.go) are real; the distances between regions are simulated by
// sleeping for the round trip.
//
//	GET  /regions/{region}/items/{key}?mode=none|marker|token|both|main[&strict=1]
//	PUT  /regions/{region}/items/{key}?mode=...   body: the new value
//	     both take and return the user's token in X-Freshness-Token
//	GET  /health, GET /metrics
//	POST /admin/stream?region=R&lag_ms=2000&paused=true|false&drop_deletes=true|false
//	POST /admin/link?region=R&down=true|false
//	POST /admin/lose-markers?region=R
//	POST /admin/flush?region=R
//	POST /admin/warm?region=R&from=R2     (from= empty: stop warming)
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"runtime/debug"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// ErrNotFound is returned for a key that has no row.
var ErrNotFound = errors.New("no such item")

// ErrUnknownOutcome is returned when a write reached the main region but
// its answer did not come back: it may or may not have committed.
var ErrUnknownOutcome = errors.New("the answer to the write was lost; it may have committed")

// Where an answer came from.
const (
	SourceCache = "cache" // the region's cache
	SourceLocal = "local" // the region's database copy
	SourceWarm  = "warm"  // the cache of the region this one warms up from
	SourceMain  = "main"  // the main region, over the long distance
	SourceStale = "stale" // the main region was needed but could not be reached
)

// ServiceConfig configures NewService. Zero values get the defaults shown.
type ServiceConfig struct {
	Regions    []RegionConfig // DefaultRegions(2 s)
	Items      int            // rows item-0, item-1, ... that exist at the start (100)
	Mode       string         // mode of requests that name none ("both")
	DBLatency  time.Duration  // one database read (0)
	Timeout    time.Duration  // give up on a call to the main region (500 ms)
	AdminToken string         // when set, /admin needs "Authorization: Bearer <token>"
	Clock      Clock          // wall clock
	// Sleep stands for the time spent on the network. It returns early when
	// ctx ends. Tests replace it with one that moves a manual clock.
	Sleep  func(ctx context.Context, d time.Duration)
	Logger *slog.Logger // one JSON line per request (discard)
}

// DefaultRegions are the lesson's three regions: us-east is the main one,
// eu-west is 80 ms away from it and ap-south 190 ms.
func DefaultRegions(lag time.Duration) []RegionConfig {
	return []RegionConfig{
		{Name: "us-east", IsMain: true},
		{Name: "eu-west", RTT: 80 * time.Millisecond, Lag: lag},
		{Name: "ap-south", RTT: 190 * time.Millisecond, Lag: lag},
	}
}

// Answer is the result of a read or a write.
type Answer struct {
	Key     string `json:"key"`
	Value   string `json:"value"`
	Version int64  `json:"version"`
	Region  string `json:"region"`
	Source  string `json:"source"`
	Why     string `json:"why,omitempty"` // why the read left the region or waited
	Token   int64  `json:"token"`
	// Stale compares the answer with the main database at the moment the
	// read began. Only a lesson with every region in one process can know this.
	Stale bool `json:"stale"`
}

// Service is the three-region service.
type Service struct {
	cfg     ServiceConfig
	clock   Clock
	main    *Main
	regions map[string]*Region
	order   []*Region // as configured
	home    *Region   // the main region
	links   map[string]*Link

	warmMu sync.RWMutex
	warm   map[string]*Region // region -> the one it warms up from

	ids         atomic.Uint64
	stop        chan struct{}
	pumps       sync.WaitGroup
	reg         *Registry
	httpReqs    *CounterVec
	httpLatency *Histogram
	reads       *CounterVec
	mainReads   *CounterVec
	staleReads  *CounterVec
	writes      *CounterVec
	fills       *CounterVec
	waits       *CounterVec
}

// NewService builds the service with its rows loaded in every region.
func NewService(cfg ServiceConfig) (*Service, error) {
	if len(cfg.Regions) == 0 {
		cfg.Regions = DefaultRegions(2 * time.Second)
	}
	if cfg.Items <= 0 {
		cfg.Items = 100
	}
	if cfg.Mode == "" {
		cfg.Mode = ModeBoth
	}
	if _, err := ParseMode(cfg.Mode); err != nil {
		return nil, err
	}
	cfg.Timeout = orDefault(cfg.Timeout, 500*time.Millisecond)
	if cfg.Sleep == nil {
		cfg.Sleep = sleep
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	s := &Service{cfg: cfg, clock: clockOrReal(cfg.Clock), main: NewMain(), regions: map[string]*Region{},
		links: map[string]*Link{}, warm: map[string]*Region{}, stop: make(chan struct{})}
	now := s.clock.Now()
	for i := 0; i < cfg.Items; i++ {
		s.main.Write(fmt.Sprintf("item-%d", i), fmt.Sprintf("value of item-%d", i), now)
	}
	for _, rc := range cfg.Regions {
		if s.regions[rc.Name] != nil {
			return nil, fmt.Errorf("region %q is listed twice", rc.Name)
		}
		r := NewRegion(rc, s.main, now)
		s.regions[rc.Name], s.links[rc.Name] = r, NewLink(3, time.Second)
		s.order = append(s.order, r)
		if rc.IsMain {
			s.home = r
		}
	}
	if s.home == nil {
		return nil, errors.New("one region must be the main region")
	}
	s.initMetrics()
	return s, nil
}

// sleep waits for d or until ctx ends.
func sleep(ctx context.Context, d time.Duration) {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-t.C:
	case <-ctx.Done():
	}
}

// Start applies the replication streams in the background, every interval
// of real time, until Close. Tests call Pump themselves instead.
func (s *Service) Start(every time.Duration) {
	s.pumps.Add(1)
	go func() {
		defer s.pumps.Done()
		t := time.NewTicker(every)
		defer t.Stop()
		for {
			select {
			case <-t.C:
				s.Pump()
			case <-s.stop:
				return
			}
		}
	}()
}

// Close stops the background work.
func (s *Service) Close() {
	close(s.stop)
	s.pumps.Wait()
}

// Pump applies every log record that has arrived in any region, and trims
// what every region has.
func (s *Service) Pump() {
	now := s.clock.Now()
	slowest := s.main.Pos()
	for _, r := range s.order {
		r.Pump(now)
		slowest = min(slowest, r.Stats(now).Pos)
	}
	s.main.Trim(slowest)
}

// Main returns the main database.
func (s *Service) Main() *Main { return s.main }

// Region returns a region by name, or nil.
func (s *Service) Region(name string) *Region { return s.regions[name] }

// Link returns a region's link to the main region.
func (s *Service) Link(name string) *Link { return s.links[name] }

// Registry returns the metrics registry.
func (s *Service) Registry() *Registry { return s.reg }

// WarmFrom makes region copy cache misses from another region's cache; nil
// turns that off.
func (s *Service) WarmFrom(region string, from *Region) {
	s.warmMu.Lock()
	defer s.warmMu.Unlock()
	s.warm[region] = from
}

func (s *Service) warmSource(region string) *Region {
	s.warmMu.RLock()
	defer s.warmMu.RUnlock()
	return s.warm[region]
}

// callMain runs do in the main region: half a round trip there, half back.
// reached tells whether do ran, which matters to a write whose answer is lost.
func (s *Service) callMain(ctx context.Context, r *Region, do func()) (reached bool, err error) {
	l := s.links[r.Name()]
	if !l.Allow(s.clock.Now()) {
		return false, ErrMainUnreachable
	}
	half := r.RTT() / 2
	s.cfg.Sleep(ctx, half)
	if l.Down() {
		s.cfg.Sleep(ctx, s.cfg.Timeout-half)
		l.Report(false, s.clock.Now())
		return false, ErrMainUnreachable
	}
	do()
	s.cfg.Sleep(ctx, half)
	if l.Down() {
		s.cfg.Sleep(ctx, s.cfg.Timeout-2*half)
		l.Report(false, s.clock.Now())
		return true, ErrMainUnreachable
	}
	l.Report(true, s.clock.Now())
	return true, nil
}

// Get answers a read of key in region r. token is the user's freshness
// token. strict refuses to fall back to an old answer when the main region
// is needed and cannot be reached.
func (s *Service) Get(ctx context.Context, r *Region, p Protection, key string, token int64, strict bool) (Answer, error) {
	committed, _ := s.main.Read(key)
	answer := func(row Row, source, why string, mainPos int64) (Answer, error) {
		s.reads.Inc(r.Name(), source)
		stale := row.Version < committed.Version
		if stale {
			s.staleReads.Inc(r.Name(), source)
		}
		if row.Version == 0 { // an old answer too, if the main region has the row
			return Answer{}, ErrNotFound
		}
		return Answer{Key: key, Value: row.Value, Version: row.Version, Region: r.Name(), Source: source, Why: why,
			Token: NextToken(token, row.Version, mainPos), Stale: stale}, nil
	}
	waited, why := time.Duration(0), ""
	d := r.Lookup(p, key, token, 0, s.clock.Now())
	for d.Action == ActWait {
		why = d.Why
		s.waits.Inc(r.Name())
		s.cfg.Sleep(ctx, PollEvery)
		waited += PollEvery
		d = r.Lookup(p, key, token, waited, s.clock.Now())
	}
	switch d.Action {
	case ActCache:
		return answer(d.Entry.Row, SourceCache, why, -1)
	case ActLocal:
		if e, ok := s.copyFromWarm(ctx, r, key); ok && (!p.Token || e.AsOf >= token) {
			return answer(e.Row, SourceWarm, why, -1)
		}
		row, asOf := r.ReadLocal(key)
		s.cfg.Sleep(ctx, s.cfg.DBLatency)
		s.fill(r, row, asOf)
		if r.IsMain() { // the one local copy that knows the last commit
			return answer(row, SourceLocal, why, asOf)
		}
		return answer(row, SourceLocal, why, -1)
	}
	s.mainReads.Inc(r.Name(), d.Why)
	var row Row
	var asOf int64
	if _, err := s.callMain(ctx, r, func() {
		row, asOf = s.main.Read(key)
		s.cfg.Sleep(ctx, s.cfg.DBLatency)
	}); err != nil {
		if old, ok := r.StaleAnswer(key, s.clock.Now()); ok && !strict {
			return answer(old, SourceStale, d.Why, -1)
		}
		s.reads.Inc(r.Name(), "unavailable")
		return Answer{}, err
	}
	s.fill(r, row, asOf)
	return answer(row, SourceMain, d.Why, asOf)
}

func (s *Service) fill(r *Region, row Row, asOf int64) {
	if row.Version > 0 {
		s.fills.Inc(r.Name(), string(r.Fill(row, asOf, s.clock.Now())))
	}
}

// copyFromWarm tries the cache of the region that r warms up from. Its
// entry counts only if r's own cache accepts it: a refusal means that r has
// seen a delete the other region has not.
func (s *Service) copyFromWarm(ctx context.Context, r *Region, key string) (Entry, bool) {
	from := s.warmSource(r.Name())
	if from == nil {
		return Entry{}, false
	}
	e, ok := from.Peek(key, s.clock.Now())
	// The lesson only knows distances to the main region; the longer of the
	// two stands for the distance between these regions.
	s.cfg.Sleep(ctx, max(from.RTT(), r.RTT()))
	if !ok {
		return Entry{}, false
	}
	res := r.AddFromPeer(e, s.clock.Now())
	s.fills.Inc(r.Name(), string(res))
	return e, res == Stored
}

// Put writes key from region r. The write always commits in the main
// region; the token in the answer covers it.
func (s *Service) Put(ctx context.Context, r *Region, p Protection, key, value string, token int64) (Answer, error) {
	var c Change
	commit := func() {
		c = s.main.Write(key, value, s.clock.Now())
		s.home.Pump(s.clock.Now()) // deletes the main region's own cache entry
	}
	t := r.BeginWrite(p, key, s.clock.Now())
	if r.IsMain() {
		commit()
	} else if reached, err := s.callMain(ctx, r, commit); err != nil {
		if reached {
			r.LoseAnswer(t, s.clock.Now())
			s.writes.Inc(r.Name(), "unknown")
			return Answer{}, ErrUnknownOutcome
		}
		r.AbortWrite(t)
		s.writes.Inc(r.Name(), "refused")
		return Answer{}, err
	}
	r.FinishWrite(t, c.Pos, s.clock.Now())
	s.writes.Inc(r.Name(), "ok")
	return Answer{Key: key, Value: value, Version: c.Pos, Region: r.Name(), Source: SourceMain, Token: NextToken(token, c.Pos, c.Pos)}, nil
}

func (s *Service) initMetrics() {
	r := NewRegistry()
	s.reg = r
	s.httpReqs = r.NewCounterVec("http_requests_total", "HTTP requests by route and status code.", "route", "code")
	s.httpLatency = r.NewHistogram("http_request_duration_seconds", "Latency of item reads and writes as the client sees it.")
	s.reads = r.NewCounterVec("cache_reads_total", "Reads by region and where they were answered.", "region", "source")
	s.mainReads = r.NewCounterVec("cache_main_reads_total", "Reads that needed the main region, by reason.", "region", "why")
	s.staleReads = r.NewCounterVec("cache_stale_reads_total", "Answers older than the main database when the read began (known only because every region is in this process).", "region", "source")
	s.writes = r.NewCounterVec("cache_writes_total", "Writes by region and result.", "region", "result")
	s.fills = r.NewCounterVec("cache_fills_total", "Values offered to a region's cache, by result.", "region", "result")
	s.waits = r.NewCounterVec("cache_token_waits_total", "Polls of reads that wait for the replica to reach the user's token.", "region")
	gauge := func(name, help string, read func(*Region, Stats) float64) {
		r.NewGaugeFunc(name, help, []string{"region"}, func() map[string]float64 {
			out := map[string]float64{}
			for _, reg := range s.order {
				out[JoinLabelValues(reg.Name())] = read(reg, reg.Stats(s.clock.Now()))
			}
			return out
		})
	}
	gauge("region_age_seconds", "How far behind the main region this region may be.", func(_ *Region, st Stats) float64 { return st.Age.Seconds() })
	gauge("region_backlog_records", "Log records committed but not applied in this region.", func(_ *Region, st Stats) float64 { return float64(st.Backlog) })
	gauge("region_cache_entries", "Entries in the region's cache.", func(_ *Region, st Stats) float64 { return float64(st.Entries) })
	gauge("region_markers", "Remote markers set in the region.", func(_ *Region, st Stats) float64 { return float64(st.Markers) })
	gauge("region_lost_deletes", "Stream deletes that did not reach the region's cache.", func(_ *Region, st Stats) float64 { return float64(st.LostDeletes) })
	gauge("region_link_breaker_open", "1 while calls to the main region fail fast.", func(reg *Region, _ Stats) float64 {
		if s.links[reg.Name()].Open() {
			return 1
		}
		return 0
	})
}

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /regions/{region}/items/{key}", s.handleItem)
	mux.HandleFunc("PUT /regions/{region}/items/{key}", s.handleItem)
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		s.httpReqs.Inc("/health", "200")
		fmt.Fprintln(w, "ok")
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.reg.WritePrometheus(w)
	})
	mux.HandleFunc("POST /admin/stream", s.admin(s.adminStream))
	mux.HandleFunc("POST /admin/link", s.admin(func(r *Region, q *query) string {
		down := q.boolean("down")
		if q.err == nil && down != nil {
			s.links[r.Name()].SetDown(*down)
		}
		return "link of " + r.Name() + " updated"
	}))
	mux.HandleFunc("POST /admin/lose-markers", s.admin(func(r *Region, _ *query) string {
		return fmt.Sprintf("%s lost %d markers", r.Name(), r.LoseMarkers())
	}))
	mux.HandleFunc("POST /admin/flush", s.admin(func(r *Region, _ *query) string {
		return fmt.Sprintf("%s flushed %d entries", r.Name(), r.Flush())
	}))
	mux.HandleFunc("POST /admin/warm", s.admin(func(r *Region, q *query) string {
		from := q.values.Get("from")
		if from != "" && (s.regions[from] == nil || from == r.Name()) {
			q.err = fmt.Errorf("cannot warm %s from %q", r.Name(), from)
			return ""
		}
		s.WarmFrom(r.Name(), s.regions[from])
		return fmt.Sprintf("%s warms up from %q", r.Name(), from)
	}))
	return s.recovered(mux)
}

// recovered turns a panic in a handler into a logged 500. Without it the
// client would only see its connection close.
func (s *Service) recovered(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		defer func() {
			if p := recover(); p != nil {
				s.httpReqs.Inc("panic", "500")
				s.cfg.Logger.Error("panic", "method", req.Method, "path", req.URL.Path, "panic", fmt.Sprint(p), "stack", string(debug.Stack()))
				w.Header().Set("Content-Type", "application/json")
				w.WriteHeader(http.StatusInternalServerError)
				fmt.Fprintln(w, `{"error":"internal error"}`)
			}
		}()
		next.ServeHTTP(w, req)
	})
}

func (s *Service) adminStream(r *Region, q *query) string {
	lag, paused, drop := q.millis("lag_ms"), q.boolean("paused"), q.boolean("drop_deletes")
	if q.err != nil {
		return ""
	}
	if lag != nil {
		r.SetLag(*lag)
	}
	if paused != nil && *paused {
		r.PauseStream()
	}
	if paused != nil && !*paused {
		r.ResumeStream(s.clock.Now())
	}
	if drop != nil {
		r.DropDeletes(*drop)
	}
	return "stream of " + r.Name() + " updated"
}

// admin wraps an admin action: it checks the bearer token, finds the region
// and turns a bad parameter into a 400.
func (s *Service) admin(do func(*Region, *query) string) http.HandlerFunc {
	return func(w http.ResponseWriter, req *http.Request) {
		reply := func(code int, text string) {
			s.httpReqs.Inc("/admin", strconv.Itoa(code))
			w.WriteHeader(code)
			fmt.Fprintln(w, text)
		}
		want := "Bearer " + s.cfg.AdminToken
		if s.cfg.AdminToken != "" && subtle.ConstantTimeCompare([]byte(req.Header.Get("Authorization")), []byte(want)) != 1 {
			reply(http.StatusUnauthorized, "admin token required")
			return
		}
		q := &query{values: req.URL.Query()}
		r := s.regions[q.values.Get("region")]
		if r == nil || r.IsMain() {
			reply(http.StatusBadRequest, "region must be one that is not the main region")
			return
		}
		text := do(r, q)
		if q.err != nil {
			reply(http.StatusBadRequest, q.err.Error())
			return
		}
		reply(http.StatusOK, text)
	}
}

// query reads optional parameters and keeps the first error.
type query struct {
	values interface{ Get(string) string }
	err    error
}

func (q *query) boolean(name string) *bool {
	v := q.values.Get(name)
	if v == "" {
		return nil
	}
	b, err := strconv.ParseBool(v)
	if err != nil {
		q.err = fmt.Errorf("bad %s %q", name, v)
	}
	return &b
}

// maxLag bounds lag_ms. A much larger number would not fit a Duration and
// would come out as a negative lag.
const maxLag = 24 * time.Hour

func (q *query) millis(name string) *time.Duration {
	v := q.values.Get(name)
	if v == "" {
		return nil
	}
	ms, err := strconv.ParseInt(v, 10, 64)
	if err != nil || ms < 0 || ms > maxLag.Milliseconds() {
		q.err = fmt.Errorf("bad %s %q", name, v)
	}
	d := time.Duration(ms) * time.Millisecond
	return &d
}

// maxValue bounds the body of a PUT, and maxRequestID the client's own
// request id, which is copied into the answer and the log.
const (
	maxValue     = 64 << 10
	maxRequestID = 128
)

func (s *Service) handleItem(w http.ResponseWriter, req *http.Request) {
	start := time.Now()
	id := req.Header.Get("X-Request-Id")
	if id == "" || len(id) > maxRequestID {
		id = fmt.Sprintf("xr-%08d", s.ids.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	w.Header().Set("Content-Type", "application/json")
	region, key := req.PathValue("region"), req.PathValue("key")
	a, err := s.serveItem(w, req, region, key)
	code := statusOf(err)
	var body any = a
	if err != nil {
		body = map[string]string{"error": err.Error()}
	} else {
		w.Header().Set("X-Source", a.Source)
		w.Header().Set("X-Freshness-Token", strconv.FormatInt(a.Token, 10))
	}
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
	el := time.Since(start)
	s.httpReqs.Inc("/regions/{region}/items/{key}", strconv.Itoa(code))
	s.httpLatency.Observe(el.Seconds())
	s.cfg.Logger.Info("request", "request_id", id, "method", req.Method, "region", region, "key", key, "status", code,
		"source", a.Source, "why", a.Why, "version", a.Version, "duration_ms", float64(el.Microseconds())/1000)
}

// badRequest marks an error that the client caused.
type badRequest struct{ error }

// Unwrap lets statusOf see what the error is about.
func (b badRequest) Unwrap() error { return b.error }

func statusOf(err error) int {
	var bad badRequest
	var tooLarge *http.MaxBytesError
	switch {
	case err == nil:
		return http.StatusOK
	case errors.As(err, &tooLarge):
		return http.StatusRequestEntityTooLarge
	case errors.As(err, &bad):
		return http.StatusBadRequest
	case errors.Is(err, ErrNotFound):
		return http.StatusNotFound
	case errors.Is(err, ErrUnknownOutcome):
		return http.StatusGatewayTimeout
	}
	return http.StatusServiceUnavailable
}

func (s *Service) serveItem(w http.ResponseWriter, req *http.Request, region, key string) (Answer, error) {
	r := s.regions[region]
	if r == nil {
		return Answer{}, badRequest{fmt.Errorf("no region %q", region)}
	}
	mode := req.URL.Query().Get("mode")
	if mode == "" {
		mode = s.cfg.Mode
	}
	p, err := ParseMode(mode)
	if err != nil {
		return Answer{}, badRequest{err}
	}
	token, err := ParseToken(req.Header.Get("X-Freshness-Token"))
	if err != nil {
		return Answer{}, badRequest{err}
	}
	if req.Method != http.MethodPut { // GET, and HEAD, which the router sends to the GET route
		return s.Get(req.Context(), r, p, key, token, req.URL.Query().Get("strict") == "1")
	}
	value, err := io.ReadAll(http.MaxBytesReader(w, req.Body, maxValue))
	if err != nil {
		return Answer{}, badRequest{err}
	}
	// The write goes on if the client hangs up: its marker and cache delete
	// must follow the commit.
	return s.Put(context.WithoutCancel(req.Context()), r, p, key, string(value), token)
}
