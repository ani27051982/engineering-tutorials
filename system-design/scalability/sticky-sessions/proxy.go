// The sticky reverse proxy. For every request it reads the client address,
// the session id cookie and its own sticky cookie, asks the affinity method
// for a backend, records the choice in the stick table, and forwards the
// request with headers that tell the backend where the session lived before
// and where to replicate it. A refused connection marks the backend down and
// is retried once on the failover node (safe: the backend never saw the
// request). The stick table changes only when the backend has answered that
// it holds the session, and a session moves only while no other request of it
// is under way (see StickTable.Enter). Upgraded connections (WebSocket style)
// go through httputil.ReverseProxy and are recorded in the connection routing
// table.
//
// Proxy routes: GET /metrics, GET /health, GET /admin/nodes,
// POST /admin/drain?node=b2&max=60s, GET /admin/connections,
// POST /push/{user}; everything else is forwarded, except the backends' own
// /internal routes. None of them asks who is calling: Handler is for a
// private address, PublicHandler and AdminHandler split it for the internet.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"path"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

// ProxyConfig configures NewProxy.
type ProxyConfig struct {
	Method Method
	Pool   *Pool // its stick table must be set
	Conns  *ConnTable
	Clock  Clock
	Logger *slog.Logger
	// Transport forwards requests (default: a pooled transport with a 5 s
	// response-header timeout, so a hung backend answers 504).
	Transport http.RoundTripper
	// TrustForwardedFor uses the last X-Forwarded-For address (the one the
	// hop in front appended) as the client address, and only when the
	// request comes from loopback (another proxy on this host). Otherwise any
	// client could pick its IP-hash backend.
	TrustForwardedFor bool
	// Migrate lets backends pull a moved session from its previous owner.
	Migrate bool
	// NewSessionID issues session ids (default: 128 random bits, hex).
	NewSessionID func() string
	// MaxDrain is the default max drain time for /admin/drain (default 60 s).
	MaxDrain time.Duration
	// SecureCookies adds Secure to the cookies (set it behind TLS).
	SecureCookies bool
	// BodyTimeout is how long a request body may take to arrive (default 10 s).
	BodyTimeout time.Duration
}

// ProxyMetrics are the metrics the proxy records.
type ProxyMetrics struct {
	Registry  *Registry
	Requests  *CounterVec   // sticky_requests_total{backend,code}
	Decisions *CounterVec   // sticky_routing_decisions_total{method,reason}
	Rejected  *CounterVec   // sticky_cookie_rejected_total{reason}
	Failovers *CounterVec   // sticky_backend_down_total{backend,cause}
	Retries   *CounterVec   // sticky_retries_total{outcome}
	Moves     *CounterVec   // sticky_session_moves_total{reason}
	Drains    *CounterVec   // sticky_drains_total{reason}
	Duration  *HistogramVec // sticky_request_duration_seconds{backend}
	Upgrades  *CounterVec   // sticky_connections_total{backend}
}

// Proxy is the sticky reverse proxy. Build it with NewProxy.
type Proxy struct {
	cfg       ProxyConfig
	clock     Clock
	pool      *Pool
	conns     *ConnTable
	transport http.RoundTripper
	logger    *slog.Logger
	metrics   *ProxyMetrics
	seq       atomic.Int64
	connSeq   atomic.Int64
}

