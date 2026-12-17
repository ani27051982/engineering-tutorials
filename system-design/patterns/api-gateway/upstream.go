// One upstream service behind the gateway: a pooled HTTP transport, a
// circuit breaker, a bulkhead and a httputil.ReverseProxy, joined by a
// RoundTripper that applies the per-try timeout and retries idempotent
// requests with jittered backoff under a retry budget.
//
// The order inside one attempt is: bulkhead (is there a free slot?), then
// breaker (is the upstream believed healthy?), then the call with its own
// timeout. Retries wrap the attempts, so every attempt is counted by the
// breaker, and an open breaker stops the retries at once.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"net/http/httputil"
	"net/url"
	"strconv"
	"sync/atomic"
	"time"
)

// NewPooledTransport is the transport the gateway uses for one upstream.
// Keep-alive connections are reused across requests, so a request costs
// no TCP (and in production no TLS) handshake. MaxIdleConnsPerHost must be
// close to the expected concurrency per upstream: Go's default of 2 makes
// a busy gateway open and close connections all the time.
func NewPooledTransport(maxIdlePerHost int) *http.Transport {
	return &http.Transport{
		Proxy:               nil, // upstreams are private addresses, never via a proxy
		DialContext:         (&net.Dialer{Timeout: 2 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
		MaxIdleConns:        4 * maxIdlePerHost,
		MaxIdleConnsPerHost: maxIdlePerHost,
		IdleConnTimeout:     90 * time.Second,
	}
}

// Upstream is one service and everything the gateway keeps per service.
// It survives route reloads (same name and URL), so its connection pool
// and breaker state are not lost when routes change.
type Upstream struct {
	Spec     UpstreamSpec
	Target   *url.URL
	Breaker  *Breaker
	Bulkhead *Bulkhead
	base     http.RoundTripper
	proxy    *httputil.ReverseProxy
	g        *Gateway
}

func newUpstream(g *Gateway, spec UpstreamSpec) (*Upstream, error) {
	target, err := url.Parse(spec.URL)
	if err != nil || target.Scheme == "" || target.Host == "" {
		return nil, errors.New("upstream " + spec.Name + ": bad url " + spec.URL)
	}
	u := &Upstream{Spec: spec, Target: target, Breaker: NewBreaker(g.opts.Breaker, g.clock), Bulkhead: NewBulkhead(spec.MaxConcurrent), g: g}
	if g.opts.NewTransport != nil {
		u.base = g.opts.NewTransport(spec)
	} else {
		u.base = NewPooledTransport(256)
	}
	u.Breaker.OnChange(func(t Transition) {
		g.M.BreakerTransitions.Inc(spec.Name, t.To.String())
		g.log.Info("breaker", "instance", g.opts.Instance, "upstream", spec.Name, "from", t.From.String(), "to", t.To.String(), "reason", t.Reason)
	})
	u.proxy = &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			st := statsFrom(pr.In.Context())
			if st != nil && st.upstreamPath != "" {
				pr.Out.URL.Path, pr.Out.URL.RawPath = st.upstreamPath, ""
			}
			pr.SetURL(target)
			pr.SetXForwarded()
			// The upstream trusts the gateway's word on who the client is,
			// so the token itself is not passed on.
			pr.Out.Header.Del("Authorization")
			if st != nil {
				pr.Out.Header.Set("X-Request-Id", st.id)
				if st.client != "" {
					pr.Out.Header.Set("X-Client-Id", st.client)
				}
			}
		},
		Transport:    u,
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) { writeUpstreamError(w, r, err) },
	}
	return u, nil
}

// closeIdle closes idle pooled connections (used when a reload drops or
// replaces this upstream). In-flight requests keep their connections.
func (u *Upstream) closeIdle() {
	if t, ok := u.base.(interface{ CloseIdleConnections() }); ok {
		t.CloseIdleConnections()
	}
}

// errTryTimeout marks a single attempt that ran out of its own time while
// the request as a whole still had budget left (so a retry may help).
var errTryTimeout = errors.New("upstream attempt timed out")

