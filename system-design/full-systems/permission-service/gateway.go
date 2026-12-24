// The API gateway: the only public door. It checks who is calling and what
// that app may do, limits its rate, and forwards the request to the right
// server over a signed HTTP call. See patterns/api-gateway for routing,
// retries, response caching and hot reload at an edge.
//
// Order of the checks: size, login, rate, permission of the app, and only
// then anything that costs work.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"context"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// App is a caller that the gateway knows. Rights live here and not in the
// login token, so taking one away works at once.
type App struct {
	Name    string
	Types   []string // object types it may ask about, write and watch
	Write   bool     // may change tuples
	Explain bool     // may ask for reasons, which name the groups involved
	Lab     bool     // may break things, if the cluster allows that at all
	Rate    float64  // requests per second (1000)
	Burst   float64  // and at once (1000)
}

func (a App) may(typ string) bool {
	for _, t := range a.Types {
		if t == typ {
			return true
		}
	}
	return false
}

// bucket is a token bucket: Rate tokens per second, at most Burst.
type bucket struct {
	left float64
	last time.Time
}

// target is one server behind the gateway.
type target struct {
	url  atomic.Pointer[string]
	down atomic.Int64 // unix nanoseconds until which it is asked last
}

// Gateway is the public HTTP handler. It is safe for concurrent use.
type Gateway struct {
	clock   Clock
	logins  *Logins
	hop     *Hop
	apps    map[string]App
	regions map[string]*Region
	home    string // the main region
	ring    *Ring
	checks  map[string][]*target
	writer  *target
	client  *http.Client
	timeout time.Duration
	log     *slog.Logger
	lab     func(LabRequest) error // nil: off
	metrics func(io.Writer)

	mu      sync.Mutex
	buckets map[string]*bucket

	stats     *requestStats
	failovers atomic.Int64
}

// skipDown is how long a server that did not answer is asked last.
const skipDown = 2 * time.Second

// plan is what the gateway has understood of a request.
type plan struct {
	key   string // object, for the ring; empty: the write server
	main  bool   // must run in the main region
	types []string
	body  any
	wait  time.Duration // extra time a watch may take
}

// Handler returns the public routes.
func (g *Gateway) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		g.metrics(w)
	})
	check := func(main bool) func(App, []byte) (plan, error) {
		return func(app App, body []byte) (plan, error) {
			var q CheckRequest
			err := decode(body, &q)
			if err == nil && (q.Object.Type == "" || q.User.Type == "") {
				err = fmt.Errorf("%w: object and user are needed", ErrBadRequest)
			}
			if err == nil && q.Explain && !app.Explain {
				err = fmt.Errorf("%w: it may not ask for reasons", ErrForbidden)
			}
			return plan{key: q.Object.String(), main: main, types: []string{q.Object.Type}, body: q}, err
		}
	}
	read := func(_ App, body []byte) (plan, error) {
		var q ReadRequest
		err := decode(body, &q)
		if err == nil && q.Object.Type == "" {
			err = fmt.Errorf("%w: object is needed", ErrBadRequest)
		}
		return plan{key: q.Object.String(), types: []string{q.Object.Type}, body: q}, err
	}
	mux.Handle("POST /v1/check", g.route(check(false)))
	mux.Handle("POST /v1/content-check", g.route(check(true)))
	mux.Handle("POST /v1/read", g.route(read))
	mux.Handle("POST /v1/expand", g.route(read))
	mux.Handle("POST /v1/write", g.route(planWrite))
	mux.Handle("POST /v1/watch", g.route(planWatch))
	if g.lab != nil {
		mux.HandleFunc("POST /v1/lab", g.serveLab)
	}
	return mux
}

func planWrite(app App, body []byte) (plan, error) {
	var q WriteRequest
	if !app.Write {
		return plan{}, fmt.Errorf("%w: it may not write", ErrForbidden)
	}
	err := decode(body, &q)
	return plan{main: true, types: q.types(), body: q}, err
}

func planWatch(app App, body []byte) (plan, error) {
	var q WatchRequest
	err := decode(body, &q)
	if len(q.Types) == 0 {
		q.Types = app.Types
	}
	q.WaitMs = max(0, min(q.WaitMs, 10000))
	return plan{main: true, types: q.Types, body: q, wait: time.Duration(q.WaitMs) * time.Millisecond}, err
}

// admit runs the checks that need no work: login and rate.
func (g *Gateway) admit(r *http.Request) (App, error) {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok {
		return App{}, fmt.Errorf("%w: none was sent", ErrLogin)
	}
	name, err := g.logins.Open(token)
	if err != nil {
		return App{}, err
	}
	app, ok := g.apps[name]
	if !ok {
		return App{}, fmt.Errorf("%w: app %q is not registered", ErrLogin, name)
	}
	if !g.take(app) {
		return app, ErrRateLimited
	}
	return app, nil
}

func (g *Gateway) take(app App) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := g.clock.Now()
	b := g.buckets[app.Name]
	if b == nil {
		b = &bucket{left: app.Burst, last: now}
		g.buckets[app.Name] = b
	}
	b.left = math.Min(app.Burst, b.left+now.Sub(b.last).Seconds()*app.Rate)
	b.last = now
	if b.left < 1 {
		return false
	}
	b.left--
	return true
}

