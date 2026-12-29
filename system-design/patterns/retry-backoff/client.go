// An HTTP client that retries with a Policy: it replays the body, keeps one
// request id across attempts, numbers each attempt for the server, records
// metrics and writes one structured log line per attempt and per request.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"sync/atomic"
	"time"
)

// Header names the client sends on every attempt.
const (
	RequestIDHeader      = "X-Request-Id"
	AttemptHeader        = "X-Retry-Attempt"
	IdempotencyKeyHeader = "Idempotency-Key"
)

// ClientMetrics are the client-side counters behind GET /metrics.
type ClientMetrics struct {
	// Attempts counts every try by result: the status code, or an error
	// kind such as connection_reset.
	Attempts *CounterVec
	// Retries counts retries sent, by the reason of the failure retried.
	Retries *CounterVec
	// Requests counts finished calls by outcome: ok, or why the client
	// stopped (max_attempts, deadline, canceled, budget_exhausted, pushback, status_404...).
	Requests *CounterVec
	// Duration is the latency the caller saw, retries and backoff included.
	Duration *Histogram
}

// NewClientMetrics registers the client metrics in r. A non-nil budget is
// also exported as a gauge read at scrape time.
func NewClientMetrics(r *Registry, budget *Budget) *ClientMetrics {
	m := &ClientMetrics{
		Attempts: r.NewCounterVec("retry_client_attempts_total", "Attempts sent by the client, by result (status code or error kind).", "result"),
		Retries:  r.NewCounterVec("retry_client_retries_total", "Retries sent by the client, by the reason of the failure that was retried.", "reason"),
		Requests: r.NewCounterVec("retry_client_requests_total", "Calls finished by the client, by outcome.", "outcome"),
		Duration: r.NewHistogram("retry_client_request_duration_seconds", "Caller-visible latency, retries and backoff included.", nil),
	}
	if budget != nil {
		r.NewGaugeFunc("retry_client_budget_tokens", "Retry tokens left in the client's budget.", nil, func() map[string]float64 {
			return map[string]float64{JoinLabelValues(): budget.Balance()}
		})
	}
	return m
}

// Client sends HTTP requests with retries.
type Client struct {
	HTTP    *http.Client // nil: http.DefaultClient
	Policy  *Policy      // nil: one attempt
	Metrics *ClientMetrics
	Logger  *slog.Logger // nil: no logs
	// IDPrefix starts generated request ids ("req" gives req-000001). The
	// numbers start again in every process, so give each process its own
	// prefix if their logs end up in one place.
	IDPrefix string
	seq      atomic.Uint64
}

// Response is the final answer of a call, with the whole retry history.
type Response struct {
	Status    int
	Header    http.Header
	Body      []byte
	RequestID string
	Result    Result
}

// Do sends method url with body (may be nil) and extra headers, retrying
// as the policy allows. When the last attempt got no HTTP answer, Do returns
// its transport error and Status 0, whatever earlier attempts got; an HTTP
// error status is not an error.
// policy overrides c.Policy when not nil.
func (c *Client) Do(ctx context.Context, policy *Policy, method, url string, body []byte, header http.Header) (Response, error) {
	if policy == nil {
		policy = c.Policy
	}
	if policy == nil {
		policy = &Policy{MaxAttempts: 1}
	}
	hc := c.HTTP
	if hc == nil {
		hc = http.DefaultClient
	}
	id := header.Get(RequestIDHeader)
	if id == "" {
		prefix := c.IDPrefix
		if prefix == "" {
			prefix = "req"
		}
		id = fmt.Sprintf("%s-%06d", prefix, c.seq.Add(1))
	}
	idempotent := Idempotent(method, header.Get(IdempotencyKeyHeader))
	var last Response
	last.RequestID = id
	code, retried := 0, "" // status of the current attempt (0: none), reason of the last failure
	start := time.Now()
	res := policy.do(ctx, idempotent, func(ctx context.Context, attempt int) Attempt {
		req, err := http.NewRequestWithContext(ctx, method, url, bytes.NewReader(body))
		if err != nil {
			return Attempt{Err: err}
		}
		for k, vs := range header {
			req.Header[k] = append([]string(nil), vs...)
		}
		req.Header.Set(RequestIDHeader, id)
		req.Header.Set(AttemptHeader, strconv.Itoa(attempt))
		resp, err := hc.Do(req)
		if err != nil {
			return Attempt{Err: err}
		}
		data, err := io.ReadAll(resp.Body)
		resp.Body.Close()
		if err != nil {
			return Attempt{Err: err}
		}
		code = resp.StatusCode
		last.Status, last.Header, last.Body = resp.StatusCode, resp.Header, data
		return Attempt{Status: resp.StatusCode, Header: resp.Header}
	}, func(attempt int, v Verdict, d Decision) {
		c.recordAttempt(id, attempt, code, retried, v, d)
		code, retried = 0, v.Reason
	})
	last.Result = res
	c.recordCall(id, method, url, res, time.Since(start))
	if res.Last.Err != nil {
		last.Status, last.Header, last.Body = 0, nil, nil
		return last, res.Last.Err
	}
	return last, nil
}

// recordAttempt counts and logs one attempt right after it ended. retried is
// the reason of the failure this attempt was a retry of.
func (c *Client) recordAttempt(id string, attempt, code int, retried string, v Verdict, d Decision) {
	result := v.Reason // an error kind such as connection_reset
	switch {
	case code != 0:
		result = strconv.Itoa(code)
	case v.Cause != "":
		result = v.Cause
	}
	if m := c.Metrics; m != nil {
		if attempt > 1 {
			m.Retries.Inc(retried)
		}
		m.Attempts.Inc(result)
	}
	if c.Logger == nil {
		return
	}
	attrs := []any{"request_id", id, "attempt", attempt, "result", result, "verdict", v.Reason, "will_retry", d.Retry}
	if d.Retry {
		attrs = append(attrs, "backoff_ms", float64(d.Delay.Microseconds())/1000)
	}
	c.Logger.Info("attempt", attrs...)
}

// recordCall counts and logs the finished call.
func (c *Client) recordCall(id, method, url string, res Result, took time.Duration) {
	if m := c.Metrics; m != nil {
		m.Requests.Inc(res.StopReason)
		m.Duration.Observe(took.Seconds())
	}
	if c.Logger == nil {
		return
	}
	level := slog.LevelInfo
	if res.StopReason != StopOK {
		level = slog.LevelWarn
	}
	c.Logger.Log(context.Background(), level, "request", "request_id", id, "method", method, "url", url,
		"attempts", res.Attempts, "outcome", res.StopReason, "duration_ms", float64(took.Microseconds())/1000)
}
