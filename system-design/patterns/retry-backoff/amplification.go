// Retry amplification: when every layer of a call chain retries, the
// attempts multiply. Three layers that each make 3 attempts send 27
// requests to the bottom service for one user request, exactly when that
// service is failing. CallChain runs such a chain in memory with the real
// Policy, so tests and the golden scenario measure it; LayerHandler in
// server.go is the same thing over real HTTP.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"net/http"
	"strings"
	"time"
)

// Layer is one service in a call chain.
type Layer struct {
	Policy *Policy
	// Pushback: when this layer gives up it tells its caller not to retry
	// (X-Retry-Pushback-Ms: -1), so only the layer next to the failure
	// retries.
	Pushback bool
}

// NoSleep is a Sleep that returns at once, for tests and simulations where
// the waiting itself does not matter.
func NoSleep(context.Context, time.Duration) error { return nil }

// CallChain sends one request through the layers (layers[0] is the one the
// user calls); the last layer calls bottom. Every layer's call is treated
// as idempotent (a GET).
func CallChain(ctx context.Context, layers []Layer, bottom func() Attempt) Attempt {
	return callLayer(ctx, layers, 0, bottom)
}

func callLayer(ctx context.Context, layers []Layer, i int, bottom func() Attempt) Attempt {
	if i == len(layers) {
		return bottom()
	}
	l := layers[i]
	res := l.Policy.Do(ctx, true, func(ctx context.Context, _ int) Attempt {
		return callLayer(ctx, layers, i+1, bottom)
	})
	if res.StopReason == StopOK {
		return Attempt{Status: http.StatusOK}
	}
	if finalAnswer(res) {
		return Attempt{Status: res.Last.Status}
	}
	h := http.Header{}
	if l.Pushback {
		h.Set(PushbackHeader, "-1")
	}
	return Attempt{Status: http.StatusServiceUnavailable, Header: h}
}

// finalAnswer reports whether a call ended with an answer that no retry
// changes (400, 404, 500...). A layer passes it on unchanged: turned into a
// 503 it would look transient, and every layer above would retry it.
func finalAnswer(res Result) bool {
	v := res.Verdicts[len(res.Verdicts)-1]
	return !v.Retry && strings.HasPrefix(v.Reason, "status_")
}