// randomID returns n random bytes in hex.
func randomID(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// NewProxy builds a proxy.
func NewProxy(cfg ProxyConfig) (*Proxy, error) {
	if cfg.Method == nil || cfg.Pool == nil || cfg.Pool.Sticks == nil {
		return nil, errors.New("sticky: proxy needs a method and a pool with a stick table")
	}
	if cfg.Conns == nil {
		cfg.Conns = NewConnTable()
	}
	if cfg.MaxDrain <= 0 {
		cfg.MaxDrain = 60 * time.Second
	}
	if cfg.BodyTimeout <= 0 {
		cfg.BodyTimeout = 10 * time.Second
	}
	if cfg.NewSessionID == nil {
		cfg.NewSessionID = func() string { return randomID(16) }
	}
	tr := cfg.Transport
	if tr == nil {
		tr = &http.Transport{
			DialContext:           (&net.Dialer{Timeout: time.Second}).DialContext,
			MaxIdleConns:          512,
			MaxIdleConnsPerHost:   128,
			IdleConnTimeout:       90 * time.Second,
			ResponseHeaderTimeout: 5 * time.Second,
		}
	}
	logger := cfg.Logger
	if logger == nil {
		logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	reg := NewRegistry()
	m := &ProxyMetrics{
		Registry:  reg,
		Requests:  reg.NewCounterVec("sticky_requests_total", "Responses by the backend that served them and status code (backend \"none\": the proxy answered).", "backend", "code"),
		Decisions: reg.NewCounterVec("sticky_routing_decisions_total", "Routing decisions by method and reason (round_robin, hash, cookie, new, failover, draining, spill, tampered, expired, malformed, no_backend).", "method", "reason"),
		Rejected:  reg.NewCounterVec("sticky_cookie_rejected_total", "Sticky cookies that failed verification.", "reason"),
		Failovers: reg.NewCounterVec("sticky_backend_down_total", "Backends taken out of rotation.", "backend", "cause"),
		Retries:   reg.NewCounterVec("sticky_retries_total", "Retries after a refused connection.", "outcome"),
		Moves:     reg.NewCounterVec("sticky_session_moves_total", "Requests whose session state lived on another backend before (the backend pulls it).", "reason"),
		Drains:    reg.NewCounterVec("sticky_drains_total", "Finished drains by how they ended (empty or deadline).", "reason"),
		Duration:  reg.NewHistogramVec("sticky_request_duration_seconds", "Latency through the proxy, per backend (without long-lived connections and event streams).", "backend", nil),
		Upgrades:  reg.NewCounterVec("sticky_connections_total", "Long-lived connections opened, per backend.", "backend"),
	}
	p := &Proxy{cfg: cfg, clock: clockOrReal(cfg.Clock), pool: cfg.Pool, conns: cfg.Conns, transport: tr, logger: logger, metrics: m}
	reg.NewGaugeFunc("sticky_backend_inflight", "Requests in flight per backend (the load bounded hashing caps).", []string{"backend"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range p.pool.Snapshot() {
			out[JoinLabelValues(n.ID)] = float64(n.Inflight)
		}
		return out
	})
	reg.NewGaugeFunc("sticky_backend_state", "1 for the current state of each backend.", []string{"backend", "state"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range p.pool.Snapshot() {
			for _, s := range AllStates {
				v := 0.0
				if n.State == s {
					v = 1
				}
				out[JoinLabelValues(n.ID, string(s))] = v
			}
		}
		return out
	})
	reg.NewGaugeFunc("sticky_active_sessions", "Sessions seen within the idle timeout, per backend (stick table).", []string{"backend"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range p.pool.Snapshot() {
			out[JoinLabelValues(n.ID)] = float64(n.ActiveSessions)
		}
		return out
	})
	reg.NewGaugeFunc("sticky_open_connections", "Open long-lived connections per backend (routing table).", []string{"backend"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range p.pool.All() {
			out[JoinLabelValues(n)] = 0
		}
		for n, c := range p.conns.PerNode() {
			out[JoinLabelValues(n)] = float64(c)
		}
		return out
	})
	reg.NewGaugeFunc("sticky_load_cv", "Coefficient of variation of requests served by the current members since start (0 = even).", nil, func() map[string]float64 {
		var loads []float64
		for _, n := range p.pool.Nodes() {
			loads = append(loads, p.servedBy(n))
		}
		return map[string]float64{"": Spread(loads).CV}
	})
	reg.NewGaugeFunc("sticky_stick_table_entries", "Entries in the stick table.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(p.pool.Sticks.Len())}
	})
	return p, nil
}

func (p *Proxy) servedBy(node string) float64 { return p.metrics.Requests.SumWhere(0, node) }

// Metrics returns the proxy's metrics.
func (p *Proxy) Metrics() *ProxyMetrics { return p.metrics }

// Conns returns the connection routing table.
func (p *Proxy) Conns() *ConnTable { return p.conns }

// Handler returns everything on one address: the traffic and the admin
// routes. Whoever reaches it can drain backends and push messages, so it
// belongs on a private address, as in the demo server.
func (p *Proxy) Handler() http.Handler {
	mux := http.NewServeMux()
	p.adminRoutes(mux)
	p.publicRoutes(mux)
	return mux
}

// PublicHandler returns only what clients may use: the traffic and /health.
func (p *Proxy) PublicHandler() http.Handler {
	mux := http.NewServeMux()
	p.publicRoutes(mux)
	return mux
}

// AdminHandler returns only /metrics, /admin and /push, for a private
// address beside PublicHandler.
func (p *Proxy) AdminHandler() http.Handler {
	mux := http.NewServeMux()
	p.adminRoutes(mux)
	return mux
}

// reserved reports whether a path is not for the traffic: the admin routes
// (the backends have a /metrics and a /push of their own) and the backends'
// internal routes, which trust their caller.
func reserved(p string) bool {
	p = path.Clean("/" + p)
	for _, root := range []string{"/internal", "/admin", "/push", "/metrics"} {
		if p == root || strings.HasPrefix(p, root+"/") {
			return true
		}
	}
	return false
}

func (p *Proxy) publicRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		for _, n := range p.pool.Nodes() {
			if p.pool.StateOf(n) == StateUp {
				io.WriteString(w, "ok\n")
				return
			}
		}
		http.Error(w, "no backend up", http.StatusServiceUnavailable)
	})
	mux.HandleFunc("/", p.serve)
}

