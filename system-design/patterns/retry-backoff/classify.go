// Which failures are worth retrying, and which are not.
//
// A retry is safe only when repeating the request cannot do harm (the
// method is idempotent, the request carries an Idempotency-Key, or it
// provably never reached the server) and useful only when the failure is
// transient (a reset connection, 429, 502, 503, 504, a per-try timeout).
// A 400 or a 404 fails the same way every time; a 500 is usually a bug that
// a retry repeats. The server can also push back: Retry-After says when to
// come back, and X-Retry-Pushback-Ms: -1 (gRPC's grpc-retry-pushback-ms)
// says "do not retry at all".
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// PushbackHeader is the response header a server uses to tell clients how
// long to wait before retrying (milliseconds), or not to retry (-1).
const PushbackHeader = "X-Retry-Pushback-Ms"

// ErrPerTryTimeout marks an attempt that ran out of its per-try timeout
// while the request as a whole still had time left.
var ErrPerTryTimeout = errors.New("per-try timeout")

// Attempt is the outcome of one try: a status code and headers, or an error.
type Attempt struct {
	Status int
	Header http.Header
	Err    error
}

// Verdict says whether an attempt's failure is retryable, and why.
type Verdict struct {
	Retry      bool
	Reason     string        // a short label, also used as a metric label value
	Cause      string        // the kind of error behind a Reason of not_idempotent ("" for an HTTP status)
	RetryAfter time.Duration // the server asked to wait at least this long (0: no ask)
	Pushback   bool          // the server asked not to retry at all
}

// Idempotent reports whether a request may be sent twice without harm:
// GET, HEAD, OPTIONS, TRACE, PUT and DELETE are idempotent by definition
// (RFC 9110, section 9.2.2); any other method only with an Idempotency-Key
// that the server deduplicates.
func Idempotent(method, idempotencyKey string) bool {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodOptions, http.MethodTrace, http.MethodPut, http.MethodDelete:
		return true
	}
	return idempotencyKey != ""
}

// Classify decides whether attempt a may be retried. idempotent comes from
// Idempotent; now resolves a Retry-After given as an HTTP date.
func Classify(idempotent bool, a Attempt, now time.Time) Verdict {
	if a.Err != nil {
		return classifyError(idempotent, a.Err)
	}
	v := Verdict{Reason: "status_" + strconv.Itoa(a.Status)}
	if a.Status < 400 {
		v.Reason = "ok"
		return v
	}
	if ms, ok := pushback(a.Header); ok {
		if ms < 0 {
			v.Reason, v.Pushback = "pushback", true
			return v
		}
		// Clamped first: a huge value would overflow into a negative wait.
		v.RetryAfter = time.Duration(min(ms, int64(maxDelay/time.Millisecond))) * time.Millisecond
	}
	if d, ok := RetryAfter(a.Header, now); ok && d > v.RetryAfter {
		v.RetryAfter = d
	}
	switch a.Status {
	case http.StatusTooManyRequests:
		// A rate limiter rejects before the handler runs, so even a POST
		// did not happen and may be sent again.
		v.Retry = true
	case http.StatusRequestTimeout, http.StatusBadGateway, http.StatusServiceUnavailable, http.StatusGatewayTimeout:
		// The request may or may not have been processed: only safe to
		// repeat when repeating cannot do harm.
		v.Retry = idempotent
		if !idempotent {
			v.Reason = "not_idempotent"
		}
	default:
		// 400, 401, 403, 404, 409, 422...: the same request fails the same
		// way. 500 and 501: a bug or a missing feature, not a transient fault.
		v.Retry = false
	}
	return v
}

func classifyError(idempotent bool, err error) Verdict {
	switch {
	case errors.Is(err, context.Canceled):
		return Verdict{Reason: "canceled"}
	// The connection was never made, so the request was never sent: safe to
	// retry whatever the method.
	case errors.Is(err, syscall.ECONNREFUSED):
		return Verdict{Retry: true, Reason: "connection_refused"}
	case isDialError(err): // a name that does not resolve, a connect timeout
		return Verdict{Retry: true, Reason: "dial_error"}
	case errors.Is(err, ErrPerTryTimeout):
		return verdictIf(idempotent, "per_try_timeout")
	case errors.Is(err, syscall.ECONNRESET) || errors.Is(err, io.ErrUnexpectedEOF) || errors.Is(err, io.EOF) ||
		strings.Contains(err.Error(), "connection reset"):
		return verdictIf(idempotent, "connection_reset")
	case errors.Is(err, context.DeadlineExceeded):
		return Verdict{Reason: "deadline"}
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return verdictIf(idempotent, "timeout")
	}
	return Verdict{Reason: "error"}
}

func verdictIf(idempotent bool, reason string) Verdict {
	if !idempotent {
		return Verdict{Reason: "not_idempotent", Cause: reason}
	}
	return Verdict{Retry: true, Reason: reason}
}

func isDialError(err error) bool {
	var op *net.OpError
	return errors.As(err, &op) && op.Op == "dial"
}

func pushback(h http.Header) (int64, bool) {
	if h == nil {
		return 0, false
	}
	s := strings.TrimSpace(h.Get(PushbackHeader))
	if s == "" {
		return 0, false
	}
	ms, err := strconv.ParseInt(s, 10, 64)
	if err != nil {
		return -1, true // malformed: the gRPC rule is "treat as do not retry"
	}
	return ms, true
}

// RetryAfter parses a Retry-After header (RFC 9110, section 10.2.3): either
// a number of seconds or an HTTP date. A date in the past means 0.
func RetryAfter(h http.Header, now time.Time) (time.Duration, bool) {
	if h == nil {
		return 0, false
	}
	s := strings.TrimSpace(h.Get("Retry-After"))
	if s == "" {
		return 0, false
	}
	// Out of range, ParseInt returns the largest value: a very long wait.
	if secs, err := strconv.ParseInt(s, 10, 64); err == nil || errors.Is(err, strconv.ErrRange) {
		if secs < 0 {
			return 0, false
		}
		if secs > int64(maxDelay/time.Second) {
			return maxDelay, true
		}
		return time.Duration(secs) * time.Second, true
	}
	if t, err := http.ParseTime(s); err == nil {
		d := t.Sub(now)
		if d < 0 {
			d = 0
		}
		return d, true
	}
	return 0, false
}
