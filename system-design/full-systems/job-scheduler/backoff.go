// Retry delays: exponential backoff with jitter. Without jitter every run
// that failed at the same moment (a dependency blip at midnight) retries at
// the same moment too, and the herd comes back on every retry.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"math"
	"math/rand/v2"
	"time"
)

// Jitter modes.
const (
	JitterNone  = "none"  // exactly base * factor^(n-1)
	JitterFull  = "full"  // uniform in [0, that]
	JitterEqual = "equal" // half of it plus uniform in [0, half]
)

// Backoff computes the delay before retry n (n = 1 is the first retry).
type Backoff struct {
	Base   time.Duration
	Max    time.Duration
	Factor float64
	Jitter string
}

// DefaultBackoff: 10 s, 20 s, 40 s ... capped at 10 minutes, full jitter.
var DefaultBackoff = Backoff{Base: 10 * time.Second, Max: 10 * time.Minute, Factor: 2, Jitter: JitterFull}

// Ceiling is the delay before jitter.
func (b Backoff) Ceiling(n int) time.Duration {
	if n < 1 {
		n = 1
	}
	f := b.Factor
	if f <= 1 {
		f = 2
	}
	d := float64(b.Base) * math.Pow(f, float64(n-1))
	if b.Max > 0 && d > float64(b.Max) {
		d = float64(b.Max)
	}
	return time.Duration(d)
}

// Delay returns the jittered delay before retry n.
func (b Backoff) Delay(n int, rnd *rand.Rand) time.Duration {
	c := b.Ceiling(n)
	switch b.Jitter {
	case JitterNone, "":
		return c
	case JitterEqual:
		half := c / 2
		return half + time.Duration(rnd.Int64N(int64(half)+1))
	default:
		return time.Duration(rnd.Int64N(int64(c) + 1))
	}
}
