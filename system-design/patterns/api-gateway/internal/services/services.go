// Package services holds the three fake services that sit behind the
// gateway in the demo, the tests and the load test: users, orders and a
// product catalog. Each one is a plain http.Handler with switches for
// failure injection (fixed delay, hang until the caller gives up, fail the
// next N requests, fail every k-th request).
//
// They run either on real loopback ports (httptest servers, port 0) or in
// memory through MemoryTransport, which calls the handler directly. The
// in-memory form keeps the worked examples fast and exactly repeatable.
//
// Author: Animesh Kumar Dubey
package services

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Faults are switches that make a service misbehave. Safe to change while
// requests are running.
type Faults struct {
	delay      atomic.Int64 // nanoseconds
	hang       atomic.Bool
	failNext   atomic.Int64
	failEvery  atomic.Int64
	delayAfter atomic.Int64 // nanoseconds
}

// SetDelayAfter makes the service do the work first and then wait d before
// sending the answer: the request took effect even if the caller times
// out. That is the case that makes retrying a POST dangerous.
func (f *Faults) SetDelayAfter(d time.Duration) { f.delayAfter.Store(int64(d)) }

// SetDelay makes every request wait d before answering (0: no delay). The
// wait ends early if the caller gives up.
func (f *Faults) SetDelay(d time.Duration) { f.delay.Store(int64(d)) }

// SetHang makes every request block until the caller gives up.
func (f *Faults) SetHang(on bool) { f.hang.Store(on) }

// FailNext makes the next n requests answer 503.
func (f *Faults) FailNext(n int) { f.failNext.Store(int64(n)) }

// FailEvery makes every k-th request answer 503 (0: never).
func (f *Faults) FailEvery(k int) { f.failEvery.Store(int64(k)) }

// Reset clears every fault.
func (f *Faults) Reset() {
	f.SetDelay(0)
	f.SetHang(false)
	f.FailNext(0)
	f.FailEvery(0)
	f.SetDelayAfter(0)
}

// Service is one fake upstream.
type Service struct {
	Name   string
	Faults Faults
	Calls  atomic.Int64
	// Created counts orders created by POST (to spot duplicates).
	Created atomic.Int64
	mux     *http.ServeMux

	mu       sync.Mutex
	lastSeen http.Header // headers of the last request, for tests
}

// ServeHTTP applies the faults, then the service's own handler.
func (s *Service) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	n := s.Calls.Add(1)
	s.mu.Lock()
	s.lastSeen = r.Header.Clone()
	s.mu.Unlock()
	w.Header().Set("X-Served-By", s.Name)
	w.Header().Set("X-Seen-Request-Id", r.Header.Get("X-Request-Id"))
	if s.Faults.hang.Load() {
		<-r.Context().Done()
		return
	}
	if d := time.Duration(s.Faults.delay.Load()); d > 0 {
		t := time.NewTimer(d)
		select {
		case <-t.C:
		case <-r.Context().Done():
			t.Stop()
			return
		}
	}
	if s.Faults.failNext.Load() > 0 && s.Faults.failNext.Add(-1) >= 0 {
		http.Error(w, "injected failure", http.StatusServiceUnavailable)
		return
	}
	if k := s.Faults.failEvery.Load(); k > 0 && n%k == 0 {
		http.Error(w, "injected failure", http.StatusServiceUnavailable)
		return
	}
	if d := time.Duration(s.Faults.delayAfter.Load()); d > 0 {
		rec := httptest.NewRecorder()
		s.mux.ServeHTTP(rec, r)
		t := time.NewTimer(d)
		select {
		case <-t.C:
		case <-r.Context().Done():
			t.Stop()
			return
		}
		for k, v := range rec.Header() {
			w.Header()[k] = v
		}
		w.WriteHeader(rec.Code)
		_, _ = w.Write(rec.Body.Bytes())
		return
	}
	s.mux.ServeHTTP(w, r)
}

