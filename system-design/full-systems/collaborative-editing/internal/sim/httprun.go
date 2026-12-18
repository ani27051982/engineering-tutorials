// The real-HTTP half of make load-test: the API server on a random loopback
// port in front of 3 document servers, N concurrent clients editing 4
// documents at once through the real protocol (POST an operation, read the
// ordered stream with GET .../ops, the OT client state machine in each
// client), the same clients also editing through the CRDT relay, cursor
// updates, and one planned move of a document to another server in the
// middle of the run.
//
// It prints req/s and the p50/p95/p99 of the operation round trip (this
// machine's numbers) and checks only correctness, never speed: no request
// failed, every OT client of a document ends with exactly the server's
// text, every CRDT replica ends with the same text, and the server's
// metrics count exactly the operations the clients sent.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Docs, OpsPerClient int
	Requests                    int64
	Non2xx                      map[int]int
	Errors                      int64
	Elapsed                     time.Duration
	RPS                         float64
	P50Ms, P95Ms, P99Ms         float64
	OpsSubmitted                int64
	Problems                    []string
	DocTexts                    map[string]int // doc -> final length
	CRDTOps                     int64
	MetricsApplied              float64
	MetricsDup                  float64
	MetricsRequests             float64
	Moved                       string
}

type httpClient struct {
	hc   *http.Client
	base string
	res  *HTTPResult
	mu   *sync.Mutex
	lat  *[]float64
}