func (p *Proxy) adminRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		p.metrics.Registry.WritePrometheus(w)
	})
	mux.HandleFunc("GET /admin/nodes", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]any{"method": p.cfg.Method.Name(), "nodes": p.pool.Snapshot()})
	})
	mux.HandleFunc("POST /admin/drain", func(w http.ResponseWriter, r *http.Request) {
		node := r.URL.Query().Get("node")
		max := p.cfg.MaxDrain
		if v := r.URL.Query().Get("max"); v != "" {
			d, err := time.ParseDuration(v)
			if err != nil || d <= 0 {
				http.Error(w, "max must be a duration such as 60s", http.StatusBadRequest)
				return
			}
			max = d
		}
		if err := p.pool.Drain(node, max); err != nil {
			http.Error(w, err.Error(), http.StatusConflict)
			return
		}
		p.logger.Warn("drain started", "backend", node, "max_drain_s", max.Seconds())
		writeJSON(w, http.StatusOK, map[string]any{"node": node, "state": StateDraining, "max_drain_s": max.Seconds()})
	})
	mux.HandleFunc("GET /admin/connections", func(w http.ResponseWriter, r *http.Request) {
		out := map[string][]Conn{}
		for _, n := range p.pool.All() {
			out[n] = p.conns.OnNode(n)
		}
		writeJSON(w, http.StatusOK, out)
	})
	mux.HandleFunc("POST /push/{user}", p.push)
}

// clientIP returns the address the affinity methods see.
func (p *Proxy) clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	if p.cfg.TrustForwardedFor {
		if ip := net.ParseIP(host); ip != nil && ip.IsLoopback() {
			if xff := forwardedFor(r); xff != "" {
				// The last entry is the one our trusted hop appended; the
				// earlier ones were written by the client and can be forged.
				parts := strings.Split(xff, ",")
				last := strings.TrimSpace(parts[len(parts)-1])
				if net.ParseIP(last) != nil {
					return last
				}
			}
		}
	}
	return host
}

// forwardedFor joins all X-Forwarded-For lines in order. A hop may add a line
// of its own instead of extending the client's, so the first line alone can
// be the client's invention.
func forwardedFor(r *http.Request) string {
	return strings.Join(r.Header.Values("X-Forwarded-For"), ", ")
}

type statusWriter struct {
	http.ResponseWriter
	code int
}

func (s *statusWriter) WriteHeader(code int) {
	if s.code == 0 {
		s.code = code
	}
	s.ResponseWriter.WriteHeader(code)
}

func (s *statusWriter) Write(b []byte) (int, error) {
	if s.code == 0 {
		s.code = http.StatusOK
	}
	return s.ResponseWriter.Write(b)
}

// Unwrap lets http.ResponseController reach the real writer.
func (s *statusWriter) Unwrap() http.ResponseWriter { return s.ResponseWriter }

func (p *Proxy) route(req Request) Decision {
	d := p.cfg.Method.Route(req, p.pool, p.clock.Now())
	p.metrics.Decisions.Inc(p.cfg.Method.Name(), d.Reason)
	switch d.Reason {
	case ReasonTampered, ReasonExpired, ReasonMalformed:
		p.metrics.Rejected.Inc(d.Reason)
	}
	return d
}

