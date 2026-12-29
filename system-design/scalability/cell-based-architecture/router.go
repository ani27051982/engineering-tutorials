// The cell router: the only public door, and the API gateway of the system.
// It is thin on purpose, because it is one of the few things that all cells
// share. For each request it checks the login, takes the customer from the
// token, limits the customer's rate, looks up the cell in its own memory,
// signs the call and passes it on. It knows nothing about orders, it calls
// nothing but the customer's cell, and it never sends a request to another
// cell when that one is down: the data is not there.
//
// Two answers of a cell make it act by itself:
//
//	moved   the map is old: believe the cell and try the next one
//	paused  the customer is being switched: hold the request for a moment
//
// Author: Animesh Kumar Dubey

package cells

import (
	"bytes"
	"context"
	"encoding/hex"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// RouterConfig sets the limits of a router. Zero values get the defaults
// shown.
type RouterConfig struct {
	Rate     float64       // requests per second and customer (100)
	Burst    float64       // and at once (200)
	Timeout  time.Duration // of one call to a cell (2 s)
	Hold     time.Duration // longest wait for a customer that is being switched (5 s); longer than a mover's lease
	HoldStep time.Duration // between two tries while waiting (10 ms)
	MaxHeld  int           // requests that may wait at the same time (1,000)
	Poll     time.Duration // between two looks for a new map (1 s)
	Failures int           // in a row, to open a cell's breaker (5)
	OpenFor  time.Duration // before the breaker tries again (1 s)
}

func orDefault[T comparable](v, fallback T) T {
	var zero T
	if v == zero {
		return fallback
	}
	return v
}

func (c RouterConfig) withDefaults() RouterConfig {
	return RouterConfig{orDefault(c.Rate, 100), orDefault(c.Burst, 200), orDefault(c.Timeout, 2*time.Second), orDefault(c.Hold, 5*time.Second),
		orDefault(c.HoldStep, 10*time.Millisecond), orDefault(c.MaxHeld, 1000), orDefault(c.Poll, time.Second),
		orDefault(c.Failures, 5), orDefault(c.OpenFor, time.Second)}
}

// Router is the public HTTP handler. It is safe for concurrent use. Any
// number of routers can run next to each other; they share nothing.
type Router struct {
	cfg    RouterConfig
	clock  Clock
	net    http.RoundTripper
	logins *Logins
	hop    signer
	store  caller // for the map only
	Maps   *MapCache
	limit  *limiter
	log    *slog.Logger
	newID  func() string

	mu       sync.Mutex
	breakers map[string]*breaker

	refreshing atomic.Bool
	refreshed  atomic.Uint64 // refreshes that have ended
	held       atomic.Int64
	next       atomic.Uint64 // server to start with
	stats      *requestStats
}

func requestID() string { return hex.EncodeToString(randomBytes(8)) }

// Refresh asks the map store for a newer map. Many requests may want one at
// the same moment. One of them asks and the others wait for the result. A
// refresh that was on its way already does not count, because its map may be
// from before the change that the caller is looking for. That is why the
// second one to end is good enough and the first is not.
func (r *Router) Refresh(ctx context.Context) error {
	enough := r.refreshed.Load() + 2
	for !r.refreshing.CompareAndSwap(false, true) {
		if err := r.clock.Sleep(ctx, time.Millisecond); err != nil {
			return err
		}
		if r.refreshed.Load() >= enough {
			return nil
		}
	}
	defer func() {
		r.refreshed.Add(1)
		r.refreshing.Store(false)
	}()
	have := r.Maps.Status()
	text, err := controlCall[[]byte](ctx, r.store, "map", storeCall{Generation: have.Generation, After: have.Version})
	switch {
	case err != nil:
	case len(text) > 0:
		err = r.Maps.Offer(text)
	default:
		err = r.Maps.save() // if the disk was full the last time
	}
	r.stats.refresh(err)
	switch {
	case errors.Is(err, errNotSaved):
		r.log.Warn("the new map is in use, but a restart would not find it", "version", r.Maps.Status().Version, "error", err)
	case err != nil:
		r.log.Warn("no new map, going on with the last one", "version", have.Version, "error", err)
	}
	return err
}

// poll keeps the map fresh until ctx ends.
func (r *Router) poll(ctx context.Context) {
	_ = r.Refresh(ctx) // it is in the log; the copy on disk serves
	every(ctx, r.clock, r.cfg.Poll, func() { _ = r.Refresh(ctx) })
}

func (r *Router) breaker(cell string) *breaker {
	r.mu.Lock()
	defer r.mu.Unlock()
	b := r.breakers[cell]
	if b == nil {
		b = &breaker{clock: r.clock, failures: r.cfg.Failures, openFor: r.cfg.OpenFor}
		r.breakers[cell] = b
	}
	return b
}

// openBreakers lists the cells that this router does not ask at the moment.
func (r *Router) openBreakers() map[string]bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := map[string]bool{}
	for cell, b := range r.breakers {
		out[cell] = b.isOpen()
	}
	return out
}