func (h *httpClient) do(method, path, user string, body any, out any) (int, error) {
	var rd io.Reader
	if body != nil {
		data, _ := json.Marshal(body)
		rd = bytes.NewReader(data)
	}
	req, _ := http.NewRequest(method, h.base+path, rd)
	req.Header.Set("X-User", user)
	atomic.AddInt64(&h.res.Requests, 1)
	resp, err := h.hc.Do(req)
	if err != nil {
		atomic.AddInt64(&h.res.Errors, 1)
		return 0, err
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode/100 != 2 {
		h.mu.Lock()
		h.res.Non2xx[resp.StatusCode]++
		h.mu.Unlock()
		return resp.StatusCode, fmt.Errorf("%s %s: %d %s", method, path, resp.StatusCode, strings.TrimSpace(string(data)))
	}
	if out != nil {
		if err := json.Unmarshal(data, out); err != nil {
			return resp.StatusCode, err
		}
	}
	return resp.StatusCode, nil
}

type pollResp struct {
	Rev int `json:"rev"`
	Ops []struct {
		Rev    int       `json:"rev"`
		Client string    `json:"client"`
		Seq    int       `json:"seq"`
		Op     collab.Op `json:"op"`
	} `json:"ops"`
}

// RunHTTP drives the real server over loopback HTTP.
func RunHTTP(clients, opsPerClient int) (HTTPResult, error) {
	const docs = 4
	res := HTTPResult{Clients: clients, Docs: docs, OpsPerClient: opsPerClient, Non2xx: map[int]int{}, DocTexts: map[string]int{}}
	m := collab.NewMetrics()
	c := collab.NewCluster(collab.ClusterConfig{Nodes: 3, LeaseTTL: 2 * time.Second, SnapshotEvery: 50, KeepLog: 500,
		PresenceInterval: 50 * time.Millisecond, Metrics: m})
	srv := collab.NewServer(c, nil)
	front := httptest.NewServer(srv.Handler())
	defer front.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go srv.Run(ctx, 20*time.Millisecond)

	hc := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 4 * clients, MaxIdleConns: 4 * clients}, Timeout: 20 * time.Second}
	var mu sync.Mutex
	var lat []float64
	h := &httpClient{hc: hc, base: front.URL, res: &res, mu: &mu, lat: &lat}
	docIDs := make([]string, docs)
	for d := range docIDs {
		docIDs[d] = fmt.Sprintf("load-%d", d)
		if _, err := h.do("PUT", "/docs/"+docIDs[d], "owner", map[string]string{"text": "shared notes"}, nil); err != nil {
			return res, err
		}
	}
	for i := 0; i < clients; i++ {
		for _, d := range docIDs {
			if _, err := h.do("PUT", "/docs/"+d+"/acl", "owner", map[string]string{"user": fmt.Sprintf("user-%02d", i), "role": "editor"}, nil); err != nil {
				return res, err
			}
		}
	}

	var problems []string
	addProblem := func(s string) {
		mu.Lock()
		problems = append(problems, s)
		mu.Unlock()
	}
	var done atomic.Int64
	var moved atomic.Bool
	otClients := make([]*collab.Client, clients)
	replicas := make([]*collab.Replica, clients)
	var wg sync.WaitGroup
	start := time.Now()
	for i := 0; i < clients; i++ {
		i := i
		wg.Add(1)
		go func() {
			defer wg.Done()
			user := fmt.Sprintf("user-%02d", i)
			doc := docIDs[i%docs]
			rng := rand.New(rand.NewSource(int64(i + 1)))
			cl := collab.NewClient(fmt.Sprintf("c%02d", i), 0, "shared notes")
			otClients[i] = cl
			var sites []string
			for j := i % docs; j < clients; j += docs {
				sites = append(sites, fmt.Sprintf("r%02d", j))
			}
			rep := collab.NewReplica(fmt.Sprintf("r%02d", i), sites...)
			replicas[i] = rep
			crdtNext := 0
			post := func(o *collab.Outgoing) error {
				for o != nil {
					t0 := time.Now()
					var ack struct {
						Rev int  `json:"rev"`
						Dup bool `json:"dup"`
					}
					if _, err := h.do("POST", "/docs/"+doc+"/ops", user, o, &ack); err != nil {
						return err
					}
					mu.Lock()
					lat = append(lat, float64(time.Since(t0).Microseconds())/1000)
					mu.Unlock()
					atomic.AddInt64(&res.OpsSubmitted, 1)
					o = nil
				}
				return nil
			}
			poll := func(wait int) error {
				var pr pollResp
				if _, err := h.do("GET", fmt.Sprintf("/docs/%s/ops?since=%d&wait_ms=%d", doc, cl.Rev, wait), user, nil, &pr); err != nil {
					return err
				}
				for _, e := range pr.Ops {
					out, err := cl.Receive(e.Rev, e.Client, e.Seq, e.Op)
					if err != nil {
						return err
					}
					if err := post(out); err != nil {
						return err
					}
				}
				return nil
			}
			crdtSync := func(wait int) error {
				var pr struct {
					Next int             `json:"next"`
					Ops  []collab.CRDTOp `json:"ops"`
				}
				if _, err := h.do("GET", fmt.Sprintf("/crdt/%s/ops?since=%d&wait_ms=%d", doc, crdtNext, wait), user, nil, &pr); err != nil {
					return err
				}
				for _, o := range pr.Ops {
					rep.Receive(o)
				}
				crdtNext = pr.Next
				return nil
			}
			for k := 0; k < opsPerClient; k++ {
				if err := poll(0); err != nil {
					addProblem(fmt.Sprintf("%s poll: %v", user, err))
					return
				}
				n := len(cl.Text)
				var op collab.Op
				if n > 0 && rng.Intn(4) == 0 {
					op = collab.DeleteAt(n, rng.Intn(n), 1)
				} else {
					op = collab.InsertAt(n, rng.Intn(n+1), collab.RandomText(rng, 1+rng.Intn(3)))
				}
				out, err := cl.Local(op)
				if err != nil {
					addProblem(fmt.Sprintf("%s local: %v", user, err))
					return
				}
				if err := post(out); err != nil {
					addProblem(fmt.Sprintf("%s submit: %v", user, err))
					return
				}
				// The same edit as a CRDT operation through the relay.
				var cop collab.CRDTOp
				if rl := rep.Len(); rl > 0 && rng.Intn(4) == 0 {
					cop, err = rep.Delete(rng.Intn(rl))
				} else {
					cop, err = rep.Insert(rng.Intn(rl+1), rune('a'+rng.Intn(26)))
				}
				if err == nil {
					if _, err := h.do("POST", "/crdt/"+doc+"/ops", user, map[string]any{"ops": []collab.CRDTOp{cop}}, nil); err != nil {
						addProblem(fmt.Sprintf("%s crdt push: %v", user, err))
						return
					}
					atomic.AddInt64(&res.CRDTOps, 1)
				}
				if k%3 == 0 {
					if err := crdtSync(0); err != nil {
						addProblem(fmt.Sprintf("%s crdt pull: %v", user, err))
						return
					}
				}
				if k%5 == 0 {
					if _, err := h.do("POST", "/docs/"+doc+"/presence", user, map[string]any{"client": cl.ID, "rev": cl.Rev, "pos": rng.Intn(len(cl.Text) + 1)}, nil); err != nil {
						addProblem(fmt.Sprintf("%s presence: %v", user, err))
						return
					}
				}
				// Halfway through, move one document to another server (a
				// planned rebalance) while everyone keeps typing.
				if done.Add(1) == int64(clients*opsPerClient/2) && moved.CompareAndSwap(false, true) {
					var pl struct {
						Docs []collab.PlacementView `json:"docs"`
					}
					if _, err := h.do("GET", "/admin/placement", "admin", nil, &pl); err == nil {
						for _, v := range pl.Docs {
							if v.Doc == docIDs[0] {
								to := map[string]string{"n1": "n2", "n2": "n3", "n3": "n1"}[v.Node]
								if _, err := h.do("POST", "/admin/move?doc="+docIDs[0]+"&node="+to, "admin", nil, nil); err != nil {
									addProblem(fmt.Sprintf("move: %v", err))
								} else {
									mu.Lock()
									res.Moved = fmt.Sprintf("%s: %s -> %s", docIDs[0], v.Node, to)
									mu.Unlock()
								}
							}
						}
					}
				}
			}
			// Drain: wait for our last operations to be acknowledged.
			for tries := 0; cl.State() != collab.Synchronized; tries++ {
				if tries > 200 {
					addProblem(fmt.Sprintf("%s never synchronized (%s)", user, cl.State()))
					return
				}
				if err := poll(200); err != nil {
					addProblem(fmt.Sprintf("%s drain: %v", user, err))
					return
				}
			}
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)

	// Everyone catches up with the final state.
	for i, cl := range otClients {
		if cl == nil {
			continue
		}
		doc := docIDs[i%docs]
		user := fmt.Sprintf("user-%02d", i)
		var final struct {
			Rev  int    `json:"rev"`
			Text string `json:"text"`
		}
		if _, err := h.do("GET", "/docs/"+doc, user, nil, &final); err != nil {
			addProblem(err.Error())
			continue
		}
		for cl.Rev < final.Rev {
			var pr pollResp
			if _, err := h.do("GET", fmt.Sprintf("/docs/%s/ops?since=%d", doc, cl.Rev), user, nil, &pr); err != nil {
				addProblem(err.Error())
				break
			}
			for _, e := range pr.Ops {
				if _, err := cl.Receive(e.Rev, e.Client, e.Seq, e.Op); err != nil {
					addProblem(err.Error())
				}
			}
		}
		if string(cl.Text) != final.Text {
			addProblem(fmt.Sprintf("%s diverged on %s: %d chars vs server %d", cl.ID, doc, len(cl.Text), len([]rune(final.Text))))
		}
		res.DocTexts[doc] = len([]rune(final.Text))
		// CRDT: pull everything, then compare with the first replica of the doc.
		rep := replicas[i]
		var pr struct {
			Ops []collab.CRDTOp `json:"ops"`
		}
		if _, err := h.do("GET", "/crdt/"+doc+"/ops?since=0", user, nil, &pr); err != nil {
			addProblem(err.Error())
			continue
		}
		for _, o := range pr.Ops {
			rep.Receive(o)
		}
		if first := replicas[i%docs]; rep.Text() != first.Text() || rep.Pending() != 0 {
			addProblem(fmt.Sprintf("CRDT replica %s diverged on %s", rep.Site, doc))
		}
	}
	res.Problems = problems
	res.RPS = float64(res.Requests) / res.Elapsed.Seconds()
	res.P50Ms = collab.Percentile(lat, 50)
	res.P95Ms = collab.Percentile(lat, 95)
	res.P99Ms = collab.Percentile(lat, 99)
	res.MetricsApplied = m.Ops.Value("applied")
	res.MetricsDup = m.Ops.Value("duplicate")
	res.MetricsRequests = m.Requests.Total()
	return res, nil
}

// Check returns an error if anything was wrong (never because of speed).
func (r HTTPResult) Check() error {
	var bad []string
	bad = append(bad, r.Problems...)
	if r.Errors > 0 {
		bad = append(bad, fmt.Sprintf("%d transport errors", r.Errors))
	}
	codes := make([]int, 0, len(r.Non2xx))
	for c := range r.Non2xx {
		codes = append(codes, c)
	}
	sort.Ints(codes)
	for _, c := range codes {
		bad = append(bad, fmt.Sprintf("%d responses with status %d", r.Non2xx[c], c))
	}
	if r.MetricsApplied+r.MetricsDup != float64(r.OpsSubmitted) {
		bad = append(bad, fmt.Sprintf("metrics count %v applied + %v duplicate ops, clients sent %d", r.MetricsApplied, r.MetricsDup, r.OpsSubmitted))
	}
	if r.Moved == "" {
		bad = append(bad, "the planned move did not happen")
	}
	if len(bad) > 0 {
		return fmt.Errorf("%s", strings.Join(bad, "; "))
	}
	return nil
}