func (p *Proxy) serve(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	rid := r.Header.Get(HeaderRequestID)
	if rid == "" || len(rid) > 64 {
		rid = fmt.Sprintf("st-%08d", p.seq.Add(1))
	}
	sw := &statusWriter{ResponseWriter: w}
	w = sw
	w.Header().Set(HeaderRequestID, rid)

	if reserved(r.URL.Path) {
		http.NotFound(w, r)
		p.metrics.Requests.Inc("none", strconv.Itoa(http.StatusNotFound))
		return
	}

	sid, newSID := "", false
	if c, err := r.Cookie("sid"); err == nil && validSID(c.Value) {
		sid = c.Value
	} else {
		sid, newSID = p.cfg.NewSessionID(), true
	}
	lb := ""
	if c, err := r.Cookie(CookieName); err == nil {
		lb = c.Value
	}
	req := Request{ClientIP: p.clientIP(r), SessionID: sid, Cookie: lb}
	var d Decision
	served, retried, timed := "none", false, true
	defer func() {
		code := sw.code
		if code == 0 {
			code = http.StatusOK
		}
		p.metrics.Requests.Inc(served, strconv.Itoa(code))
		if timed {
			p.metrics.Duration.With(served).Observe(time.Since(start).Seconds())
		}
		p.logger.Info("request", "request_id", rid, "method", r.Method, "path", r.URL.Path, "client_ip", req.ClientIP,
			"session", ShortHash(sid), "backend", served, "owner", d.Owner, "reason", d.Reason, "retried", retried,
			"status", code, "duration_ms", Round(float64(time.Since(start).Microseconds())/1000, 3))
	}()
	if newSID {
		http.SetCookie(w, &http.Cookie{Name: "sid", Value: sid, Path: "/", HttpOnly: true, Secure: p.cfg.SecureCookies, SameSite: http.SameSiteLaxMode})
	}
	upgrade := headerHasToken(r.Header, "Connection", "upgrade")
	var body []byte
	if !upgrade {
		// The whole body first: a client that breaks off its upload must not
		// have moved its session by then.
		var code int
		var err error
		if body, code, err = p.readBody(w, r); err != nil {
			http.Error(w, err.Error(), code)
			return
		}
	}
	for attempt := 0; ; attempt++ {
		d = p.route(req)
		if d.Node == "" {
			if retried {
				p.metrics.Retries.Inc("no_backend")
			}
			w.Header().Set("Retry-After", "1")
			http.Error(w, "no backend available", http.StatusServiceUnavailable)
			return
		}
		if retried {
			p.metrics.Retries.Inc("retried")
		}
		var down string // a backend that refused the connection
		var err error
		if upgrade {
			var switched bool
			if switched, err = p.upgrade(w, r, d, sid, rid); err == nil {
				served = d.Node
				if switched {
					timed = false // it lasted as long as the client stayed
					if sw.code == 0 {
						sw.code = http.StatusSwitchingProtocols // written on the hijacked connection
					}
				}
				return
			}
			if isRefused(err) {
				down = d.Node
			}
		} else {
			var resp *http.Response
			resp, down, err = p.forward(r, d, sid, rid, body)
			if err == nil && (down == "" || attempt > 0) {
				served = d.Node
				timed = !isEventStream(resp)
				p.reply(w, resp, d)
				return
			}
			if err == nil {
				resp.Body.Close()
			}
		}
		if down != "" {
			// The backend is gone and never saw the request: take it out and
			// retry once where the method now sends this session.
			if p.pool.MarkDown(down) {
				p.metrics.Failovers.Inc(down, "refused")
				p.logger.Warn("backend down", "request_id", rid, "backend", down, "cause", "connection refused")
			}
			if attempt == 0 {
				retried = true
				continue
			}
		} else {
			served = d.Node
		}
		var ne net.Error
		switch {
		case errors.Is(err, ErrSessionBusy):
			served = "none"
			w.Header().Set("Retry-After", "1")
			http.Error(w, "an earlier request of this session is still under way", http.StatusServiceUnavailable)
		case errors.As(err, &ne) && ne.Timeout():
			http.Error(w, "backend "+d.Node+" failed: "+err.Error(), http.StatusGatewayTimeout)
		default:
			http.Error(w, "backend "+d.Node+" failed: "+err.Error(), http.StatusBadGateway)
		}
		return
	}
}