// LastHeaders returns the headers of the last request the service saw.
func (s *Service) LastHeaders() http.Header {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.lastSeen.Clone()
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// User is the users service's record.
type User struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Version int    `json:"version"`
}

// NewUsers serves GET and PUT /users/{id} (v1 shape) and /v2/users/{id}
// (v2 shape, with the name nested under "profile"). GETs may be cached
// for 60 s.
func NewUsers() *Service {
	s := &Service{Name: "users", mux: http.NewServeMux()}
	var mu sync.Mutex
	users := map[string]*User{}
	get := func(id string) User {
		mu.Lock()
		defer mu.Unlock()
		u, ok := users[id]
		if !ok {
			u = &User{ID: id, Name: "user-" + id, Version: 1}
			users[id] = u
		}
		return *u
	}
	handle := func(v2 bool) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			id := r.PathValue("id")
			switch r.Method {
			case http.MethodGet:
				u := get(id)
				w.Header().Set("Cache-Control", "max-age=60")
				if v2 {
					writeJSON(w, http.StatusOK, map[string]any{"id": u.ID, "profile": map[string]string{"display_name": u.Name}, "version": u.Version, "api": "v2"})
					return
				}
				writeJSON(w, http.StatusOK, map[string]any{"id": u.ID, "name": u.Name, "version": u.Version, "api": "v1"})
			case http.MethodPut:
				var in struct {
					Name string `json:"name"`
				}
				if err := json.NewDecoder(r.Body).Decode(&in); err != nil || in.Name == "" {
					writeJSON(w, http.StatusBadRequest, map[string]string{"error": "name required"})
					return
				}
				get(id)
				mu.Lock()
				u := users[id]
				u.Name = in.Name
				u.Version++
				out := *u
				mu.Unlock()
				writeJSON(w, http.StatusOK, out)
			default:
				w.WriteHeader(http.StatusMethodNotAllowed)
			}
		}
	}
	s.mux.HandleFunc("/users/{id}", handle(false))
	s.mux.HandleFunc("/v2/users/{id}", handle(true))
	return s
}

// Order is one order.
type Order struct {
	ID         string `json:"id"`
	User       string `json:"user"`
	TotalCents int    `json:"total_cents"`
}

// NewOrders serves GET /orders?user=ID and POST /orders (not idempotent:
// every POST creates a new order unless it repeats an Idempotency-Key). A
// key belongs to the client that sent it and to one body.
func NewOrders() *Service {
	s := &Service{Name: "orders", mux: http.NewServeMux()}
	var mu sync.Mutex
	created := map[string][]Order{}
	type made struct {
		body  string
		order Order
	}
	byKey := map[string]made{} // client and key -> what they created
	seq := 0
	s.mux.HandleFunc("GET /orders", func(w http.ResponseWriter, r *http.Request) {
		user := r.URL.Query().Get("user")
		mu.Lock()
		list := append([]Order{{ID: "o-" + user + "-1", User: user, TotalCents: 1299}}, created[user]...)
		mu.Unlock()
		w.Header().Set("Cache-Control", "no-store")
		writeJSON(w, http.StatusOK, map[string]any{"user": user, "orders": list})
	})
	s.mux.HandleFunc("POST /orders", func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			User       string `json:"user"`
			TotalCents int    `json:"total_cents"`
		}
		body, err := io.ReadAll(r.Body)
		if err != nil || json.Unmarshal(body, &in) != nil || in.User == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "user required"})
			return
		}
		key := r.Header.Get("Idempotency-Key")
		mu.Lock()
		defer mu.Unlock()
		if key != "" {
			key = r.Header.Get("X-Client-Id") + "\x00" + key // set by the gateway
			if m, ok := byKey[key]; ok && m.body != string(body) {
				writeJSON(w, http.StatusUnprocessableEntity, map[string]string{"error": "key was used for another order"})
				return
			} else if ok {
				writeJSON(w, http.StatusOK, m.order)
				return
			}
		}
		seq++
		s.Created.Add(1)
		o := Order{ID: fmt.Sprintf("o-%s-n%d", in.User, seq), User: in.User, TotalCents: in.TotalCents}
		created[in.User] = append(created[in.User], o)
		if key != "" {
			byKey[key] = made{body: string(body), order: o}
		}
		writeJSON(w, http.StatusCreated, o)
	})
	return s
}