// answer is what goes back to the client.
type answer struct {
	status int
	kind   string // content type
	body   []byte
	cell   string // that gave the answer or should have
	reason string // for the log and the metrics, if a cell has refused
}

// ServeHTTP handles one public request.
func (r *Router) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	switch req.URL.Path {
	case "/health":
		r.health(w)
		return
	case "/metrics":
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		r.WriteMetrics(w)
		return
	}
	start, id := r.clock.Now(), r.newID()
	customer, out, err := r.route(w, req, id)
	status, reason := out.status, out.reason
	if err != nil {
		status, reason = ReasonOf(err).Status, ReasonOf(err).Reason
	}
	// Count and log first: whoever has the answer may look at the metrics.
	took := r.clock.Now().Sub(start)
	r.stats.add(orDefault(out.cell, "none"), status, reason, took)
	r.log.Info("request", "request_id", id, "customer", customer, "cell", out.cell, "method", req.Method, "path", req.URL.Path, "status", status,
		"reason", reason, "ms", float64(took.Microseconds())/1000, "error", err)
	w.Header().Set(headerRequestID, id)
	if err != nil {
		writeError(w, publicError(err), id)
		return
	}
	w.Header().Set("Content-Type", out.kind)
	w.WriteHeader(out.status)
	_, _ = w.Write(out.body) // the client is gone; there is nobody to tell
}

// publicError hides what is nobody's business outside: where a cell runs and
// how calls between the parts fail.
func publicError(err error) error {
	switch e := ReasonOf(err); e {
	case ErrBadRequest, ErrTooLarge:
		return err
	default:
		return e
	}
}

// health says whether this router can do its work. It does not depend on the
// map store or on any cell: a load balancer that takes out every router
// because one cell is down would turn a small failure into a complete one.
func (r *Router) health(w http.ResponseWriter) {
	s := r.Maps.Status()
	status, text := http.StatusOK, "ok"
	if s.Version == 0 {
		status, text = http.StatusServiceUnavailable, "no map"
	}
	writeJSON(w, status, map[string]any{"status": text, "map": s})
}

func (r *Router) route(w http.ResponseWriter, req *http.Request, id string) (customer string, out answer, err error) {
	token, _ := strings.CutPrefix(req.Header.Get("Authorization"), "Bearer ")
	// The customer comes from the signed token and from nowhere else.
	if customer, err = r.logins.Open(token); err != nil {
		return "", out, err
	}
	if !r.limit.allow(customer) {
		return customer, out, ErrRateLimited
	}
	body, err := readBody(w, req, maxOrder)
	if err != nil {
		return customer, out, err
	}
	if !strings.HasPrefix(req.URL.Path, "/v1/") {
		return customer, out, ErrNotFound
	}
	out, err = r.forward(req, body, customer, id)
	return customer, out, err
}

// forward finds the cell and passes the request on until there is an answer
// for the client.
func (r *Router) forward(req *http.Request, body []byte, customer, id string) (out answer, err error) {
	ctx, start := req.Context(), r.clock.Now()
	refreshed, holding := false, false
	defer func() {
		if holding {
			r.held.Add(-1)
		}
	}()
	for {
		e, urls, err := r.Maps.Lookup(customer)
		if err != nil {
			// Perhaps the customer is new. Look once, and only once.
			if refreshed {
				return out, err
			}
			refreshed = true
			_ = r.Refresh(ctx)
			continue
		}
		out, err = r.ask(ctx, req, body, customer, id, e, urls)
		out.cell = e.Cell
		var moved *movedError
		switch {
		case errors.As(err, &moved) && !refreshed:
			refreshed = true
			r.stats.moved()
			// The cell has said where the customer is now. That brings this one
			// line of the map up to date without the map store, which may be
			// down; the rest comes with the next look for a new map.
			if !r.Maps.Learn(customer, Entry{moved.to, moved.epoch}) {
				_ = r.Refresh(ctx)
			}
			continue
		case !errors.Is(err, ErrMoved) && !errors.Is(err, ErrPaused):
			return out, err
		}
		if moved != nil {
			r.Maps.Learn(customer, Entry{moved.to, moved.epoch}) // it moved twice in a short time
		}
		if !holding {
			holding = true
			if r.held.Add(1) > int64(r.cfg.MaxHeld) {
				return out, ErrPaused
			}
		}
		if r.clock.Now().Sub(start) >= r.cfg.Hold {
			return out, ErrPaused
		}
		if err := r.clock.Sleep(ctx, r.cfg.HoldStep); err != nil {
			return out, err
		}
		_ = r.Refresh(ctx)
	}
}

