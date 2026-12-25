// The sticky reverse proxy. For every request it reads the client address,
// the session id cookie and its own sticky cookie, asks the affinity method
// for a backend, records the choice in the stick table, and forwards the
// request with headers that tell the backend where the session lived before
// and where to replicate it. A refused connection marks the backend down and
// is retried once on the failover node (safe: the backend never saw the
// request). Upgraded connections (WebSocket style) go through
// httputil.ReverseProxy and are recorded in the connection routing table.
//
// Proxy routes: GET /metrics, GET /health, GET /admin/nodes,
// POST /admin/drain?node=b2&max=60s, GET /admin/connections,
// POST /push/{user}; everything else is forwarded.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"strconv"
	"strings"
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
	if cfg.NewSessionID == nil {
		cfg.NewSessionID = func() string {
			b := make([]byte, 16)
			_, _ = rand.Read(b)
			return hex.EncodeToString(b)
		}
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
		Decisions: reg.NewCounterVec("sticky_routing_decisions_total", "Routing decisions by method and reason (hash, cookie, new, failover, draining, spill, tampered, expired, malformed).", "method", "reason"),
		Rejected:  reg.NewCounterVec("sticky_cookie_rejected_total", "Sticky cookies that failed verification.", "reason"),
		Failovers: reg.NewCounterVec("sticky_backend_down_total", "Backends taken out of rotation.", "backend", "cause"),
		Retries:   reg.NewCounterVec("sticky_retries_total", "Retries after a refused connection.", "outcome"),
		Moves:     reg.NewCounterVec("sticky_session_moves_total", "Requests whose session state lived on another backend before (the backend pulls it).", "reason"),
		Drains:    reg.NewCounterVec("sticky_drains_total", "Finished drains by how they ended (empty or deadline).", "reason"),
		Duration:  reg.NewHistogramVec("sticky_request_duration_seconds", "Latency through the proxy, per backend.", "backend", nil),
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

// Handler returns the proxy's HTTP handler.
func (p *Proxy) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		p.metrics.Registry.WritePrometheus(w)
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		for _, n := range p.pool.Nodes() {
			if p.pool.StateOf(n) == StateUp {
				io.WriteString(w, "ok\n")
				return
			}
		}
		http.Error(w, "no backend up", http.StatusServiceUnavailable)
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
	mux.HandleFunc("/", p.serve)
	return mux
}

