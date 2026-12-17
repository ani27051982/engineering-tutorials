// HTTP middleware that rejects over-limit requests with 429 and rate-limit
// headers, plus request key functions by IP or header.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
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
// Every response carries X-RateLimit-Limit and X-RateLimit-Remaining so
// well-behaved clients can slow down before they are rejected. Rejections
// also carry Retry-After in whole seconds (RFC 9110), rounded UP: rounding
// 300 ms down to "0" would tell clients to retry immediately, turning the
// limiter into a busy-loop generator.
func Middleware(l Limiter, key KeyFunc, next http.Handler) http.Handler {
	if key == nil {
		key = ByIP
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		d := l.Allow(key(r))
		h := w.Header()
		h.Set("X-RateLimit-Limit", strconv.Itoa(d.Limit))
		h.Set("X-RateLimit-Remaining", strconv.Itoa(d.Remaining))
		if !d.Allowed {
			h.Set("Retry-After", strconv.Itoa(RetryAfterSeconds(d.RetryAfter)))
			http.Error(w, "rate limit exceeded", http.StatusTooManyRequests)
			return
		}
		next.ServeHTTP(w, r)
	})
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