// ask sends the request to the customer's cell, once. Only a server that
// does not take the connection is passed over for the next one. A
// connection that breaks later may mean that this very request has killed
// the server. Sending it to the next one would kill that one too.
func (r *Router) ask(ctx context.Context, req *http.Request, body []byte, customer, id string, e Entry, urls []string) (out answer, err error) {
	b := r.breaker(e.Cell)
	turn, ok := b.allow()
	if !ok {
		return out, ErrCellDown
	}
	limited, cancel := r.clock.WithTimeout(ctx, r.cfg.Timeout)
	defer cancel()
	first := r.next.Add(1)
	err = ErrUnreachable
	for i := 0; i < len(urls) && neverSent(err); i++ {
		out, err = r.call(limited, req, body, customer, id, e, urls[(first+uint64(i))%uint64(len(urls))])
	}
	switch {
	case ctx.Err() != nil:
		b.done(turn, false, false) // the client has gone; that says nothing about the cell
		return out, ErrDeadline
	case neverSent(err):
		b.done(turn, false, true)
		return out, fmt.Errorf("%w: %v", ErrCellDown, err)
	case errors.Is(err, context.DeadlineExceeded):
		b.done(turn, false, true)
		return out, ErrDeadline
	default:
		// Also a broken connection: one server has stopped, and the cell has
		// others. If all are gone, the next call finds out.
		b.done(turn, true, true)
		return out, err
	}
}

// call sends the request to one server. It builds a new request from what
// was checked, so no header of the client gets through, however it is
// called.
func (r *Router) call(ctx context.Context, req *http.Request, body []byte, customer, id string, e Entry, base string) (out answer, err error) {
	to := base + req.URL.EscapedPath()
	if req.URL.RawQuery != "" {
		to += "?" + req.URL.RawQuery
	}
	method := req.Method
	if method == http.MethodHead {
		// The answer to a HEAD has no body, and "moved" and "paused" are in the
		// body. So the cell is asked for everything, and Go's server leaves the
		// body out on the way to the client.
		method = http.MethodGet
	}
	hop, err := http.NewRequestWithContext(ctx, method, to, bytes.NewReader(body))
	if err != nil {
		// err holds the whole address, and where a cell runs is nobody's business.
		return out, fmt.Errorf("%w: the path or the query cannot be read", ErrBadRequest)
	}
	hop.Header.Set(headerRequestID, id)
	hop.Header.Set(headerCustomer, customer)
	hop.Header.Set(headerEpoch, strconv.FormatUint(e.Epoch, 10))
	hop.Header.Set(headerClientKey, req.Header.Get("Idempotency-Key"))
	r.hop.sign(hop, body, e.Cell)
	status, h, text, err := send(r.net, hop)
	switch {
	case neverSent(err) || errors.Is(err, context.DeadlineExceeded):
		return out, err
	case err != nil:
		return out, fmt.Errorf("%w: %v", ErrBroken, err)
	}
	if status == ErrUnsigned.Status {
		// The cell does not trust this router. That is a mistake in the keys or
		// the clocks and must not look like a problem with the client's login.
		return out, fmt.Errorf("%w: %s refuses the signature", ErrInternal, e.Cell)
	}
	out = answer{status: status, kind: h.Get("Content-Type"), body: text}
	if status == ErrMoved.Status || status == ErrPaused.Status {
		if err := refused(text); errors.Is(err, ErrMoved) || errors.Is(err, ErrPaused) {
			return out, err
		}
	}
	if status >= 400 {
		out.reason = ReasonOf(refused(text)).Reason
	}
	return out, nil
}