// RoundTrip sends req with retries. It is the ReverseProxy's transport
// and is also used directly by aggregate routes.
func (u *Upstream) RoundTrip(req *http.Request) (*http.Response, error) {
	st := statsFrom(req.Context())
	maxAttempts, tryTimeout, routeName := 1, 30*time.Second, "none"
	if st != nil && st.route != nil {
		tryTimeout, routeName = st.route.TryTimeout(), st.route.Name
		if IsIdempotent(req.Method, req.Header) {
			maxAttempts += st.route.Retries
		}
	}
	u.g.opts.RetryBudget.Deposit()
	cur := req
	for attempt := 1; ; attempt++ {
		resp, err := u.try(cur, tryTimeout)
		if st != nil {
			st.attempts.Add(1)
		}
		retryable := (err != nil && !errors.Is(err, ErrBreakerOpen) && !errors.Is(err, ErrBulkheadFull)) ||
			(resp != nil && RetryableStatus(resp.StatusCode))
		if attempt >= maxAttempts || !retryable || req.Context().Err() != nil {
			return resp, err
		}
		if !u.g.opts.RetryBudget.Withdraw() {
			u.g.M.Retries.Inc(routeName, "budget_exhausted")
			return resp, err
		}
		if resp != nil {
			_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
			resp.Body.Close()
		}
		u.g.M.Retries.Inc(routeName, "retried")
		if serr := u.g.sleep(req.Context(), u.g.backoff.Delay(attempt)); serr != nil {
			return nil, serr
		}
		next := req.Clone(req.Context())
		if req.GetBody != nil {
			body, gerr := req.GetBody()
			if gerr != nil {
				return nil, gerr
			}
			next.Body = body
		}
		cur = next
	}
}

// try makes one attempt.
func (u *Upstream) try(req *http.Request, timeout time.Duration) (*http.Response, error) {
	name := u.Spec.Name
	if !u.Bulkhead.TryAcquire() {
		u.g.M.UpstreamAttempts.Inc(name, "bulkhead_full")
		return nil, ErrBulkheadFull
	}
	if err := u.Breaker.Allow(); err != nil {
		u.Bulkhead.Release()
		u.g.M.UpstreamAttempts.Inc(name, "breaker_open")
		return nil, err
	}
	ctx, cancel := context.WithTimeout(req.Context(), timeout)
	trace := &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) {
		u.g.M.UpstreamConns.Inc(name, strconv.FormatBool(info.Reused))
	}}
	out := req.WithContext(httptrace.WithClientTrace(ctx, trace))
	start := time.Now()
	resp, err := u.base.RoundTrip(out)
	if st := statsFrom(req.Context()); st != nil {
		st.upstreamNanos.Add(int64(time.Since(start)))
	}
	if err != nil {
		cancel()
		u.Bulkhead.Release()
		switch {
		case req.Context().Err() != nil && errors.Is(req.Context().Err(), context.Canceled):
			u.Breaker.Cancel() // the client left; says nothing about the upstream
			u.g.M.UpstreamAttempts.Inc(name, "client_canceled")
			return nil, req.Context().Err()
		case ctx.Err() != nil:
			u.Breaker.Record(false)
			u.g.M.UpstreamAttempts.Inc(name, "timeout")
			if req.Context().Err() != nil {
				return nil, req.Context().Err() // the whole request budget is gone
			}
			return nil, errTryTimeout
		default:
			u.Breaker.Record(false)
			u.g.M.UpstreamAttempts.Inc(name, "transport_error")
			return nil, err
		}
	}
	ok := resp.StatusCode < 500
	u.Breaker.Record(ok)
	if ok {
		u.g.M.UpstreamAttempts.Inc(name, "ok")
	} else {
		u.g.M.UpstreamAttempts.Inc(name, "error_5xx")
	}
	resp.Body = &releasingBody{ReadCloser: resp.Body, release: func() { cancel(); u.Bulkhead.Release() }}
	return resp, nil
}

// releasingBody frees the attempt's timeout and bulkhead slot when the
// response body is closed (that is when the upstream call really ends).
type releasingBody struct {
	io.ReadCloser
	once    atomic.Bool
	release func()
}

func (b *releasingBody) Close() error {
	err := b.ReadCloser.Close()
	if b.once.CompareAndSwap(false, true) {
		b.release()
	}
	return err
}

// errorReason maps an upstream error to a status code and a short reason.
func errorReason(err error) (int, string) {
	switch {
	case errors.Is(err, ErrBreakerOpen):
		return http.StatusServiceUnavailable, "breaker_open"
	case errors.Is(err, ErrBulkheadFull):
		return http.StatusServiceUnavailable, "bulkhead_full"
	case errors.Is(err, context.DeadlineExceeded) || errors.Is(err, errTryTimeout):
		return http.StatusGatewayTimeout, "timeout"
	case errors.Is(err, context.Canceled):
		return 499, "client_closed" // nginx's code: the client went away
	default:
		return http.StatusBadGateway, "upstream_error"
	}
}

func writeUpstreamError(w http.ResponseWriter, r *http.Request, err error) {
	code, reason := errorReason(err)
	if st := statsFrom(r.Context()); st != nil {
		st.setReason(reason)
	}
	writeJSONError(w, code, reason)
}

func writeJSONError(w http.ResponseWriter, code int, reason string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("X-Gateway-Error", reason)
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": reason, "request_id": w.Header().Get("X-Request-Id")})
}
