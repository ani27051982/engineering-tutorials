// Load-balancing HTTP reverse proxy with a pluggable strategy and passive
// health checks, plus client IP extraction for affinity keys. Optional
// advanced parts: outlier detection, active health checks, a dynamic pool
// (slow start and draining), retries with a budget and per-try timeouts,
// Prometheus metrics and structured logs with a request id.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math/rand/v2"
	"net"
	"net/http"
	"net/http/httputil"
	"os"
	"runtime/debug"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// KeyFunc extracts the affinity key from a request (see Strategy.Pick).
type KeyFunc func(*http.Request) string

// ClientIP returns the client's IP address without the port.
//
// The port must be stripped: a browser opens several connections from
// different ephemeral ports, and hashing "ip:port" would scatter one client
// across backends, defeating IP hash.
//
// It deliberately ignores X-Forwarded-For: any client can set that header,
// so trusting it would let a client choose its backend. Only read it when
// this proxy sits behind another proxy you control.
func ClientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// Proxy is a reverse proxy that load-balances over backends with a
// pluggable Strategy and ejects failing backends with PassiveHealth.
//
// Each request: pick an alive backend, count it as active for least
// connections, forward it with httputil.ReverseProxy, and record a success
// or a failure. A transport error (connection refused, timeout), a 5xx
// response and an answer that breaks off in the middle count as failures.
// 4xx does not, because it is the client's fault, not the backend's; nor
// does a client that leaves or a request body that the client did not finish.
//
// With a RetryPolicy, a failed attempt of an idempotent request is retried
// on a different backend while the retry budget allows it. The decision is
// made before any byte of the failed response reaches the client, so the
// client only ever sees the final attempt.
type Proxy struct {
	strategy  Strategy
	health    *PassiveHealth
	outlier   *OutlierDetector
	active    *ActiveHealth
	pool      *Pool
	key       KeyFunc
	retry     *RetryPolicy
	metrics   *ProxyMetrics
	logger    *slog.Logger
	now       Clock
	transport http.RoundTripper

	mu      sync.RWMutex
	proxies map[*Backend]*httputil.ReverseProxy
	order   []*Backend

	bodyTimeout time.Duration
	idPrefix    string // random per process, so ids differ between proxies and restarts
	reqSeq      atomic.Uint64
	rngMu       sync.Mutex
	rng         *rand.Rand
}

// ProxyConfig configures NewProxy. Only Strategy and Backends are needed
// for the basic proxy; every other field switches on an advanced feature.
type ProxyConfig struct {
	// Strategy chooses the backend. Required.
	Strategy Strategy
	// Backends are the upstreams. Each must have a URL.
	Backends []*Backend
	// Health tracks failures. Nil disables ejection.
	Health *PassiveHealth
	// Key extracts the affinity key. Nil means ClientIP.
	Key KeyFunc
	// Transport is used to reach the backends. Nil means
	// http.DefaultTransport. Tests use it to set short timeouts.
	Transport http.RoundTripper

	// BodyTimeout is how long a client may pause while it sends a request
	// body (like nginx's client_body_timeout); after that it gets 408. 0
	// means 30 s, negative means no limit. Without it, clients that never
	// finish their body hold a goroutine, a socket and a buffer each.
	BodyTimeout time.Duration

	// Outlier ejects backends Envoy-style (consecutive 5xx, success rate,
	// failure percentage, max ejection percent). Nil disables it. With
	// Metrics set, NewProxy installs the detector's OnEject callback.
	Outlier *OutlierDetector
	// Active is an active health checker; unhealthy backends get no
	// traffic. The caller runs it (ActiveHealth.Run). Nil disables it.
	Active *ActiveHealth
	// Pool, when set, should be the pool the strategy reads (LeastRequest);
	// the proxy then never sends new requests to draining backends.
	Pool *Pool
	// Retry enables retries. Nil means one attempt per request.
	Retry *RetryPolicy
	// Metrics records Prometheus metrics. Nil disables them.
	Metrics *ProxyMetrics
	// Logger writes one structured line per request. Nil disables logs.
	Logger *slog.Logger
	// Clock measures latency. Nil means time.Now.
	Clock Clock
}

