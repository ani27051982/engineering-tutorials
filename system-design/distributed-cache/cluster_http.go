// HTTP side of the cluster mode: the node's /cluster/* handlers and the
// matching HTTPNode methods, so a coordinator, a peer or a client can do
// over HTTP exactly what they do in process.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"sync"
	"time"
)

// epochHeader carries the sender's cluster epoch on replication batches.
const epochHeader = "X-Dcache-Epoch"

// Limits on the bodies of the cluster calls. A replication batch is about
// 1 MiB of entries (maxBatchBytes), or one bigger entry, before base64.
const (
	maxBatchBody = 8 << 20
	maxMapBody   = 1 << 20
)

// epochParam reads ?epoch=E; its presence switches a write to cluster
// mode. An epoch that cannot be read is answered with 400 (ok is false):
// taking it as "no epoch" would switch the fencing off.
func epochParam(w http.ResponseWriter, r *http.Request) (epoch uint64, present, ok bool) {
	q := r.URL.Query()
	if !q.Has("epoch") {
		return 0, false, true
	}
	v, err := strconv.ParseUint(q.Get("epoch"), 10, 64)
	if err != nil {
		http.Error(w, "epoch must be a non-negative integer", http.StatusBadRequest)
		return 0, true, false
	}
	return v, true, true
}

// readJSON decodes the body into v, or answers 413 (over limit) or 400.
func readJSON(w http.ResponseWriter, r *http.Request, limit int64, v any) bool {
	err := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit)).Decode(v)
	if err == nil {
		return true
	}
	code := http.StatusBadRequest
	if tooBig := (*http.MaxBytesError)(nil); errors.As(err, &tooBig) {
		code = http.StatusRequestEntityTooLarge
	}
	http.Error(w, "bad body: "+err.Error(), code)
	return false
}

func (n *Node) handleReplicate(w http.ResponseWriter, r *http.Request) {
	epoch, err := strconv.ParseUint(r.Header.Get(epochHeader), 10, 64)
	if err != nil {
		http.Error(w, "missing "+epochHeader, http.StatusBadRequest)
		return
	}
	var ops []ReplOp
	if !readJSON(w, r, maxBatchBody, &ops) {
		return
	}
	if err := n.Replicate(epoch, ops); err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handlePutMap(w http.ResponseWriter, r *http.Request) {
	lease, ok := millisParam(w, r, "lease_ms")
	if !ok {
		return
	}
	var m ClusterMap
	if !readJSON(w, r, maxMapBody, &m) {
		return
	}
	if m.Epoch == 0 || len(m.Members) == 0 {
		// An empty map would remove every node, this one included, and a
		// removed node empties itself.
		http.Error(w, "a map needs an epoch above 0 and members", http.StatusBadRequest)
		return
	}
	if err := n.ApplyMap(m, lease); err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handleHandOff(w http.ResponseWriter, r *http.Request) {
	to := r.URL.Query().Get("to")
	limit := 0
	if s := r.URL.Query().Get("limit"); s != "" {
		v, err := strconv.Atoi(s)
		if err != nil || v < 0 {
			http.Error(w, "limit must be a non-negative integer (0 = no limit)", http.StatusBadRequest)
			return
		}
		limit = v
	}
	if to == "" {
		http.Error(w, "need ?to= and the next map as the body", http.StatusBadRequest)
		return
	}
	var next ClusterMap
	if !readJSON(w, r, maxMapBody, &next) {
		return
	}
	// The copy may take longer than an ordinary answer is allowed to.
	_ = http.NewResponseController(w).SetWriteDeadline(time.Time{})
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
	req, err := http.NewRequest(method, u, &buf)
	if err != nil {
		return nil, err
	}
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
	if ttl < 0 {
		return ErrBadTTL
	}
	q := url.Values{"version": {strconv.FormatUint(version, 10)}, "epoch": {strconv.FormatUint(epoch, 10)}}
	if ttl > 0 {
		q.Set("ttl_ms", formatMillis(ttl))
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
	req, err := http.NewRequest(http.MethodGet, h.base+"/cluster/map", nil)
	if err != nil {
		return ClusterMap{}, err
	}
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

// MapFrom returns a MapSource that reads the map from any node of an HTTP
// cluster: it asks one address after the other until a node answers,
// starting with another one each time, and also asks the nodes it finds in
// the maps. A client that knew only one node could not learn about a
// failover when that very node had crashed, and one that always asked the
// same live node would learn nothing from a node that is cut off. A nil
// httpClient means NewHTTPNode's default.
func MapFrom(httpClient *http.Client, addrs ...string) func() (ClusterMap, error) {
	var mu sync.Mutex
	next, epoch := 0, uint64(0)
	seeds := append([]string(nil), addrs...)
	known := seeds
	return func() (ClusterMap, error) {
		if len(addrs) == 0 {
			return ClusterMap{}, errors.New("dcache: MapFrom has no addresses")
		}
		mu.Lock()
		ask := append(append([]string(nil), known[next%len(known):]...), known[:next%len(known)]...)
		next++
		mu.Unlock()
		var errs []error
		for _, addr := range ask {
			m, err := NewHTTPNode(addr, httpClient).FetchMap()
			if err == nil && m.Epoch == 0 {
				err = fmt.Errorf("dcache: %s has no cluster map yet", addr)
			}
			if err != nil {
				errs = append(errs, err)
				continue
			}
			mu.Lock()
			if m.Epoch > epoch {
				epoch = m.Epoch
				known = withAddrs(seeds, m.Addrs)
			}
			mu.Unlock()
			return m, nil
		}
		return ClusterMap{}, errors.Join(errs...)
	}
}

// withAddrs returns seeds plus the other addresses of a map, sorted.
func withAddrs(seeds []string, addrs map[string]string) []string {
	out := append([]string(nil), seeds...)
	seen := map[string]bool{}
	for _, a := range out {
		seen[baseURL(a)] = true
	}
	for _, a := range addrs {
		if !seen[baseURL(a)] {
			seen[baseURL(a)] = true
			out = append(out, a)
		}
	}
	sort.Strings(out[len(seeds):])
	return out
}