// clientIP returns the address the affinity methods see.
func (p *Proxy) clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	if p.cfg.TrustForwardedFor {
		if ip := net.ParseIP(host); ip != nil && ip.IsLoopback() {
			if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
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

	sid, newSID := "", false
	if c, err := r.Cookie("sid"); err == nil && c.Value != "" && len(c.Value) <= 128 {
		sid = c.Value
	} else {
		sid, newSID = p.cfg.NewSessionID(), true
	}
	lb := ""
	if c, err := r.Cookie(CookieName); err == nil {
		lb = c.Value
	}
	req := Request{ClientIP: p.clientIP(r), SessionID: sid, Cookie: lb}
	d := p.route(req)
	served, retried := "none", false
	defer func() {
		code := sw.code
		if code == 0 {
			code = http.StatusOK
		}
		p.metrics.Requests.Inc(served, strconv.Itoa(code))
		p.metrics.Duration.With(served).Observe(time.Since(start).Seconds())
		p.logger.Info("request", "request_id", rid, "method", r.Method, "path", r.URL.Path, "client_ip", req.ClientIP,
			"session", ShortHash(sid), "backend", served, "owner", d.Owner, "reason", d.Reason, "retried", retried,
			"status", code, "duration_ms", Round(float64(time.Since(start).Microseconds())/1000, 3))
	}()
	if newSID {
		http.SetCookie(w, &http.Cookie{Name: "sid", Value: sid, Path: "/", HttpOnly: true, Secure: p.cfg.SecureCookies, SameSite: http.SameSiteLaxMode})
	}
	if d.Node == "" {
		w.Header().Set("Retry-After", "1")
		http.Error(w, "no backend available", http.StatusServiceUnavailable)
		return
	}
	prev := p.pool.Sticks.Touch(sid, d.Owner, d.Secondary, p.clock.Now())

	if headerHasToken(r.Header, "Connection", "upgrade") {
		served = d.Node
		if p.upgrade(w, r, d, sid, rid, prev) && sw.code == 0 {
			sw.code = http.StatusSwitchingProtocols // written on the hijacked connection
		}
		return
	}

	body := []byte(nil)
	if r.Body != nil {
		var err error
		body, err = io.ReadAll(io.LimitReader(r.Body, 1<<20))
		if err != nil {
			http.Error(w, "cannot read body", http.StatusBadRequest)
			return
		}
	}
	for attempt := 0; ; attempt++ {
		resp, err := p.send(r, d, sid, rid, prev, body)
		if err == nil {
			served = d.Node
			p.reply(w, resp, d)
			return
		}
		if isRefused(err) && attempt == 0 {
			// The backend is gone and never saw the request: take it out
			// and retry once where the method now sends this session.
			if p.pool.MarkDown(d.Node) {
				p.metrics.Failovers.Inc(d.Node, "refused")
				p.logger.Warn("backend down", "request_id", rid, "backend", d.Node, "cause", "connection refused")
			}
			retried = true
			d = p.route(req)
			if d.Node == "" {
				p.metrics.Retries.Inc("no_backend")
				break
			}
			p.metrics.Retries.Inc("retried")
			p.pool.Sticks.Touch(sid, d.Owner, d.Secondary, p.clock.Now())
			continue
		}
		code := http.StatusBadGateway
		var ne net.Error
		if errors.As(err, &ne) && ne.Timeout() {
			code = http.StatusGatewayTimeout
		}
		if !isRefused(err) {
			served = d.Node
		}
		http.Error(w, "backend "+d.Node+" failed: "+err.Error(), code)
		return
	}
	w.Header().Set("Retry-After", "1")
	http.Error(w, "no backend available", http.StatusServiceUnavailable)
}

// stickyHeaders fills in what the backend needs to find the session.
func (p *Proxy) stickyHeaders(h http.Header, d Decision, sid, rid string, prev Stick) {
	h.Set(HeaderRequestID, rid)
	h.Set(HeaderSessionID, sid)
	h.Set(HeaderOwner, d.Owner)
	h.Set(HeaderSecondary, d.Secondary)
	h.Set(HeaderReason, d.Reason)
	h.Del(HeaderFrom)
	h.Del(HeaderFromReplica)
	h.Del(HeaderExisting)
	h.Del(HeaderMigrate)
	if prev.Node != "" {
		h.Set(HeaderExisting, "1")
		if prev.Node != d.Owner {
			h.Set(HeaderFrom, prev.Node)
			if prev.Secondary != "" && prev.Secondary != d.Owner {
				h.Set(HeaderFromReplica, prev.Secondary)
			}
			p.metrics.Moves.Inc(d.Reason)
		}
	}
	if p.cfg.Migrate {
		h.Set(HeaderMigrate, "1")
	}
}

var hopHeaders = []string{"Connection", "Proxy-Connection", "Keep-Alive", "Proxy-Authenticate", "Proxy-Authorization", "Te", "Trailer", "Transfer-Encoding", "Upgrade"}

func (p *Proxy) send(r *http.Request, d Decision, sid, rid string, prev Stick, body []byte) (*http.Response, error) {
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
	if ip, _, err := net.SplitHostPort(r.RemoteAddr); err == nil {
		if prior := r.Header.Get("X-Forwarded-For"); prior != "" {
			out.Header.Set("X-Forwarded-For", prior+", "+ip)
		} else {
			out.Header.Set("X-Forwarded-For", ip)
		}
	}
	p.stickyHeaders(out.Header, d, sid, rid, prev)
	p.pool.Acquire(d.Node)
	defer p.pool.Release(d.Node)
	return p.transport.RoundTrip(out)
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
	_, _ = io.Copy(w, resp.Body)
}

// upgrade proxies a long-lived connection and keeps it in the routing table
// while it is open. It reports whether the backend switched protocols.
func (p *Proxy) upgrade(w http.ResponseWriter, r *http.Request, d Decision, sid, rid string, prev Stick) (switched bool) {
	target, err := url.Parse(p.pool.URL(d.Node))
	if err != nil {
		http.Error(w, "bad backend address", http.StatusBadGateway)
		return false
	}
	user := r.URL.Query().Get("user")
	id := fmt.Sprintf("conn-%06d", p.connSeq.Add(1))
	rp := &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(target)
			pr.SetXForwarded()
			p.stickyHeaders(pr.Out.Header, d, sid, rid, prev)
		},
		ModifyResponse: func(resp *http.Response) error {
			resp.Header.Set(HeaderBackend, d.Node)
			if d.SetCookie != "" {
				resp.Header.Add("Set-Cookie", (&http.Cookie{Name: CookieName, Value: d.SetCookie, Path: "/", HttpOnly: true, Secure: p.cfg.SecureCookies, SameSite: http.SameSiteLaxMode}).String())
			}
			if resp.StatusCode == http.StatusSwitchingProtocols {
				switched = true
				p.conns.Add(Conn{ID: id, User: user, Node: d.Node, Since: p.clock.Now()})
				p.metrics.Upgrades.Inc(d.Node)
			}
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if isRefused(err) && p.pool.MarkDown(d.Node) {
				p.metrics.Failovers.Inc(d.Node, "refused")
			}
			http.Error(w, "backend "+d.Node+" failed: "+err.Error(), http.StatusBadGateway)
		},
		Transport: p.transport,
	}
	p.pool.Acquire(d.Node)
	defer p.pool.Release(d.Node)
	defer p.conns.Remove(id)
	rp.ServeHTTP(w, r)
	return switched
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
	msg, _ := io.ReadAll(io.LimitReader(r.Body, 4096))
	delivered := map[string]int{}
	seen := map[string]bool{}
	for _, c := range conns {
		if seen[c.Node] {
			continue
		}
		seen[c.Node] = true
		req, _ := http.NewRequestWithContext(r.Context(), http.MethodPost, p.pool.URL(c.Node)+"/push/"+url.PathEscape(user), strings.NewReader(string(msg)))
		resp, err := p.transport.RoundTrip(req)
		if err != nil {
			continue
		}
		io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		if resp.StatusCode == http.StatusOK {
			delivered[c.Node]++
		}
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
		req, _ := http.NewRequestWithContext(ctx, http.MethodPost, p.pool.URL(ev.Node)+"/internal/close-connections", nil)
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