// errRetry is returned by ModifyResponse to discard a failed response that
// will be retried; the ErrorHandler then writes nothing.
var errRetry = errors.New("lb: retrying on another backend")

// errTryTimeout is the cause of a try that PerTryTimeout ended.
var errTryTimeout = errors.New("lb: upstream per-try timeout")

// statusClientClosedRequest is nginx's status for "the client left before
// the answer". Nobody receives it; it keeps such requests apart from 5xx in
// the metrics and the log.
const statusClientClosedRequest = 499

type attemptKey struct{}

// attempt is the per-try state shared between ServeHTTP and the
// ReverseProxy callbacks through the request context. The callbacks run
// synchronously inside ReverseProxy.ServeHTTP, so no lock is needed.
type attempt struct {
	n         int
	requestID string
	canRetry  bool            // attempts left, idempotent, body replayable
	parent    context.Context // the client's context: no retry once it is gone
	timer     *tryTimer       // nil without a per-try timeout
	upload    *clientBody     // the request body, nil when there is none
	answer    *answerBody     // the backend's answer, once its headers were good
	retry     bool            // set by the callbacks: this failure will be retried
	status    int             // status of a failed attempt that was not written
}

func attemptFrom(ctx context.Context) *attempt {
	a, _ := ctx.Value(attemptKey{}).(*attempt)
	return a
}

// NewProxy builds a Proxy.
func NewProxy(cfg ProxyConfig) (*Proxy, error) {
	if cfg.Strategy == nil {
		return nil, errors.New("lb: ProxyConfig.Strategy is required")
	}
	p := &Proxy{
		strategy: cfg.Strategy, health: cfg.Health, key: cfg.Key,
		outlier: cfg.Outlier, active: cfg.Active, pool: cfg.Pool, retry: cfg.Retry,
		metrics: cfg.Metrics, logger: cfg.Logger, now: cfg.Clock, transport: cfg.Transport,
		proxies: map[*Backend]*httputil.ReverseProxy{}, bodyTimeout: cfg.BodyTimeout,
		idPrefix: fmt.Sprintf("lb-%08x-", rand.Uint32()),
	}
	if p.bodyTimeout == 0 {
		p.bodyTimeout = 30 * time.Second
	}
	if p.key == nil {
		p.key = ClientIP
	}
	if p.now == nil {
		p.now = time.Now
	}
	if p.retry != nil {
		if p.retry.MaxAttempts < 1 {
			p.retry.MaxAttempts = 1
		}
		if p.retry.MaxBodyBytes <= 0 {
			p.retry.MaxBodyBytes = 1 << 20
		}
		if p.retry.Sleep == nil {
			p.retry.Sleep = time.Sleep
		}
		p.rng = randomOr(p.retry.Rand)
	}
	for _, b := range cfg.Backends {
		if err := p.AddBackend(b); err != nil {
			return nil, err
		}
	}
	if p.metrics != nil {
		p.metrics.registerBackendGauges(p.Backends, p.alive)
		if p.outlier != nil {
			m, log := p.metrics, p.logger
			p.outlier.OnEject(func(e Ejection) {
				m.Ejections.Inc(e.Backend.Name, e.Reason)
				if log != nil {
					log.Warn("ejected", "backend", e.Backend.Name, "reason", e.Reason, "times", e.Multiple)
				}
			})
		}
	}
	return p, nil
}

