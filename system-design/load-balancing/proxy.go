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
// or a failure. A transport error (connection refused, timeout) and a 5xx
// response both count as failures; 4xx does not, because it is the client's
// fault, not the backend's.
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

	reqSeq atomic.Uint64
	rngMu  sync.Mutex
	rng    *rand.Rand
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

type attemptKey struct{}

// attempt is the per-try state shared between ServeHTTP and the
// ReverseProxy callbacks through the request context. The callbacks run
// synchronously inside ReverseProxy.ServeHTTP, so no lock is needed.
type attempt struct {
	n         int
	requestID string
	canRetry  bool            // attempts left, idempotent, body replayable
	parent    context.Context // the client's context: no retry once it is gone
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
		proxies: map[*Backend]*httputil.ReverseProxy{},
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
		p.rng = p.retry.Rand
		if p.rng == nil {
			p.rng = rand.New(rand.NewPCG(9, 10))
		}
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
func (p *Proxy) AddBackend(b *Backend) error {
	if b.URL == nil {
		return errors.New("lb: backend " + b.Name + " has no URL")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if _, ok := p.proxies[b]; !ok {
		p.proxies[b] = p.newReverseProxy(b, p.transport)
		p.order = append(p.order, b)
	}
	return nil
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
			failed := resp.StatusCode >= 500
			p.observeAttempt(b, resp.StatusCode, failed)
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
			if st != nil && p.retry != nil && p.retry.PerTryTimeout > 0 && st.parent.Err() == nil &&
				(errors.Is(err, context.DeadlineExceeded) || errors.Is(r.Context().Err(), context.DeadlineExceeded)) {
				code, text = http.StatusGatewayTimeout, "upstream per-try timeout"
			}
			p.observeAttempt(b, code, true)
			if st != nil && p.mayRetry(st) {
				st.retry, st.status = true, code
				return
			}
			if st != nil {
				w.Header().Set("X-Request-Id", st.requestID)
				if p.retry != nil {
					w.Header().Set("X-Attempts", strconv.Itoa(st.n))
				}
			}
			http.Error(w, text, code)
		},
	}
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

// observeAttempt feeds one attempt's outcome to metrics and health.
func (p *Proxy) observeAttempt(b *Backend, code int, failed bool) {
	if p.metrics != nil {
		p.metrics.Requests.Inc(b.Name, strconv.Itoa(code))
	}
	if failed {
		p.recordFailure(b)
	} else {
		p.recordSuccess(b)
	}
}

// alive combines every health signal: passive health, outlier detection,
// active checks and pool membership (draining backends get no new work).
func (p *Proxy) alive(b *Backend) bool {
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
	if p.health != nil && p.health.Failure(b) && p.metrics != nil {
		p.metrics.Ejections.Inc(b.Name, "passive")
	}
	if p.outlier != nil {
		p.outlier.Record(b, false)
	}
}

func (p *Proxy) recordSuccess(b *Backend) {
	if p.health != nil {
		p.health.Success(b)
	}
	if p.outlier != nil {
		p.outlier.Record(b, true)
	}
}

// statusWriter remembers the status code written to the client.
type statusWriter struct {
	http.ResponseWriter
	code int
}

func (s *statusWriter) WriteHeader(code int) {
	if s.code == 0 {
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
	if id == "" {
		id = fmt.Sprintf("lb-%08d", p.reqSeq.Add(1))
	}
	header := r.Header.Clone()
	header.Set("X-Request-Id", id) // the backend logs the same id: one id across hops

	maxAttempts := 1
	var body []byte
	var bodyRest io.Reader
	if p.retry != nil {
		if p.retry.Budget != nil {
			p.retry.Budget.Deposit()
		}
		if Idempotent(r) {
			maxAttempts = p.retry.MaxAttempts
			if r.Body != nil && r.Body != http.NoBody {
				buf, err := io.ReadAll(io.LimitReader(r.Body, p.retry.MaxBodyBytes+1))
				if err != nil {
					http.Error(sw, "cannot read request body", http.StatusBadRequest)
					p.finish(sw, r, id, "", 0, start)
					return
				}
				body = buf
				if int64(len(buf)) > p.retry.MaxBodyBytes {
					// Too big to keep a copy: send it once, streaming
					// the part not read yet after the part we hold.
					maxAttempts, bodyRest = 1, r.Body
				}
			}
		}
	}

	key := p.key(r)
	tried := map[*Backend]bool{}
	var last *attempt
	backendName := ""
	attempts := 0
	for n := 1; n <= maxAttempts; n++ {
		notTried := func(b *Backend) bool { return !tried[b] && p.alive(b) }
		b, err := p.strategy.Pick(key, notTried)
		if err != nil && len(tried) > 0 {
			b, err = p.strategy.Pick(key, p.alive) // every alive backend was tried: allow a repeat
		}
		if err != nil {
			if last != nil && last.status != 0 {
				http.Error(sw, http.StatusText(last.status), last.status)
			} else {
				http.Error(sw, "no healthy backend", http.StatusServiceUnavailable)
			}
			break
		}
		rp, ok := p.proxyFor(b)
		if !ok {
			http.Error(sw, "strategy returned an unknown backend", http.StatusInternalServerError)
			break
		}
		st := &attempt{n: n, requestID: id, canRetry: n < maxAttempts, parent: r.Context()}
		ctx := context.WithValue(r.Context(), attemptKey{}, st)
		cancel := context.CancelFunc(func() {})
		if p.retry != nil && p.retry.PerTryTimeout > 0 {
			ctx, cancel = context.WithTimeout(ctx, p.retry.PerTryTimeout)
		}
		out := r.WithContext(ctx)
		out.Header = header
		if body != nil {
			if bodyRest != nil {
				out.Body = io.NopCloser(io.MultiReader(bytes.NewReader(body), bodyRest))
			} else {
				out.Body = io.NopCloser(bytes.NewReader(body))
				out.ContentLength = int64(len(body))
			}
		}
		backendName, attempts = b.Name, n
		b.Acquire()
		rp.ServeHTTP(sw, out)
		b.Release()
		cancel()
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
	p.finish(sw, r, id, backendName, attempts, start)
}

// finish records the client-visible outcome: response code, latency and
// one structured log line carrying the request id.
func (p *Proxy) finish(sw *statusWriter, r *http.Request, id, backend string, attempts int, start time.Time) {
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
		p.logger.Info("request", "request_id", id, "method", r.Method, "path", r.URL.Path,
			"backend", backend, "status", code, "attempts", attempts, "duration_ms", float64(elapsed.Microseconds())/1000)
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
func (p *Proxy) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.Handle("GET /metrics", p.MetricsHandler())
	mux.Handle("/", p)
	return mux
}
