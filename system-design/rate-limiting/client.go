// Client-side back-off: how a well-behaved client reacts to 429 and to the
// RateLimit-* headers, so rejected clients do not turn into a retry storm.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"errors"
	"math/rand"
	"net/http"
	"strconv"
	"time"
)

// Backoff decides how long to wait before retrying a rejected request.
//
// The rule is "Retry-After as a floor, plus exponential back-off with full
// jitter on top": wait = retryAfter + random[0, min(Cap, Base*2^(attempt-1))).
// The floor stops clients from coming back before the server said they can
// succeed. The jitter matters just as much: if 10,000 rejected clients all
// obey "Retry-After: 1" exactly, they all return in the same millisecond and
// are rejected together again (a synchronised retry storm). Spreading them
// over the next interval turns the spike into a ramp.
type Backoff struct {
	Base time.Duration // first back-off step, for example 100 ms
	Cap  time.Duration // largest jitter range, for example 10 s
	// Rand is a seeded source for tests and simulations. Leave it nil in
	// production: nil uses math/rand's own source, which is seeded randomly
	// and safe for many goroutines. A *rand.Rand is not.
	Rand *rand.Rand
	// NoJitter waits exactly Retry-After. Only for tests: every client that
	// does this comes back at the same moment.
	NoJitter bool
}

// Wait returns the delay before retry number attempt (1 for the first retry).
func (b Backoff) Wait(attempt int, retryAfter time.Duration) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	span := b.Base
	for i := 1; i < attempt && span < b.Cap; i++ {
		span *= 2
	}
	span = min(span, b.Cap)
	jitter := time.Duration(0)
	if !b.NoJitter && span > 0 {
		if b.Rand != nil {
			jitter = time.Duration(b.Rand.Int63n(int64(span)))
		} else {
			jitter = time.Duration(rand.Int63n(int64(span)))
		}
	}
	return max(retryAfter, 0) + jitter
}

// maxServerWait is the longest wait a server's header can order. It also
// keeps huge values from overflowing time.Duration, where they would turn
// into a negative wait: an immediate retry.
const maxServerWait = 24 * time.Hour

// headerSeconds reads a whole, non-negative number of seconds, cut at
// maxServerWait.
func headerSeconds(v string) (time.Duration, bool) {
	s, err := strconv.ParseUint(v, 10, 63)
	if errors.Is(err, strconv.ErrRange) || err == nil && s > uint64(maxServerWait/time.Second) {
		return maxServerWait, true
	}
	return time.Duration(s) * time.Second, err == nil
}

// ParseRetryAfter reads Retry-After as delta seconds or an HTTP date
// (RFC 9110 allows both). A missing or malformed value returns 0, and a
// wait of more than a day counts as one day.
func ParseRetryAfter(h http.Header, now time.Time) time.Duration {
	v := h.Get("Retry-After")
	if v == "" {
		return 0
	}
	if d, ok := headerSeconds(v); ok {
		return d
	}
	if t, err := http.ParseTime(v); err == nil && t.After(now) {
		return min(t.Sub(now), maxServerWait)
	}
	return 0
}

// ProactiveWait is the polite half of the protocol: when a successful
// response says RateLimit-Remaining: 0, the next request would be rejected,
// so wait RateLimit-Reset seconds first instead of spending a request to
// learn that. Returns 0 when there is still quota.
func ProactiveWait(h http.Header) time.Duration {
	rem, err := strconv.Atoi(h.Get("RateLimit-Remaining"))
	if err != nil || rem > 0 {
		return 0
	}
	reset, _ := headerSeconds(h.Get("RateLimit-Reset"))
	return reset
}

// RetryingClient sends a request and retries 429 answers using Backoff.
// Sleep is injected so tests can advance a FakeClock instead of sleeping.
type RetryingClient struct {
	HTTP        *http.Client
	Backoff     Backoff
	MaxAttempts int                 // total tries including the first
	Sleep       func(time.Duration) // time.Sleep in production
	Now         func() time.Time    // for HTTP-date Retry-After values
}

// Get fetches url with the given headers, retrying on 429. It returns the
// last response (body closed) and how many attempts it made.
func (c RetryingClient) Get(url string, header http.Header) (*http.Response, int, error) {
	attempts := max(c.MaxAttempts, 1)
	for i := 1; ; i++ {
		req, err := http.NewRequest(http.MethodGet, url, nil)
		if err != nil {
			return nil, i, err
		}
		for k, vs := range header {
			req.Header[k] = vs
		}
		resp, err := c.HTTP.Do(req)
		if err != nil {
			return nil, i, err
		}
		resp.Body.Close()
		if resp.StatusCode != http.StatusTooManyRequests || i == attempts {
			return resp, i, nil
		}
		now := time.Now()
		if c.Now != nil {
			now = c.Now()
		}
		c.Sleep(c.Backoff.Wait(i, ParseRetryAfter(resp.Header, now)))
	}
}