// AddBackend makes b reachable by the proxy. Use it with a Pool when
// backends are added at runtime; the strategy decides when b gets traffic.
// Adding b twice does nothing; a different backend with b's name is an error,
// because the hash ring and the metrics tell backends apart by name.
func (p *Proxy) AddBackend(b *Backend) error {
	if b.URL == nil {
		return errors.New("lb: backend " + b.Name + " has no URL")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if _, ok := p.proxies[b]; ok {
		return nil
	}
	for _, x := range p.order {
		if x.Name == b.Name {
			return errors.New("lb: two backends are named " + b.Name)
		}
	}
	p.proxies[b] = p.newReverseProxy(b, p.transport)
	p.order = append(p.order, b)
	return nil
}

// RemoveBackend forgets b everywhere: the proxy, its health trackers and the
// metrics. Call it for every backend that Pool.Reap returns. Otherwise each
// deploy leaves its old backends behind: they show as down in lb_backend_up
// for ever and still count when MaxEjectionPercent is applied. Requests to b
// that are still running (a forced drain) finish undisturbed.
func (p *Proxy) RemoveBackend(b *Backend) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if _, ok := p.proxies[b]; !ok {
		return
	}
	delete(p.proxies, b)
	for i, x := range p.order {
		if x == b {
			p.order = append(p.order[:i], p.order[i+1:]...)
			break
		}
	}
	if p.health != nil {
		p.health.Remove(b)
	}
	if p.outlier != nil {
		p.outlier.Remove(b)
	}
	if p.active != nil {
		p.active.Remove(b)
	}
	if p.metrics != nil {
		p.metrics.Requests.Forget(b.Name)
		p.metrics.Ejections.Forget(b.Name)
	}
}

// ifKnown runs f while b cannot be removed, or not at all when b is gone. A
// late answer from a removed backend must not make the health trackers and
// the metrics remember it again.
func (p *Proxy) ifKnown(b *Backend, f func()) {
	p.mu.RLock()
	defer p.mu.RUnlock()
	if _, ok := p.proxies[b]; ok {
		f()
	}
}

// Backends returns the backends the proxy knows, in the order added.
func (p *Proxy) Backends() []*Backend {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return append([]*Backend(nil), p.order...)
}

// newReverseProxy builds one httputil.ReverseProxy per backend, created
// once and reused: ReverseProxy is safe for concurrent use and reusing it
// keeps the transport's connection pool warm.
func (p *Proxy) newReverseProxy(b *Backend, transport http.RoundTripper) *httputil.ReverseProxy {
	target := b.URL
	return &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(target)
			pr.SetXForwarded() // tell the backend who the real client was
			pr.Out.Header.Set("X-Backend", b.Name)
		},
		Transport: transport,
		ModifyResponse: func(resp *http.Response) error {
			var st *attempt
			if resp.Request != nil {
				st = attemptFrom(resp.Request.Context())
			}
			if st != nil && !st.timer.stop() {
				return errTryTimeout // the timeout fired just before the headers came
			}
			failed := resp.StatusCode >= 500
			p.countTry(b, resp.StatusCode)
			switch {
			case failed:
				p.recordFailure(b)
			case st == nil || resp.StatusCode == http.StatusSwitchingProtocols:
				p.recordSuccess(b)
			default:
				// Good headers are half of a good answer: whether this try
				// was a success is decided when its body has been copied.
				st.answer = &answerBody{ReadCloser: resp.Body}
				resp.Body = st.answer
			}
			if failed && st != nil && p.retry != nil && p.retry.retryOn(resp.StatusCode) && p.mayRetry(st) {
				st.retry, st.status = true, resp.StatusCode
				return errRetry
			}
			resp.Header.Set("X-Served-By", b.Name)
			if st != nil {
				resp.Header.Set("X-Request-Id", st.requestID)
				if p.retry != nil {
					resp.Header.Set("X-Attempts", strconv.Itoa(st.n))
				}
			}
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if errors.Is(err, errRetry) {
				return // the failed response is dropped; ServeHTTP tries again
			}
			st := attemptFrom(r.Context())
			code, text := http.StatusBadGateway, "bad gateway"
			backendFailed := true
			switch {
			case errors.Is(err, errTryTimeout) || errors.Is(context.Cause(r.Context()), errTryTimeout):
				code, text = http.StatusGatewayTimeout, "upstream per-try timeout"
			case st.upload.failure() != nil:
				// Before the next case: a failed read also ends r.Context().
				code, text = badBody(st.upload.failure())
				backendFailed = false
			case st.parent.Err() != nil:
				// The client left or gave up. If that counted against the
				// backend, a few impatient clients would eject healthy ones.
				code, text, backendFailed = statusClientClosedRequest, "client closed request", false
			}
			p.countTry(b, code)
			if backendFailed {
				p.recordFailure(b)
				if p.mayRetry(st) {
					st.retry, st.status = true, code
					return
				}
			}
			if p.retry != nil {
				w.Header().Set("X-Attempts", strconv.Itoa(st.n))
			}
			ownAnswer(w, st.requestID, text, code)
		},
	}
}