// validSID reports whether a client's session id may be used: letters,
// digits, - and _ only, as the proxy issues them. Backends put the id into
// paths and headers, where "..", a slash or a comma would mean something.
func validSID(s string) bool {
	if s == "" || len(s) > 128 {
		return false
	}
	for _, c := range []byte(s) {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '-' || c == '_') {
			return false
		}
	}
	return true
}

// MaxBody is the largest request body the proxy takes: it holds the body in
// memory so that it can send it again after a refused connection.
const MaxBody = 1 << 20

const (
	busyTimeout  = 5 * time.Second // for earlier requests of the session to finish
	stallTimeout = 2 * time.Second // for the client of a long-lived connection to read
)

func (p *Proxy) readBody(w http.ResponseWriter, r *http.Request) ([]byte, int, error) {
	if r.Body == nil || r.Body == http.NoBody {
		return nil, 0, nil
	}
	rc := http.NewResponseController(w)
	_ = rc.SetReadDeadline(time.Now().Add(p.cfg.BodyTimeout)) // not supported in some tests
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, MaxBody))
	if err != nil {
		var tooLarge *http.MaxBytesError
		if errors.As(err, &tooLarge) {
			return nil, http.StatusRequestEntityTooLarge, fmt.Errorf("a body has at most %d bytes", MaxBody)
		}
		var ne net.Error
		if errors.As(err, &ne) && ne.Timeout() {
			return nil, http.StatusRequestTimeout, errors.New("the body took too long")
		}
		return nil, http.StatusBadRequest, errors.New("cannot read body")
	}
	_ = rc.SetReadDeadline(time.Time{})
	return body, 0, nil
}

// forward sends a request to its backend as one visit of the session. down
// names a backend that refused the connection: the target itself (then err is
// set), or the owner a spilled request needed (then the answer is a 502).
func (p *Proxy) forward(r *http.Request, d Decision, sid, rid string, body []byte) (resp *http.Response, down string, err error) {
	resp, down, late, err := p.visit(r, d, sid, rid, body)
	if late {
		// The backend knows a later owner than this proxy does: another proxy
		// moved the session, or the clock was set back. Nothing was changed
		// there, and the stick table has noted the epoch, so ask once more.
		resp.Body.Close()
		resp, down, _, err = p.visit(r, d, sid, rid, body)
	}
	return resp, down, err
}

// enter starts a visit of the session at the owner that d names.
func (p *Proxy) enter(r *http.Request, d Decision, sid string) (*Visit, error) {
	ctx, cancel := context.WithTimeout(r.Context(), busyTimeout)
	defer cancel()
	return p.pool.Sticks.Enter(ctx, sid, d.Owner, p.pool.Run(d.Owner), p.clock.Now())
}

func (p *Proxy) visit(r *http.Request, d Decision, sid, rid string, body []byte) (resp *http.Response, down string, late bool, err error) {
	v, err := p.enter(r, d, sid)
	if err != nil {
		return nil, "", false, err
	}
	outcome, state, copyAt := Unsure, Stamp{}, ""
	defer func() { v.Leave(outcome, state, d.Secondary, copyAt, p.clock.Now()) }()
	resp, err = p.send(r, d, sid, rid, v, body)
	if err != nil {
		if isRefused(err) {
			outcome, down = NotSent, d.Node
		}
		return nil, down, false, err
	}
	outcome, state, copyAt = learned(resp, v)
	if outcome == NotSent {
		down, late = resp.Header.Get(HeaderOwnerDown), state.Epoch > v.Epoch
	}
	return resp, down, late, nil
}

// learned reads from an answer what the backend did with the session.
func learned(resp *http.Response, v *Visit) (o Outcome, state Stamp, copyAt string) {
	reported := resp.Header.Get(HeaderState)
	state, copyAt, ok := parseState(reported)
	switch {
	case ok:
		return Held, state, copyAt
	case reported == stateNone || resp.StatusCode == http.StatusSwitchingProtocols:
		state.Epoch, _ = strconv.ParseUint(resp.Header.Get(HeaderEpoch), 10, 64)
		return NotSent, state, ""
	case resp.StatusCode < http.StatusInternalServerError:
		// A backend that does not speak this protocol: take the session as
		// being where its requests go.
		return Held, v.Want, ""
	}
	return Unsure, state, ""
}

