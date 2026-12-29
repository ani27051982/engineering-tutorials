// Client is the well-behaved caller of the lesson: a per-attempt timeout
// that is also sent to the server as X-Deadline-Ms, a few retries with
// jittered exponential backoff, a retry budget, client-side adaptive
// throttling, and no retry when the server says it shed the request
// because the deadline cannot be met.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"strconv"
	"sync"
	"time"
)

// Client calls the service. Fields are read-only after the first call.
type Client struct {
	Base       string
	HTTP       *http.Client
	Tenant     string
	Timeout    time.Duration // per attempt, also sent as X-Deadline-Ms unless ctx ends sooner (default 1 s)
	MaxRetries int
	// Backoff is about how long the first retry waits, doubling (default
	// 20 ms). It is used in place of the server's Retry-After.
	Backoff  time.Duration
	Throttle *Throttle    // nil: no client-side throttling
	Budget   *RetryBudget // nil: no retry budget
	Sleep    func(time.Duration)
	Seed     uint64

	once sync.Once
	mu   sync.Mutex
	rng  *rand.Rand
}

// Outcome is the end result of one logical request.
type Outcome struct {
	Status    int    // last HTTP status (0: no answer)
	Attempts  int    // attempts sent to the server
	Statuses  []int  // status of every attempt sent
	Reason    string // X-Shed-Reason of the last answer
	Throttled bool   // the last attempt was refused by the client-side throttle
	Body      []byte
	Err       error
}

func (c *Client) init() {
	c.once.Do(func() {
		if c.HTTP == nil {
			c.HTTP = http.DefaultClient
		}
		if c.Timeout <= 0 {
			c.Timeout = time.Second
		}
		if c.Backoff <= 0 {
			c.Backoff = 20 * time.Millisecond
		}
		if c.Sleep == nil {
			c.Sleep = time.Sleep
		}
		c.rng = rand.New(rand.NewPCG(c.Seed, c.Seed+1))
	})
}

func (c *Client) jitter(d time.Duration) time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	return time.Duration(float64(d) * (0.5 + c.rng.Float64()))
}

// ErrThrottled is returned when the client-side throttle refused the request.
var ErrThrottled = errors.New("throttled by the client (backend overloaded)")

// Do sends method path with body (nil for none). idemKey, if set, is sent
// as Idempotency-Key on every attempt.
func (c *Client) Do(ctx context.Context, method, path string, body []byte, idemKey, requestID string) Outcome {
	c.init()
	var out Outcome
	if c.Budget != nil {
		c.Budget.OnFirstAttempt()
	}
	for attempt := 1; ; attempt++ {
		if c.Throttle != nil && !c.Throttle.Allow() {
			out.Throttled, out.Err = true, ErrThrottled
			return out
		}
		out.Throttled = false
		status, reason, data, err := c.attempt(ctx, method, path, body, idemKey, requestID, attempt)
		out.Attempts++
		out.Status, out.Reason, out.Body, out.Err = status, reason, data, err
		out.Statuses = append(out.Statuses, status)
		overloaded := err != nil || status == http.StatusServiceUnavailable
		if c.Throttle != nil {
			c.Throttle.Done(!overloaded)
		}
		if !overloaded || attempt > c.MaxRetries || ctx.Err() != nil {
			return out
		}
		if reason == string(ReasonDeadline) || reason == string(ReasonCancelled) {
			return out // the server says this request is doomed: a retry would be too
		}
		if c.Budget != nil && !c.Budget.TryRetry() {
			return out
		}
		c.Sleep(c.jitter(c.Backoff << (attempt - 1)))
	}
}

// timeLeft is what this attempt may take, in milliseconds: the timeout, or
// less when the caller's own context ends sooner. It is rounded up, because 0
// would tell the server that the request is already too late.
func (c *Client) timeLeft(ctx context.Context) int64 {
	left := c.Timeout
	if d, ok := ctx.Deadline(); ok {
		left = min(left, time.Until(d))
	}
	return max(1, int64((left+time.Millisecond-1)/time.Millisecond))
}

func (c *Client) attempt(ctx context.Context, method, path string, body []byte, idemKey, requestID string, attempt int) (int, string, []byte, error) {
	actx, cancel := context.WithTimeout(ctx, c.Timeout)
	defer cancel()
	var rd io.Reader
	if body != nil {
		rd = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(actx, method, c.Base+path, rd)
	if err != nil {
		return 0, "", nil, err
	}
	req.Header.Set(HeaderDeadline, strconv.FormatInt(c.timeLeft(ctx), 10))
	req.Header.Set(HeaderAttempt, strconv.Itoa(attempt))
	if c.Tenant != "" {
		req.Header.Set(HeaderTenant, c.Tenant)
	}
	if idemKey != "" {
		req.Header.Set(HeaderIdemKey, idemKey)
	}
	if requestID != "" {
		req.Header.Set(HeaderRequestID, fmt.Sprintf("%s-a%d", requestID, attempt))
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return 0, "", nil, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header.Get(HeaderShedReason), data, err
}