// ownAnswer writes an answer that the proxy makes itself. It carries the
// request id like every other answer: these are the ones people ask about.
func ownAnswer(w http.ResponseWriter, id, text string, code int) {
	w.Header().Set("X-Request-Id", id)
	http.Error(w, text, code)
}

// badBody is the answer to a request whose body could not be read.
func badBody(err error) (code int, text string) {
	if errors.Is(err, os.ErrDeadlineExceeded) {
		return http.StatusRequestTimeout, "timeout reading the request body"
	}
	return http.StatusBadRequest, "cannot read request body"
}

// mayRetry decides whether a failed attempt is retried, spending budget.
func (p *Proxy) mayRetry(st *attempt) bool {
	if p.retry == nil || !st.canRetry || st.parent.Err() != nil {
		return false
	}
	if p.retry.Budget != nil && !p.retry.Budget.TryWithdraw() {
		if p.metrics != nil {
			p.metrics.Retries.Inc("budget_exhausted")
		}
		return false
	}
	if p.metrics != nil {
		p.metrics.Retries.Inc("retried")
	}
	return true
}

// countTry counts one try in lb_upstream_requests_total.
func (p *Proxy) countTry(b *Backend, code int) {
	if p.metrics != nil {
		p.ifKnown(b, func() { p.metrics.Requests.Inc(b.Name, strconv.Itoa(code)) })
	}
}

// alive combines every health signal: passive health, outlier detection,
// active checks and pool membership (draining backends get no new work).
func (p *Proxy) alive(b *Backend) (alive bool) {
	p.ifKnown(b, func() { alive = p.healthy(b) })
	return alive
}

func (p *Proxy) healthy(b *Backend) bool {
	if p.health != nil && !p.health.Alive(b) {
		return false
	}
	if p.outlier != nil && !p.outlier.Alive(b) {
		return false
	}
	if p.active != nil && !p.active.Healthy(b) {
		return false
	}
	if p.pool != nil && !p.pool.Admits(b) {
		return false
	}
	return true
}

func (p *Proxy) recordFailure(b *Backend) {
	p.ifKnown(b, func() {
		if p.health != nil && p.health.Failure(b) && p.metrics != nil {
			p.metrics.Ejections.Inc(b.Name, "passive")
		}
		if p.outlier != nil {
			p.outlier.Record(b, false)
		}
	})
}

func (p *Proxy) recordSuccess(b *Backend) {
	p.ifKnown(b, func() {
		if p.health != nil {
			p.health.Success(b)
		}
		if p.outlier != nil {
			p.outlier.Record(b, true)
		}
	})
}

// tryTimer is the per-try timeout: it measures how long a backend keeps the
// proxy waiting. It pauses while the proxy waits for the client to send more
// of the request body, or a slow upload would be charged to the backend. A
// nil tryTimer never fires.
type tryTimer struct {
	d      time.Duration
	cancel context.CancelCauseFunc

	mu      sync.Mutex
	t       *time.Timer
	run     int // which start of the timer may still fire
	stopped bool
	fired   bool
}

