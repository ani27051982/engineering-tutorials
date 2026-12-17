// Load-balancing HTTP reverse proxy with a pluggable strategy and passive
// health checks, plus client IP extraction for affinity keys.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"net"
	"net/http"
	"net/http/httputil"
)

// KeyFunc extracts the affinity key from a request (see Strategy.Pick).
type KeyFunc func(*http.Request) string

// ClientIP returns the client's IP address without the port.
//
// The port must be stripped: a browser opens several connections from
// different ephemeral ports, and hashing "ip:port" would scatter one client
// across backends, defeating IP hash.
//
// It deliberately ignores X-Forwarded-For: any client can set that header,
// so trusting it would let a client choose its backend. Only read it when
// this proxy sits behind another proxy you control.
func ClientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

// Proxy is a reverse proxy that load-balances over backends with a
// pluggable Strategy and ejects failing backends with PassiveHealth.
//
// Each request: pick an alive backend, count it as active for least
// connections, forward it with httputil.ReverseProxy, and record a success
// or a failure. A transport error (connection refused, timeout) and a 5xx
// response both count as failures; 4xx does not, because it is the client's
// fault, not the backend's.
type Proxy struct {
	strategy Strategy
	health   *PassiveHealth
	key      KeyFunc
	proxies  map[*Backend]*httputil.ReverseProxy
}

// ProxyConfig configures NewProxy.
type ProxyConfig struct {
	// Strategy chooses the backend. Required.
	Strategy Strategy
	// Backends are the upstreams. Each must have a URL.
	Backends []*Backend
	// Health tracks failures. Nil disables ejection.
	Health *PassiveHealth
	// Key extracts the affinity key. Nil means ClientIP.
	Key KeyFunc
	// Transport is used to reach the backends. Nil means
	// http.DefaultTransport. Tests use it to set short timeouts.
	Transport http.RoundTripper
}

// NewProxy builds a Proxy.
func NewProxy(cfg ProxyConfig) (*Proxy, error) {
	if cfg.Strategy == nil {
		return nil, errors.New("lb: ProxyConfig.Strategy is required")
	}
	p := &Proxy{strategy: cfg.Strategy, health: cfg.Health, key: cfg.Key, proxies: map[*Backend]*httputil.ReverseProxy{}}
	if p.key == nil {
		p.key = ClientIP
	}
	for _, b := range cfg.Backends {
		if b.URL == nil {
			return nil, errors.New("lb: backend " + b.Name + " has no URL")
		}
		p.proxies[b] = p.newReverseProxy(b, cfg.Transport)
	}
	return p, nil
}

// newReverseProxy builds one httputil.ReverseProxy per backend, created
// once and reused: ReverseProxy is safe for concurrent use and reusing it
// keeps the transport's connection pool warm.
func (p *Proxy) newReverseProxy(b *Backend, transport http.RoundTripper) *httputil.ReverseProxy {
	target := b.URL
	return &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(target)
			pr.SetXForwarded() // tell the backend who the real client was
			pr.Out.Header.Set("X-Backend", b.Name)
		},
		Transport: transport,
		ModifyResponse: func(resp *http.Response) error {
			if resp.StatusCode >= 500 {
				p.recordFailure(b)
			} else {
				p.recordSuccess(b)
			}
			resp.Header.Set("X-Served-By", b.Name)
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, _ *http.Request, _ error) {
			p.recordFailure(b)
			http.Error(w, "bad gateway", http.StatusBadGateway)
		},
	}
}

func (p *Proxy) alive(b *Backend) bool {
	if p.health == nil {
		return true
	}
	return p.health.Alive(b)
}

func (p *Proxy) recordFailure(b *Backend) {
	if p.health != nil {
		p.health.Failure(b)
	}
}

func (p *Proxy) recordSuccess(b *Backend) {
	if p.health != nil {
		p.health.Success(b)
	}
}

// ServeHTTP implements http.Handler.
//
// The request is not retried on another backend after a failure: a POST
// may already have had side effects. Retrying is safe only for idempotent
// requests and needs a buffered body, which this lesson leaves out.
func (p *Proxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	b, err := p.strategy.Pick(p.key(r), p.alive)
	if err != nil {
		http.Error(w, "no healthy backend", http.StatusServiceUnavailable)
		return
	}
	rp, ok := p.proxies[b]
	if !ok {
		http.Error(w, "strategy returned an unknown backend", http.StatusInternalServerError)
		return
	}
	b.Acquire()
	defer b.Release()
	rp.ServeHTTP(w, r)
}
