// Response aggregation: one client call fans out to several upstreams in
// parallel under one deadline, and the gateway merges what came back.
//
// A part that misses the deadline or fails does not fail the whole call
// unless it is Required: the client gets the parts that arrived, with
// "partial": true and the names of the missing parts. A phone showing a
// profile page would rather show the profile without the order list than
// a spinner, and the slowest dependency no longer sets the page's latency.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
)

// AggregateResponse is what an aggregate route returns.
type AggregateResponse struct {
	Partial bool                       `json:"partial"`
	Missing []string                   `json:"missing,omitempty"`
	Errors  map[string]string          `json:"errors,omitempty"`
	Parts   map[string]json.RawMessage `json:"parts"`
}

type partResult struct {
	body   json.RawMessage
	reason string // "" on success
}

func (g *Gateway) aggregate(w http.ResponseWriter, r *http.Request, route *Route, tbl *Table) {
	rest := url.PathEscape(route.Rest(r.URL.Path))
	results := make([]partResult, len(route.Aggregate))
	var wg sync.WaitGroup
	for i, p := range route.Aggregate {
		wg.Add(1)
		go func(i int, p PartSpec) {
			defer wg.Done()
			results[i] = g.callPart(r, tbl.upstreams[p.Upstream], strings.ReplaceAll(p.Path, "{rest}", rest))
		}(i, p)
	}
	wg.Wait()

	out := AggregateResponse{Parts: map[string]json.RawMessage{}}
	code, failedRequired := http.StatusOK, ""
	for i, p := range route.Aggregate {
		res := results[i]
		if res.reason == "" {
			out.Parts[p.Name] = res.body
			g.M.AggregateParts.Inc(route.Name, p.Name, "ok")
			continue
		}
		g.M.AggregateParts.Inc(route.Name, p.Name, res.reason)
		out.Partial = true
		out.Missing = append(out.Missing, p.Name)
		if out.Errors == nil {
			out.Errors = map[string]string{}
		}
		out.Errors[p.Name] = res.reason
		if p.Required && failedRequired == "" {
			failedRequired = res.reason
			code = http.StatusBadGateway
			if res.reason == "timeout" {
				code = http.StatusGatewayTimeout
			}
		}
	}
	sort.Strings(out.Missing)
	if failedRequired != "" {
		if st := statsFrom(r.Context()); st != nil {
			st.setReason("required_part_" + failedRequired)
		}
	}
	w.Header().Set("Content-Type", "application/json")
	if out.Partial {
		w.Header().Set("X-Partial", "true")
	}
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(out)
}

// callPart makes one GET to an upstream with the route's deadline (from
// r's context), retries and breaker.
func (g *Gateway) callPart(r *http.Request, u *Upstream, pathAndQuery string) partResult {
	target, err := url.Parse(strings.TrimSuffix(u.Target.String(), "/") + pathAndQuery)
	if err != nil {
		return partResult{reason: "bad_path"}
	}
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target.String(), nil)
	if err != nil {
		return partResult{reason: "bad_path"}
	}
	if st := statsFrom(r.Context()); st != nil {
		req.Header.Set("X-Request-Id", st.id)
		if st.client != "" {
			req.Header.Set("X-Client-Id", st.client)
		}
	}
	resp, err := u.RoundTrip(req)
	if err != nil {
		_, reason := errorReason(err)
		return partResult{reason: reason}
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		_, reason := errorReason(err)
		return partResult{reason: reason}
	}
	if resp.StatusCode != http.StatusOK {
		return partResult{reason: "status_" + strconv.Itoa(resp.StatusCode)}
	}
	if !json.Valid(body) {
		return partResult{reason: "not_json"}
	}
	return partResult{body: body}
}