func (t *tryTimer) start() {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.stopped || t.fired {
		return
	}
	t.run++
	run := t.run
	t.t = time.AfterFunc(t.d, func() {
		t.mu.Lock()
		defer t.mu.Unlock()
		if run == t.run && !t.stopped {
			t.fired = true
			t.cancel(errTryTimeout)
		}
	})
}

func (t *tryTimer) pause() {
	if t == nil {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	t.run++
	t.t.Stop()
}

// stop ends the timer for good. It returns false if it has already fired.
func (t *tryTimer) stop() bool {
	if t == nil {
		return true
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	t.stopped = true
	t.t.Stop()
	return !t.fired
}

// clientBody is a request body that is still arriving from the client. It
// limits how long the client may pause, and remembers a read error so that a
// client that stops sending is not mistaken for a failing backend.
type clientBody struct {
	io.ReadCloser
	conn    *http.ResponseController
	timeout time.Duration
	timer   *tryTimer // of the try the body is sent with, nil while it is buffered

	mu     sync.Mutex // the transport reads and closes from its own goroutines
	closed bool
	err    atomic.Pointer[error] // not under mu, which a waiting Read holds
}

func (c *clientBody) Read(p []byte) (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return 0, http.ErrBodyReadAfterClose
	}
	c.timer.pause()
	defer c.timer.start()
	c.limit()
	n, err := c.ReadCloser.Read(p)
	switch {
	case err == io.EOF:
		if c.timeout > 0 {
			// The whole body is here, so the client has nothing more to
			// send: lift the limit, however long the backend takes now.
			_ = c.conn.SetReadDeadline(time.Time{})
		}
	case err != nil:
		c.err.Store(&err)
	}
	return n, err
}

// limit gives the client until now + timeout to send more. The deadline is
// left in place after a read, so that a body nobody reads to its end does not
// hold the connection either. (Test recorders have no deadline to set.)
func (c *clientBody) limit() {
	if c.timeout > 0 {
		_ = c.conn.SetReadDeadline(time.Now().Add(c.timeout))
	}
}

func (c *clientBody) Close() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.closed = true
	return c.ReadCloser.Close()
}

func (c *clientBody) failure() error {
	if c == nil || c.err.Load() == nil {
		return nil
	}
	return *c.err.Load()
}

// answerBody notices when the backend's answer breaks off before its end.
type answerBody struct {
	io.ReadCloser
	broken bool
}

func (a *answerBody) Read(p []byte) (int, error) {
	n, err := a.ReadCloser.Read(p)
	if err != nil && err != io.EOF {
		a.broken = true
	}
	return n, err
}

// statusWriter remembers the status code written to the client.
type statusWriter struct {
	http.ResponseWriter
	code int
}

func (s *statusWriter) WriteHeader(code int) {
	// 1xx answers such as 103 Early Hints come before the real one.
	informational := code >= 100 && code < 200 && code != http.StatusSwitchingProtocols
	if s.code == 0 && !informational {
		s.code = code
	}
	s.ResponseWriter.WriteHeader(code)
}

func (s *statusWriter) Write(b []byte) (int, error) {
	if s.code == 0 {
		s.code = http.StatusOK
	}
	return s.ResponseWriter.Write(b)
}

// Unwrap lets http.ResponseController reach Flush on the real writer.
func (s *statusWriter) Unwrap() http.ResponseWriter { return s.ResponseWriter }

func (p *Proxy) proxyFor(b *Backend) (*httputil.ReverseProxy, bool) {
	p.mu.RLock()
	defer p.mu.RUnlock()
	rp, ok := p.proxies[b]
	return rp, ok
}

// maxRequestID is the longest X-Request-Id taken over from a client. The id
// goes into every log line, here and in the backends.
const maxRequestID = 128

