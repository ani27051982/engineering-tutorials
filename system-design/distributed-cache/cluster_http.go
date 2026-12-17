// HTTP side of the cluster mode: the node's /cluster/* handlers and the
// matching HTTPNode methods, so a coordinator, a peer or a client can do
// over HTTP exactly what they do in process.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"time"
)

// epochHeader carries the sender's cluster epoch on replication batches.
const epochHeader = "X-Dcache-Epoch"

// epochParam reads ?epoch=E; its presence switches a write to cluster mode.
func epochParam(r *http.Request) (uint64, bool) {
	s := r.URL.Query().Get("epoch")
	if s == "" {
		return 0, false
	}
	v, err := strconv.ParseUint(s, 10, 64)
	return v, err == nil
}

func (n *Node) handleReplicate(w http.ResponseWriter, r *http.Request) {
	epoch, err := strconv.ParseUint(r.Header.Get(epochHeader), 10, 64)
	if err != nil {
		http.Error(w, "missing "+epochHeader, http.StatusBadRequest)
		return
	}
	var ops []ReplOp
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<20)).Decode(&ops); err != nil {
		http.Error(w, "bad body: "+err.Error(), http.StatusBadRequest)
		return
	}
	if err := n.Replicate(epoch, ops); err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handlePutMap(w http.ResponseWriter, r *http.Request) {
	ms, err := strconv.ParseInt(r.URL.Query().Get("lease_ms"), 10, 64)
	if err != nil || ms < 0 {
		http.Error(w, "lease_ms must be a non-negative integer", http.StatusBadRequest)
		return
	}
	var m ClusterMap
	if err := json.NewDecoder(r.Body).Decode(&m); err != nil {
		http.Error(w, "bad map: "+err.Error(), http.StatusBadRequest)
		return
	}
	if err := n.ApplyMap(m, time.Duration(ms)*time.Millisecond); err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handleHandOff(w http.ResponseWriter, r *http.Request) {
	to := r.URL.Query().Get("to")
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	var next ClusterMap
	if to == "" || json.NewDecoder(r.Body).Decode(&next) != nil {
		http.Error(w, "need ?to= and the next map as the body", http.StatusBadRequest)
		return
	}
	sent, err := n.HandOff(to, next, limit)
	if err != nil {
		writeError(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]int{"sent": sent})
}

func (h *HTTPNode) post(method, path string, q url.Values, header http.Header, body any) ([]byte, error) {
	u := h.base + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	var buf bytes.Buffer
	if body != nil {
		if err := json.NewEncoder(&buf).Encode(body); err != nil {
			return nil, err
		}
	}
	req, _ := http.NewRequest(method, u, &buf)
	for k, v := range header {
		req.Header[k] = v
	}
	resp, data, err := h.do(req)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode/100 != 2 {
		return nil, fmt.Errorf("dcache: %s %s: status %d", method, path, resp.StatusCode)
	}
	return data, nil
}

// ClusterSet sends a primary write (PUT /cache/{key}?...&epoch=E).
func (h *HTTPNode) ClusterSet(key, value string, version uint64, ttl time.Duration, epoch uint64) error {
	q := url.Values{"version": {strconv.FormatUint(version, 10)}, "epoch": {strconv.FormatUint(epoch, 10)}}
	if ttl > 0 {
		q.Set("ttl_ms", strconv.FormatInt(int64((ttl+time.Millisecond-1)/time.Millisecond), 10))
	}
	_, err := h.write(http.MethodPut, key, value, q)
	return err
}

// ClusterDelete sends a primary delete (DELETE /cache/{key}?...&epoch=E).
func (h *HTTPNode) ClusterDelete(key string, version uint64, epoch uint64) error {
	q := url.Values{"version": {strconv.FormatUint(version, 10)}, "epoch": {strconv.FormatUint(epoch, 10)}}
	_, err := h.write(http.MethodDelete, key, "", q)
	return err
}

// Replicate implements Replicator over HTTP (POST /cluster/replicate).
func (h *HTTPNode) Replicate(epoch uint64, ops []ReplOp) error {
	_, err := h.post(http.MethodPost, "/cluster/replicate", nil,
		http.Header{epochHeader: {strconv.FormatUint(epoch, 10)}}, ops)
	return err
}

// ApplyMap sends a map and a lease (PUT /cluster/map?lease_ms=L).
func (h *HTTPNode) ApplyMap(m ClusterMap, leaseFor time.Duration) error {
	q := url.Values{"lease_ms": {strconv.FormatInt(leaseFor.Milliseconds(), 10)}}
	_, err := h.post(http.MethodPut, "/cluster/map", q, nil, m)
	return err
}

// HandOff asks the node to warm `to` (POST /cluster/handoff).
func (h *HTTPNode) HandOff(to string, next ClusterMap, limit int) (int, error) {
	q := url.Values{"to": {to}, "limit": {strconv.Itoa(limit)}}
	data, err := h.post(http.MethodPost, "/cluster/handoff", q, nil, next)
	if err != nil {
		return 0, err
	}
	var out struct {
		Sent int `json:"sent"`
	}
	err = json.Unmarshal(data, &out)
	return out.Sent, err
}

// FetchMap reads the node's current cluster map (GET /cluster/map).
// Clients use it to refresh their routing from any node they can reach.
func (h *HTTPNode) FetchMap() (ClusterMap, error) {
	req, _ := http.NewRequest(http.MethodGet, h.base+"/cluster/map", nil)
	resp, data, err := h.do(req)
	if err != nil {
		return ClusterMap{}, err
	}
	if resp.StatusCode != http.StatusOK {
		return ClusterMap{}, fmt.Errorf("dcache: GET /cluster/map: status %d", resp.StatusCode)
	}
	var m ClusterMap
	err = json.Unmarshal(data, &m)
	return m, err
}