// stickyHeaders fills in what the backend needs to find the session.
func (p *Proxy) stickyHeaders(h http.Header, d Decision, sid, rid string, l Lookup) {
	h.Set(HeaderRequestID, rid)
	h.Set(HeaderSessionID, sid)
	h.Set(HeaderOwner, d.Owner)
	h.Set(HeaderSecondary, d.Secondary)
	h.Set(HeaderReason, d.Reason)
	// The rest is set only where it applies, never left as the client sent it.
	for name, v := range map[string]string{
		HeaderFrom: l.From, HeaderFromReplica: l.FromReplica, HeaderAlso: strings.Join(l.Also, ","),
		HeaderSecondaryRun: strconv.FormatUint(p.pool.Run(d.Secondary), 10), HeaderEpoch: strconv.FormatUint(l.Epoch, 10),
		HeaderWant: fmt.Sprintf("%d.%d", l.Want.Epoch, l.Want.Version), HeaderExisting: flag01(l.Known), HeaderMigrate: flag01(l.Migrate),
	} {
		if v == "" {
			h.Del(name)
		} else {
			h.Set(name, v)
		}
	}
}

func flag01(b bool) string {
	if b {
		return "1"
	}
	return ""
}

var hopHeaders = []string{"Connection", "Proxy-Connection", "Keep-Alive", "Proxy-Authenticate", "Proxy-Authorization", "Te", "Trailer", "Transfer-Encoding", "Upgrade"}

// proxyOnly are the headers of an answer that no client needs to see.
var proxyOnly = []string{HeaderState, HeaderOwnerDown, HeaderEpoch}

func (p *Proxy) send(r *http.Request, d Decision, sid, rid string, v *Visit, body []byte) (*http.Response, error) {
	base := p.pool.URL(d.Node)
	target, err := url.Parse(base)
	if err != nil || base == "" {
		return nil, fmt.Errorf("no address for %s", d.Node)
	}
	out := r.Clone(r.Context())
	out.RequestURI = ""
	out.URL.Scheme, out.URL.Host = target.Scheme, target.Host
	out.Host = target.Host
	out.Body = io.NopCloser(strings.NewReader(string(body)))
	out.ContentLength = int64(len(body))
	if len(body) == 0 {
		// A backend that crashes also breaks the idle connections that the
		// transport keeps to it. Without a body the transport can see that a
		// GET is safe to send again on a new connection, and does so. A write
		// is never sent twice: the backend may have carried it out.
		out.Body = http.NoBody
	}
	for _, h := range hopHeaders {
		out.Header.Del(h)
	}
	for _, h := range []string{"Idempotency-Key", "X-Idempotency-Key"} {
		// The transport sends a write again when it sees one of these, but the
		// backend does not look at them. It knows them by this spelling only.
		if vs, ok := out.Header[h]; ok {
			delete(out.Header, h)
			out.Header[strings.ToLower(h)] = vs
		}
	}
	if ip, _, err := net.SplitHostPort(r.RemoteAddr); err == nil {
		if prior := forwardedFor(r); prior != "" {
			out.Header.Set("X-Forwarded-For", prior+", "+ip)
		} else {
			out.Header.Set("X-Forwarded-For", ip)
		}
	}
	l := v.Lookup(p.cfg.Migrate)
	if l.From != "" {
		p.metrics.Moves.Inc(d.Reason)
	}
	p.stickyHeaders(out.Header, d, sid, rid, l)
	p.pool.Acquire(d.Node)
	resp, err := p.transport.RoundTrip(out)
	if err != nil || resp.ContentLength >= 0 {
		p.pool.Release(d.Node)
		return resp, err
	}
	// An answer of unknown length (an event stream, for one) keeps the
	// request in flight until it ends, so a drain sees it.
	resp.Body = &releasingBody{ReadCloser: resp.Body, release: func() { p.pool.Release(d.Node) }}
	return resp, nil
}

// releasingBody calls release once, when the body is closed.
type releasingBody struct {
	io.ReadCloser
	once    sync.Once
	release func()
}

func (b *releasingBody) Close() error {
	defer b.once.Do(b.release)
	return b.ReadCloser.Close()
}

