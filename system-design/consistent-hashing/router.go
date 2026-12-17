// Small HTTP JSON service in front of a ring that routes keys to nodes and lets
// operators list, add and remove nodes.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
)

// Router is a small HTTP service in front of a Ring. Clients that cannot
// embed the ring (a shell script, a service in another language) ask it
// where a key lives; operators add and remove nodes through it.
//
//	GET    /route/{key}?replicas=N  -> {"key","hash","node","replicas"}
//	GET    /nodes                   -> {"nodes","vnodes","share_ppm"}
//	POST   /nodes  {"name":"e"}     -> 201 {"nodes": [...]}, 409 if present
//	DELETE /nodes/{name}            -> 204, 404 if absent
//	GET    /healthz                 -> 200 ok
//
// Errors are JSON objects {"error": "..."}: 400 for bad input, 404 for an
// unknown node, 409 for a duplicate, 503 when the ring is empty (the caller
// can retry later; nothing is wrong with its request).
type Router struct {
	ring     *Ring
	replicas int
	mux      *http.ServeMux
}

// NewRouter serves ring. defaultReplicas is the preference-list length
// returned when a request does not ask for one (values below 1 become 1).
func NewRouter(ring *Ring, defaultReplicas int) *Router {
	if defaultReplicas < 1 {
		defaultReplicas = 1
	}
	rt := &Router{ring: ring, replicas: defaultReplicas, mux: http.NewServeMux()}
	rt.mux.HandleFunc("GET /route/{key}", rt.route)
	rt.mux.HandleFunc("GET /nodes", rt.listNodes)
	rt.mux.HandleFunc("POST /nodes", rt.addNode)
	rt.mux.HandleFunc("DELETE /nodes/{name}", rt.removeNode)
	rt.mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("ok\n"))
	})
	return rt
}

// ServeHTTP implements http.Handler.
func (rt *Router) ServeHTTP(w http.ResponseWriter, r *http.Request) { rt.mux.ServeHTTP(w, r) }

// RouteResponse is the body of GET /route/{key}.
type RouteResponse struct {
	Key      string   `json:"key"`
	Hash     uint32   `json:"hash"`
	Node     string   `json:"node"`
	Replicas []string `json:"replicas"`
}

// NodesResponse is the body of GET /nodes and POST /nodes.
type NodesResponse struct {
	Nodes    []string       `json:"nodes"`
	VNodes   int            `json:"vnodes"`
	SharePPM map[string]int `json:"share_ppm"`
}

func (rt *Router) route(w http.ResponseWriter, r *http.Request) {
	key := r.PathValue("key")
	// Asking for more copies than there are nodes is a client error, but
	// the default must still work on a cluster that shrank below it.
	n := max(1, min(rt.replicas, rt.ring.Len()))
	if s := r.URL.Query().Get("replicas"); s != "" {
		v, err := strconv.Atoi(s)
		if err != nil || v < 1 {
			writeError(w, http.StatusBadRequest, "replicas must be a positive integer")
			return
		}
		n = v
	}
	reps, err := rt.ring.Replicas(key, n)
	switch {
	case errors.Is(err, ErrEmptyRing):
		writeError(w, http.StatusServiceUnavailable, err.Error())
		return
	case errors.Is(err, ErrTooFewNodes):
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, RouteResponse{Key: key, Hash: Hash32(key), Node: reps[0], Replicas: reps})
}

func (rt *Router) nodes() NodesResponse {
	return NodesResponse{Nodes: rt.ring.Nodes(), VNodes: rt.ring.VNodes(), SharePPM: rt.ring.SharesPPM()}
}

func (rt *Router) listNodes(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, rt.nodes())
}

func (rt *Router) addNode(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Name string `json:"name"`
	}
	// Cap the body: a router is infrastructure and must not be the thing
	// that runs out of memory because a client sent a huge request.
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body); err != nil || body.Name == "" {
		writeError(w, http.StatusBadRequest, `body must be {"name": "<node>"}`)
		return
	}
	if err := rt.ring.Add(body.Name); errors.Is(err, ErrDuplicateNode) {
		writeError(w, http.StatusConflict, "node already present: "+body.Name)
		return
	} else if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusCreated, rt.nodes())
}

func (rt *Router) removeNode(w http.ResponseWriter, r *http.Request) {
	if !rt.ring.Remove(r.PathValue("name")) {
		writeError(w, http.StatusNotFound, "no such node: "+r.PathValue("name"))
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}