// requestID takes the caller's id if it is a plain name, and makes one up
// otherwise: the id ends up in logs and in headers.
func requestID(r *http.Request) string {
	if id := r.Header.Get(HeaderRequestID); validName(id) {
		return id
	}
	return hex.EncodeToString(RandomSecret()[:8])
}

func (g *Gateway) route(understand func(App, []byte) (plan, error)) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start, id, text := time.Now(), requestID(r), ""
		w.Header().Set(HeaderRequestID, id)
		status, app, err := g.serve(w, r, id, understand)
		if err != nil {
			status = Classify(err).Status
			text = err.Error()
			writeError(w, err, id)
		}
		g.stats.add(r.URL.Path, status, time.Since(start))
		// The line names the app, never its token.
		g.log.Info("request", "request_id", id, "app", app.Name, "route", r.URL.Path, "region", g.region(r),
			"status", status, "error", text, "ms", float64(time.Since(start).Microseconds())/1000)
	})
}

// region is the one whose gateway the caller reached. In production that is
// decided by DNS or anycast; the lesson has one gateway and uses a header.
func (g *Gateway) region(r *http.Request) string {
	if name := r.Header.Get("X-Region"); g.regions[name] != nil {
		return name
	}
	return g.home
}

func (g *Gateway) serve(w http.ResponseWriter, r *http.Request, id string, understand func(App, []byte) (plan, error)) (int, App, error) {
	body, err := readBody(w, r)
	if err != nil {
		return 0, App{}, err
	}
	app, err := g.admit(r)
	if err != nil {
		return 0, app, err
	}
	p, err := understand(app, body)
	if err != nil {
		return 0, app, err
	}
	for _, t := range p.types {
		if !app.may(t) {
			return 0, app, fmt.Errorf("%w: it may not use type %q", ErrForbidden, t)
		}
	}
	// Forward what was understood, not the bytes that came in. Then the server
	// behind cannot read the same body in a different way than the gateway,
	// which has just decided on the grounds of what it read.
	body, _ = json.Marshal(p.body) // cannot fail: it has just been read from JSON
	ctx, cancel := g.clock.WithTimeout(r.Context(), g.timeout+p.wait)
	defer cancel()
	region := g.region(r)
	var resp *http.Response
	if !p.main || region == g.home {
		if resp, err = g.forward(ctx, g.order(region, p.key), r.URL.Path, body, app.Name, id); err != nil {
			return 0, app, err
		}
	}
	if resp == nil || resp.StatusCode == errBehind.Status {
		// It has to happen in the main region, or this one does not have the
		// version that the token asks for, or no working store. If the main
		// region cannot be reached either, the answer is a refusal, never an
		// older permission.
		if resp != nil {
			_ = resp.Body.Close()
		}
		if err := g.regions[region].Link.Cross(ctx); err != nil {
			return 0, app, err
		}
		if resp, err = g.forward(ctx, g.order(g.home, p.key), r.URL.Path, body, app.Name, id); err != nil {
			return 0, app, err
		}
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Retry-After"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
	return resp.StatusCode, app, nil
}

// order returns the check servers of a region for key: ring order, but
// servers that did not answer a moment ago go to the end. Without a key it
// is the write server.
func (g *Gateway) order(region, key string) []*target {
	if key == "" {
		return []*target{g.writer}
	}
	now := g.clock.Now().UnixNano()
	var up, down []*target
	for _, i := range g.ring.Order(key) {
		t := g.checks[region][i]
		if t.down.Load() > now {
			down = append(down, t)
		} else {
			up = append(up, t)
		}
	}
	return append(up, down...)
}

// forward sends the call to the first target that answers. Only a target
// that cannot be reached is skipped: a refusal is an answer, and all
// servers of a region share one store, so asking the next one would not
// help. Checks change nothing, so sending one twice is harmless. Writes have
// one target and are never sent twice.
func (g *Gateway) forward(ctx context.Context, targets []*target, path string, body []byte, app, id string) (*http.Response, error) {
	end, _ := ctx.Deadline()
	for i, t := range targets {
		// The address and the path are the program's own, so this cannot fail.
		req, _ := http.NewRequestWithContext(ctx, http.MethodPost, *t.url.Load()+path, bytes.NewReader(body))
		req.Header.Set(HeaderRequestID, id)
		// Every attempt is signed again: a nonce works once, and the time
		// left has become less.
		g.hop.Sign(req, body, app, time.Until(end))
		resp, err := g.client.Do(req)
		if err == nil {
			if i > 0 {
				g.failovers.Add(1)
			}
			return resp, nil
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		t.down.Store(g.clock.Now().Add(skipDown).UnixNano())
	}
	return nil, ErrNoServer
}

// LabRequest breaks or repairs something, for trying the failures by hand.
type LabRequest struct {
	Do     string `json:"do"`
	Region string `json:"region,omitempty"`
	Server int    `json:"server,omitempty"`
}

func (g *Gateway) serveLab(w http.ResponseWriter, r *http.Request) {
	body, err := readBody(w, r)
	var app App
	if err == nil {
		app, err = g.admit(r)
	}
	if err == nil && !app.Lab {
		err = ErrForbidden
	}
	var q LabRequest
	if err == nil {
		err = decode(body, &q)
	}
	if err == nil {
		err = g.lab(q)
	}
	if err != nil {
		writeError(w, err, "")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"done": q.Do})
}
