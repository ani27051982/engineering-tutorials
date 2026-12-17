// HTTP handlers that serve a Raft or lease node's view of the election as JSON,
// plus a health check.
//
// Author: Animesh Kumar Dubey

package election

import (
	"encoding/json"
	"net/http"
)

// StatusHandler serves one node's view of the election as JSON:
//
//	GET /status   -> the value returned by status (NodeStatus or LeaseStatus)
//	GET /healthz  -> 200 ok
//
// Each node of a real cluster exposes an endpoint like this (etcd's
// /health and endpoint status, Consul's /v1/status/leader) so operators
// and load balancers can find the leader. Every node answers with its own
// belief, which during a partition may disagree with the others': a
// client that must reach the true leader should prefer the highest term.
func StatusHandler(status func() any) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /status", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		// No caching: a leader can change between two requests.
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(status())
	})
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("ok\n"))
	})
	return mux
}

// RaftStatusHandler serves node id of cluster c.
func RaftStatusHandler(c *Cluster, id int) http.Handler {
	return StatusHandler(func() any { return c.Status(id) })
}

// LeaseStatusHandler serves lease node n.
func LeaseStatusHandler(n *LeaseNode) http.Handler {
	return StatusHandler(func() any { return n.Status() })
}
