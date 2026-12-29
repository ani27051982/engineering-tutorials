// HTTP middleware that rejects over-limit requests with 429 and rate-limit
// headers, plus request key functions by IP or header.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"context"
	"math"
	"net"
	"net/http"
	"strconv"
	"time"
)

// KeyFunc returns the rate-limit key for a request.
type KeyFunc func(*http.Request) string

// ByIP keys requests by client IP (without the port, so one client's
// parallel connections share a limit).
func ByIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// ByHeader keys requests by a header such as X-API-Key, falling back to
// the client IP for requests without it, so anonymous clients are limited
// too instead of all sharing (or all bypassing) one bucket.
//
// The value is taken as it is. A client that makes up a new key for every
// request gets a new, full bucket every time, so use ByHeader only behind
// something that has already checked the key (authentication), or put a
// ByIP limiter in front of it.
func ByHeader(name string) KeyFunc {
	return func(r *http.Request) string {
		if v := r.Header.Get(name); v != "" {
			return name + ":" + v
		}
		return "ip:" + ByIP(r)
	}
}

// Middleware rejects requests over the limit with 429 Too Many Requests.
//
// Every response carries the IETF RateLimit-Limit, RateLimit-Remaining and
// RateLimit-Reset fields (draft-ietf-httpapi-ratelimit-headers; Reset is in
// delta seconds, rounded up) plus the older X-RateLimit-Limit and
// X-RateLimit-Remaining that many clients still read, so well-behaved
// clients can slow down before they are rejected. Rejections also carry
// Retry-After in whole seconds (RFC 9110), rounded UP: rounding 300 ms down
// to "0" would tell clients to retry immediately, turning the limiter into
// a busy-loop generator.
//
// If the limiter queues (LeakyBucket), an admitted request waits here for
// its Decision.Delay before next runs, and is dropped if the client leaves
// in the meantime.
func Middleware(l Limiter, key KeyFunc, next http.Handler) http.Handler {
	if key == nil {
		key = ByIP
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		d := l.Allow(key(r))
		h := w.Header()
		SetHeaders(h, d)
		if !d.Allowed {
			h.Set("Retry-After", strconv.Itoa(RetryAfterSeconds(d.RetryAfter)))
			http.Error(w, "rate limit exceeded", http.StatusTooManyRequests)
			return
		}
		if q, ok := l.(interface {
			Wait(context.Context, time.Duration) error
		}); ok && d.Delay > 0 {
			if q.Wait(r.Context(), d.Delay) != nil {
				return // the client is gone; its place in the queue is spent
			}
		}
		next.ServeHTTP(w, r)
	})
}

// SetHeaders writes the rate-limit response headers for one decision. It is
// shared by Middleware and the gateway in gateway/, so both speak the same
// dialect. Retry-After is left to the caller because only rejections send it.
func SetHeaders(h http.Header, d Decision) {
	limit, remaining := strconv.Itoa(d.Limit), strconv.Itoa(d.Remaining)
	h.Set("RateLimit-Limit", limit)
	h.Set("RateLimit-Remaining", remaining)
	h.Set("RateLimit-Reset", strconv.Itoa(ResetSeconds(d.Reset)))
	h.Set("X-RateLimit-Limit", limit)
	h.Set("X-RateLimit-Remaining", remaining)
}

// ResetSeconds converts Decision.Reset into the RateLimit-Reset value:
// whole seconds, rounded up, and 0 only when the quota is already full.
func ResetSeconds(d time.Duration) int {
	if d <= 0 {
		return 0
	}
	return int(math.Ceil(d.Seconds()))
}

// RetryAfterSeconds converts a wait into the integer seconds sent in the
// Retry-After header: rounded up, and never less than 1.
func RetryAfterSeconds(d time.Duration) int {
	s := int(math.Ceil(d.Seconds()))
	if s < 1 {
		return 1
	}
	return s
}