func isEventStream(resp *http.Response) bool {
	return strings.HasPrefix(resp.Header.Get("Content-Type"), "text/event-stream")
}

// CloseIdle drops the kept connections, so the next request to every backend
// opens a new one.
func (p *Proxy) CloseIdle() {
	if t, ok := p.transport.(interface{ CloseIdleConnections() }); ok {
		t.CloseIdleConnections()
	}
}

func (p *Proxy) reply(w http.ResponseWriter, resp *http.Response, d Decision) {
	defer resp.Body.Close()
	for _, h := range hopHeaders {
		resp.Header.Del(h)
	}
	for _, h := range proxyOnly {
		resp.Header.Del(h)
	}
	for k, vs := range resp.Header {
		for _, v := range vs {
			w.Header().Add(k, v)
		}
	}
	w.Header().Set(HeaderBackend, d.Node)
	w.Header().Set(HeaderReason, d.Reason)
	if d.SetCookie != "" {
		http.SetCookie(w, &http.Cookie{Name: CookieName, Value: d.SetCookie, Path: "/", HttpOnly: true, Secure: p.cfg.SecureCookies, SameSite: http.SameSiteLaxMode})
	}
	w.WriteHeader(resp.StatusCode)
	var out io.Writer = w
	if resp.ContentLength < 0 {
		out = flushWriter{w, http.NewResponseController(w)} // the client may be waiting for this piece
	}
	if _, err := io.Copy(out, resp.Body); err != nil {
		// The backend broke off, or the client left. Ending normally would
		// make half an answer look like a whole one, so cut the connection.
		panic(http.ErrAbortHandler)
	}
}

type flushWriter struct {
	w  io.Writer
	rc *http.ResponseController
}

func (f flushWriter) Write(b []byte) (int, error) {
	n, err := f.w.Write(b)
	if err == nil {
		_ = f.rc.Flush()
	}
	return n, err
}

// upgrade proxies a long-lived connection and keeps it in the routing table
// while it is open. It reports whether the backend switched protocols. With
// an error nothing has been sent to the client yet. Opening a connection does
// not use the session's state, so it does not move the session either. The
// backend may also ignore the wish to upgrade and answer like any other
// request (curl --http2 asks for one on every request), so until the answer is
// there this is a visit of the session like any other.
func (p *Proxy) upgrade(w http.ResponseWriter, r *http.Request, d Decision, sid, rid string) (switched bool, failed error) {
	target, err := url.Parse(p.pool.URL(d.Node))
	if err != nil {
		return false, err
	}
	v, err := p.enter(r, d, sid)
	if err != nil {
		return false, err
	}
	left := false
	leave := func(o Outcome, state Stamp, copyAt string) {
		if !left {
			left = true
			v.Leave(o, state, d.Secondary, copyAt, p.clock.Now())
		}
	}
	defer leave(Unsure, Stamp{}, "")
	user := r.URL.Query().Get("user")
	id := fmt.Sprintf("conn-%06d", p.connSeq.Add(1))
	rp := &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(target)
			pr.SetXForwarded()
			p.stickyHeaders(pr.Out.Header, d, sid, rid, v.Lookup(p.cfg.Migrate))
		},
		ModifyResponse: func(resp *http.Response) error {
			leave(learned(resp, v))
			for _, h := range proxyOnly {
				resp.Header.Del(h)
			}
			resp.Header.Set(HeaderBackend, d.Node)
			resp.Header.Set(HeaderReason, d.Reason)
			if d.SetCookie != "" {
				resp.Header.Add("Set-Cookie", (&http.Cookie{Name: CookieName, Value: d.SetCookie, Path: "/", HttpOnly: true, Secure: p.cfg.SecureCookies, SameSite: http.SameSiteLaxMode}).String())
			}
			if resp.StatusCode == http.StatusSwitchingProtocols {
				switched = true
				p.pool.Sticks.Seen(sid, d.Owner, p.clock.Now())
				p.conns.Add(Conn{ID: id, User: user, Node: d.Node, Since: p.clock.Now()})
				p.metrics.Upgrades.Inc(d.Node)
			}
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if failed = err; isRefused(err) {
				leave(NotSent, Stamp{}, "")
			}
		},
		Transport: p.transport,
	}
	p.pool.Acquire(d.Node)
	defer p.pool.Release(d.Node)
	defer p.conns.Remove(id)
	rp.ServeHTTP(patientWriter{w}, r)
	return switched, failed
}