// ServeHTTP implements http.Handler.
//
// Without a RetryPolicy the request is not retried on another backend after
// a failure: a POST may already have had side effects. With one, only
// idempotent requests (see Idempotent) whose body fits in MaxBodyBytes are
// retried, each try on a backend not tried before when one is alive.
func (p *Proxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := p.now()
	sw := &statusWriter{ResponseWriter: w}
	id := r.Header.Get("X-Request-Id")
	if id == "" || len(id) > maxRequestID {
		id = fmt.Sprintf("%s%08d", p.idPrefix, p.reqSeq.Add(1))
	}
	backendName, attempts := "", 0
	// Deferred, because ReverseProxy ends a request whose answer broke off
	// with panic(http.ErrAbortHandler), which tells net/http to cut the
	// connection. That panic goes on; the request is counted and logged.
	defer func() {
		reason := recover()
		aborted := reason != nil
		if aborted && reason != http.ErrAbortHandler {
			p.logPanic(id, reason)
			if sw.code == 0 { // nothing sent yet, so the client can still get an answer
				ownAnswer(sw, id, "internal error", http.StatusInternalServerError)
				aborted = false
			}
		}
		p.finish(sw, r, id, backendName, attempts, start, aborted)
		if aborted {
			panic(http.ErrAbortHandler)
		}
	}()
	header := r.Header.Clone()
	header.Set("X-Request-Id", id) // the backend logs the same id: one id across hops

	var upload *clientBody
	if r.Body != nil && r.Body != http.NoBody {
		upload = &clientBody{ReadCloser: r.Body, conn: http.NewResponseController(w), timeout: p.bodyTimeout}
		upload.limit()
	}
	maxAttempts := 1
	var body []byte // the first part of the body, or all of it, for replay
	streamed := upload != nil
	if p.retry != nil {
		if p.retry.Budget != nil {
			p.retry.Budget.Deposit()
		}
		if Idempotent(r) {
			maxAttempts = p.retry.MaxAttempts
			if upload != nil {
				buf, err := io.ReadAll(io.LimitReader(upload, p.retry.MaxBodyBytes+1))
				if err != nil {
					code, text := badBody(err)
					ownAnswer(sw, id, text, code)
					return
				}
				body, streamed = buf, false
				if int64(len(buf)) > p.retry.MaxBodyBytes {
					// Too big to keep a copy: send it once, streaming
					// the part not read yet after the part we hold.
					maxAttempts, streamed = 1, true
				}
			}
		}
	}

	key := p.key(r)
	tried := map[*Backend]bool{}
	var last *attempt
	for n := 1; n <= maxAttempts; n++ {
		notTried := func(b *Backend) bool { return !tried[b] && p.alive(b) }
		b, err := p.strategy.Pick(key, notTried)
		if err != nil && len(tried) > 0 {
			b, err = p.strategy.Pick(key, p.alive) // every alive backend was tried: allow a repeat
		}
		if err != nil {
			if last != nil && last.status != 0 {
				ownAnswer(sw, id, http.StatusText(last.status), last.status)
			} else {
				ownAnswer(sw, id, "no healthy backend", http.StatusServiceUnavailable)
			}
			break
		}
		rp, ok := p.proxyFor(b)
		if !ok {
			if tried[b] {
				ownAnswer(sw, id, "strategy returned an unknown backend", http.StatusInternalServerError)
				break
			}
			// RemoveBackend came between Pick and here. Nothing was sent,
			// so this is not an attempt: pick again.
			tried[b] = true
			n--
			continue
		}
		st := &attempt{n: n, requestID: id, canRetry: n < maxAttempts, parent: r.Context(), upload: upload}
		ctx, cancel := context.WithCancelCause(context.WithValue(r.Context(), attemptKey{}, st))
		if p.retry != nil && p.retry.PerTryTimeout > 0 {
			st.timer = &tryTimer{d: p.retry.PerTryTimeout, cancel: cancel}
		}
		out := r.WithContext(ctx)
		out.Header = header
		switch {
		case streamed:
			upload.timer = st.timer
			out.Body = struct {
				io.Reader
				io.Closer
			}{io.MultiReader(bytes.NewReader(body), upload), upload}
		case body != nil:
			out.Body = io.NopCloser(bytes.NewReader(body))
			out.ContentLength = int64(len(body))
		}
		backendName, attempts = b.Name, n
		p.try(rp, sw, out, b, st, cancel)
		tried[b] = true
		last = st
		if !st.retry {
			break
		}
		if p.retry.BackoffBase > 0 {
			p.rngMu.Lock()
			d := Backoff(n, p.retry.BackoffBase, p.retry.BackoffMax, p.rng)
			p.rngMu.Unlock()
			p.retry.Sleep(d)
		}
	}
}

