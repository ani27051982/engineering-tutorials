// HTTP front of one storage node of a Cluster, with the ring-version check
// on every request: 421 Misdirected Request plus the current version and
// owners when a client routed with an old ring.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"net/http"
	"strconv"
)

// RingVersionHeader carries the ring version a client routed with, and the
// node's current version in every answer.
const RingVersionHeader = "X-Ring-Version"

// MisdirectedResponse is the body of a 421 answer.
type MisdirectedResponse struct {
	Error       string   `json:"error"`
	RingVersion uint64   `json:"ring_version"`
	Owners      []string `json:"owners"`
}

// NewShardHandler serves node of c over HTTP:
//
//	GET /kv/{key}                  -> 200 Item, 404 if this node has no copy
//	PUT /kv/{key}  {"value","seq"} -> 204
//
// Both take the client's ring version in X-Ring-Version (missing means 0,
// "I know nothing", which is checked like any old version) and answer 421
// with a MisdirectedResponse when the node does not own the key at the
// current version (or, for a write, whenever the version is not current),
// 503 when the node is down, and for a PUT 400 for a bad body and 413 for
// one over 64 KiB.
//
// The node trusts the caller: there is no login, and the sequence number
// must come from the cluster (Cluster.NextSeq). A made-up huge one would win
// over every later write, so in production only the smart clients inside
// the network may reach this port.
func NewShardHandler(c *Cluster, node string) http.Handler {
	mux := http.NewServeMux()
	version := func(r *http.Request) uint64 {
		v, _ := strconv.ParseUint(r.Header.Get(RingVersionHeader), 10, 64)
		return v
	}
	fail := func(w http.ResponseWriter, err error) {
		var wrong *WrongOwnerError
		switch {
		case errors.As(err, &wrong):
			writeJSON(w, http.StatusMisdirectedRequest, MisdirectedResponse{
				Error: "wrong owner: refresh the ring and retry", RingVersion: wrong.Version, Owners: wrong.Owners})
		case errors.Is(err, ErrNodeDown):
			writeError(w, http.StatusServiceUnavailable, err.Error())
		default:
			writeError(w, http.StatusInternalServerError, err.Error())
		}
	}
	mux.HandleFunc("GET /kv/{key}", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set(RingVersionHeader, strconv.FormatUint(c.Membership().View().Version, 10))
		it, ok, err := c.ServeGet(node, version(r), r.PathValue("key"))
		if err != nil {
			fail(w, err)
			return
		}
		if !ok {
			writeError(w, http.StatusNotFound, "no such key on "+node)
			return
		}
		writeJSON(w, http.StatusOK, it)
	})
	mux.HandleFunc("PUT /kv/{key}", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set(RingVersionHeader, strconv.FormatUint(c.Membership().View().Version, 10))
		var it Item
		if status := decodeBody(w, r, 1<<16, &it); status != 0 || it.Seq == 0 {
			writeBodyError(w, status, `body must be {"value": "...", "seq": N} with N > 0`)
			return
		}
		if err := c.ServePut(node, version(r), r.PathValue("key"), it); err != nil {
			fail(w, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	return mux
}