// patientWriter hands out the client's connection so that one that takes
// nothing for stallTimeout is closed. Otherwise a client that stopped reading
// would hold its connection long after the backend closed the other side.
type patientWriter struct{ http.ResponseWriter }

func (p patientWriter) Unwrap() http.ResponseWriter { return p.ResponseWriter }

func (p patientWriter) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	conn, brw, err := http.NewResponseController(p.ResponseWriter).Hijack()
	if err != nil {
		return nil, nil, err
	}
	return patientConn{conn}, brw, nil
}

type patientConn struct{ net.Conn }

func (c patientConn) Write(b []byte) (int, error) {
	_ = c.SetWriteDeadline(time.Now().Add(stallTimeout))
	return c.Conn.Write(b)
}

// push delivers a message to the backend holding the user's connection: the
// reason a routing table for long-lived connections exists.
func (p *Proxy) push(w http.ResponseWriter, r *http.Request) {
	user := r.PathValue("user")
	conns := p.conns.Lookup(user)
	if len(conns) == 0 {
		http.Error(w, "no open connection for "+user, http.StatusNotFound)
		return
	}
	msg, code, err := readPush(r.Body)
	if err != nil {
		http.Error(w, err.Error(), code)
		return
	}
	delivered := map[string]int{} // connections that took it, per backend
	seen := map[string]bool{}
	for _, c := range conns {
		if seen[c.Node] {
			continue
		}
		seen[c.Node] = true
		req, _ := http.NewRequestWithContext(r.Context(), http.MethodPost, p.pool.URL(c.Node)+"/push/"+url.PathEscape(user), strings.NewReader(msg))
		resp, err := p.transport.RoundTrip(req)
		if err != nil {
			continue
		}
		var res pushResult
		if resp.StatusCode == http.StatusOK && json.NewDecoder(resp.Body).Decode(&res) == nil && res.Delivered > 0 {
			delivered[c.Node] = res.Delivered
		}
		resp.Body.Close()
	}
	if len(delivered) == 0 {
		http.Error(w, "no connection of "+user+" took the message", http.StatusBadGateway)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"user": user, "delivered_via": delivered})
}

// CheckHealth runs one round of active health checks (GET /health on every
// member: a failure takes an up node down, a success brings a down node
// back) and finishes drains; a finished drain closes the node's long-lived
// connections. The server calls it every second; tests call it directly.
func (p *Proxy) CheckHealth(ctx context.Context) []DrainEvent {
	client := &http.Client{Transport: p.transport, Timeout: time.Second}
	for _, n := range p.pool.Nodes() {
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, p.pool.URL(n)+"/health", nil)
		resp, err := client.Do(req)
		ok := err == nil && resp.StatusCode == http.StatusOK
		if resp != nil {
			if ok {
				p.pool.SawInstance(n, resp.Header.Get(HeaderInstance))
			}
			io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
		}
		switch {
		case !ok && p.pool.MarkDown(n):
			p.metrics.Failovers.Inc(n, "health_check")
			p.logger.Warn("backend down", "backend", n, "cause", "health check")
		case ok && p.pool.MarkUp(n):
			p.logger.Info("backend up", "backend", n)
		}
	}
	events := p.pool.Tick()
	for _, ev := range events {
		p.metrics.Drains.Inc(ev.Reason)
		p.logger.Warn("drain finished", "backend", ev.Node, "reason", ev.Reason, "after_s", ev.AfterS, "sessions_remaining", ev.Remaining)
	}
	// Close the long-lived connections of drained nodes, again in every round
	// until none is left: one failed call must not leave them open for ever.
	for n := range p.conns.PerNode() {
		if p.pool.StateOf(n) != StateDrained {
			continue
		}
		req, _ := http.NewRequestWithContext(ctx, http.MethodPost, p.pool.URL(n)+"/internal/close-connections", nil)
		if resp, err := client.Do(req); err == nil {
			io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
		}
	}
	return events
}

func isRefused(err error) bool {
	if errors.Is(err, syscall.ECONNREFUSED) {
		return true
	}
	var op *net.OpError
	return errors.As(err, &op) && op.Op == "dial"
}