// try sends one attempt to b. What it takes, it gives back in a defer: when
// an answer breaks off, ReverseProxy leaves with a panic, and a backend whose
// Release was skipped would look busy for ever and never finish draining.
func (p *Proxy) try(rp *httputil.ReverseProxy, w http.ResponseWriter, out *http.Request, b *Backend, st *attempt, cancel context.CancelCauseFunc) {
	b.Acquire()
	st.timer.start()
	defer func() {
		st.timer.stop()
		cancel(nil)
		b.Release()
		switch {
		case st.answer == nil: // the callbacks have recorded this try
		case st.answer.broken && st.parent.Err() == nil:
			p.recordFailure(b)
		default:
			p.recordSuccess(b)
		}
	}()
	rp.ServeHTTP(w, out)
}

// logPanic reports a bug in a KeyFunc, a strategy or the proxy itself. The
// request gets a 500 instead of a cut connection.
func (p *Proxy) logPanic(id string, reason any) {
	logger := p.logger
	if logger == nil {
		logger = slog.Default()
	}
	logger.Error("panic", "request_id", id, "reason", fmt.Sprint(reason), "stack", string(debug.Stack()))
}

// finish records the client-visible outcome: response code, latency and
// one structured log line carrying the request id. aborted means that the
// answer broke off: the client has the status, but not the whole body.
func (p *Proxy) finish(sw *statusWriter, r *http.Request, id, backend string, attempts int, start time.Time, aborted bool) {
	code := sw.code
	if code == 0 {
		code = http.StatusOK
	}
	elapsed := p.now().Sub(start)
	if p.metrics != nil {
		p.metrics.Responses.Inc(strconv.Itoa(code))
		p.metrics.Duration.Observe(elapsed.Seconds())
	}
	if p.logger != nil {
		line := []any{"request_id", id, "method", r.Method, "path", r.URL.Path,
			"backend", backend, "status", code, "attempts", attempts, "duration_ms", float64(elapsed.Microseconds()) / 1000}
		if aborted {
			line = append(line, "aborted", true)
		}
		p.logger.Info("request", line...)
	}
}

// MetricsHandler serves the Prometheus text exposition of the proxy's
// metrics (404 when the proxy has none).
func (p *Proxy) MetricsHandler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if p.metrics == nil {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		p.metrics.Registry.WritePrometheus(w)
	})
}

// Handler returns the proxy with GET /metrics served locally instead of
// being forwarded. Every other path is load-balanced.
//
// It is not an http.ServeMux on purpose: a mux "cleans" paths, so it would
// answer /files//x with a redirect to /files/x and never ask a backend, and
// an object key or a signed URL may well contain "//".
//
// Whoever can reach this handler can read the metrics. When it faces the
// internet, serve the Proxy itself there and MetricsHandler on an internal port.
func (p *Proxy) Handler() http.Handler {
	metrics := p.MetricsHandler()
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/metrics" && (r.Method == http.MethodGet || r.Method == http.MethodHead) {
			metrics.ServeHTTP(w, r)
			return
		}
		p.ServeHTTP(w, r)
	})
}