// NewCatalog serves GET /items/{id}; responses may be cached for 30 s.
func NewCatalog() *Service {
	s := &Service{Name: "catalog", mux: http.NewServeMux()}
	s.mux.HandleFunc("GET /items/{id}", func(w http.ResponseWriter, r *http.Request) {
		id := r.PathValue("id")
		n, _ := strconv.Atoi(strings.TrimPrefix(id, "sku-"))
		w.Header().Set("Cache-Control", "public, max-age=30")
		writeJSON(w, http.StatusOK, map[string]any{"id": id, "name": "Item " + id, "price_cents": 500 + 7*n})
	})
	return s
}

// Set is the three services together.
type Set struct {
	Users, Orders, Catalog *Service
}

// NewSet creates fresh services.
func NewSet() *Set { return &Set{Users: NewUsers(), Orders: NewOrders(), Catalog: NewCatalog()} }

// All returns the services by name.
func (s *Set) All() map[string]*Service {
	return map[string]*Service{"users": s.Users, "orders": s.Orders, "catalog": s.Catalog}
}

// MemoryURLs are the upstream URLs that MemoryTransport understands.
func MemoryURLs() map[string]string {
	return map[string]string{"users": "http://users.internal", "orders": "http://orders.internal", "catalog": "http://catalog.internal"}
}

// Memory returns a transport that serves the three services in memory.
func (s *Set) Memory() *MemoryTransport {
	return &MemoryTransport{handlers: map[string]http.Handler{
		"users.internal": s.Users, "orders.internal": s.Orders, "catalog.internal": s.Catalog}}
}

// Servers starts the three services on loopback ports chosen by the OS and
// returns their URLs and a function that stops them.
func (s *Set) Servers() (map[string]string, func()) {
	urls := map[string]string{}
	var servers []*httptest.Server
	names := []string{"catalog", "orders", "users"}
	sort.Strings(names)
	for _, name := range names {
		srv := httptest.NewServer(s.All()[name])
		servers = append(servers, srv)
		urls[name] = srv.URL
	}
	return urls, func() {
		for _, srv := range servers {
			srv.Close()
		}
	}
}

// ErrConnRefused is what MemoryTransport returns for an unknown host, the
// in-memory version of "connection refused".
var ErrConnRefused = errors.New("connection refused")

// MemoryTransport is an http.RoundTripper that calls handlers directly,
// with no sockets. It honours the request context, so timeouts behave as
// they would over the network.
type MemoryTransport struct {
	mu       sync.Mutex
	handlers map[string]http.Handler
	down     map[string]bool
}

// SetDown makes a host refuse connections (or accept them again).
func (m *MemoryTransport) SetDown(host string, down bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.down == nil {
		m.down = map[string]bool{}
	}
	m.down[host] = down
}

// RoundTrip serves req with the handler for its host.
func (m *MemoryTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	m.mu.Lock()
	h := m.handlers[req.URL.Host]
	down := m.down[req.URL.Host]
	m.mu.Unlock()
	var body []byte
	if req.Body != nil {
		body, _ = io.ReadAll(req.Body)
		req.Body.Close()
	}
	if h == nil || down {
		return nil, ErrConnRefused
	}
	in := req.Clone(req.Context())
	in.Body = io.NopCloser(bytes.NewReader(body))
	in.RequestURI = req.URL.RequestURI()
	in.RemoteAddr = "10.0.0.1:40000"
	rec := httptest.NewRecorder()
	done := make(chan struct{})
	go func() {
		defer close(done)
		h.ServeHTTP(rec, in)
	}()
	select {
	case <-done:
		resp := rec.Result()
		resp.Request = req
		return resp, nil
	case <-req.Context().Done():
		return nil, req.Context().Err()
	}
}
