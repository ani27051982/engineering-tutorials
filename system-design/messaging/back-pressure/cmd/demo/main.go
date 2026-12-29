// Command demo walks through every worked example of the lesson and prints
// what happens, then runs the HTTP service on loopback, overloads it on
// purpose and checks that back-pressure reaches the caller.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples run on a virtual clock or in fixed steps and are the same
// scripts as the golden files in tests/regression/golden, so the output
// never changes. The HTTP part checks itself: it exits with status 1 if the
// service does not behave as described.
//
// Author: Animesh Kumar Dubey
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
	"tutorials/system-design/messaging/back-pressure/internal/scenarios"
	"tutorials/system-design/messaging/back-pressure/internal/sim"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
}

// view turns a scenario result into generic JSON values for printing.
func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func rows(v any) []map[string]any {
	var out []map[string]any
	for _, r := range v.([]any) {
		out = append(out, r.(map[string]any))
	}
	return out
}

func header(n int, title string) { fmt.Printf("\n== %d. %s\n", n, title) }

func run() error {
	noBackPressure()
	blockingAndDrops()
	credits()
	rateControl()
	concurrencyAndBatching()
	broker()
	return httpWalkthrough()
}

func noBackPressure() {
	g := view(scenarios.NoBackPressure())
	header(1, "no back-pressure: "+g["workload"].(string))
	fmt.Println("Little's law: wait = queue depth / throughput (measured -1: the message was lost in the crash)")
	for _, r := range rows(g["littles_law"]) {
		fmt.Printf("  t=%2.0f s  depth %6.0f  predicted wait %6.0f ms  measured %8.1f ms  memory %5.1f MB\n",
			r["at_s"], r["queue_depth"], r["predicted_wait_ms"], r["measured_wait_ms"], r["memory_mb"])
	}
	for _, k := range []string{"unbounded", "with_client_retries"} {
		r := g[k].(map[string]any)
		fmt.Printf("  %-20s delivered %6.0f of %.0f, lost %6.0f, crashes %.0f (first at %.1f s), goodput 10-30 s %4.0f/s, sends per message %.2f\n",
			k, r["delivered"], r["offered"], r["lost"], r["crashes"], r["first_crash_at_s"], r["goodput_10_30_s_per_s"], r["sends_per_message"])
	}
}

func blockingAndDrops() {
	g := view(scenarios.BlockingAndDrops())
	header(2, "bounded queues: blocking propagates upstream, drops lose data")
	fmt.Println(g["propagation_setup"])
	for _, r := range rows(g["propagation"]) {
		blocked := ""
		if b, ok := r["blocked"]; ok {
			blocked = "  blocked: " + fmt.Sprint(b)
		}
		fmt.Printf("  tick %2.0f  entry %.0f enrich %.0f sink %.0f  written %.0f  producer %s%s\n",
			r["tick"], r["entry"], r["enrich"], r["sink"], r["written"], r["producer"], blocked)
	}
	fmt.Println(g["burst_setup"])
	for _, r := range rows(g["burst"]) {
		fmt.Printf("  %-32s kept %v lost %v: %s\n", r["policy"], r["kept_in_order"], r["lost"], r["comment"])
	}
}

func credits() {
	g := view(scenarios.CreditFlowControl())
	header(3, "credit-based flow control: request(n) and HTTP/2-style windows")
	fmt.Println(g["demand_setup"])
	for _, r := range rows(g["demand"]) {
		fmt.Printf("  tick %2.0f  %-34s credits %.0f  buffer %.0f  processed %.0f\n", r["tick"], r["event"], r["credits"], r["subscriber_buffer"], r["processed"])
	}
	fmt.Println(g["window_setup"])
	fmt.Println("  bound: the smaller of window/RTT and what the receiver can process")
	for _, r := range rows(g["window"]) {
		fmt.Printf("  window %3.0f KiB: bound %4.0f msg/s, measured %6.1f msg/s, %3.0f WINDOW_UPDATEs, peak receiver buffer %3.0f\n",
			r["window_kib"], r["bound_per_s"], r["measured_per_s"], r["window_updates"], r["peak_receiver_buffer"])
	}
	fmt.Printf("  bandwidth-delay product for 1,000 msg/s at 40 ms: %.0f messages\n", g["bdp_for_1000_per_s"])
}

func rateControl() {
	g := view(scenarios.RateControl())
	header(4, "rate control: AIMD at the producer, 429 + Retry-After at the edge")
	fmt.Println(g["aimd_setup"])
	for _, r := range rows(g["aimd_phases"]) {
		fmt.Printf("  %2.0f-%2.0f s  capacity %4.0f/s  average rate %6.1f/s (%.0f%%)  max queue %5.1f  decreases %.0f\n",
			r["from_s"], r["to_s"], r["capacity"], r["avg_rate"], r["utilisation_pct"], r["max_queue"], r["decreases"])
	}
	fmt.Println(g["edge_setup"])
	for _, r := range rows(g["edge"]) {
		fmt.Printf("  %-48s 429s %6.0f  requests/msg %5.2f  delivered %5.0f  lost %4.0f  p99 %7.0f ms\n",
			r["clients"], r["rejected_429"], r["requests_per_message"], r["delivered"], r["lost"], r["p99_ms"])
	}
}

func concurrencyAndBatching() {
	g := view(scenarios.SinkConcurrencyAndBatching())
	header(5, "adaptive concurrency at the sink, and batching")
	fmt.Println(g["vegas_setup"])
	for _, r := range rows(g["vegas_steps"]) {
		fmt.Printf("  RTT %2.0f ms -> limit %2.0f  (%s)\n", r["rtt_ms"], r["limit_after"], r["why"])
	}
	fmt.Println(g["gradient_setup"])
	for _, r := range rows(g["gradient_steps"]) {
		fmt.Printf("  RTT %2.0f ms -> limit %2.0f  (%s)\n", r["rtt_ms"], r["limit_after"], r["why"])
	}
	fmt.Println(g["batch_setup"])
	for _, r := range rows(g["batches"]) {
		fmt.Printf("  batch %3.0f linger %3.0f ms: capacity %6.0f/s  throughput %5.1f/s  avg batch %6.2f  p50 %8.1f ms  p99 %8.1f ms\n",
			r["batch_size"], r["linger_ms"], r["writer_capacity_per_s"], r["throughput_per_s"], r["avg_batch"], r["p50_ms"], r["p99_ms"])
	}
}

func broker() {
	g := view(scenarios.BrokerAndPartitions())
	header(6, "back-pressure across a broker: pause partitions, hot partition, rebalancing")
	fmt.Println(g["setup"])
	for _, r := range rows(g["rows"]) {
		fmt.Printf("  %-56s lag at 20 s %v, hot lag +%.0f/s, others max %.0f, pauses %.0f\n",
			r["name"], r["lag_per_partition_at_20s"], r["hot_partition_lag_growth_per_s"], r["max_lag_other_partitions"], r["pauses"])
	}
	fmt.Printf("  adding a 3rd consumer: range moves %v partitions %v, sticky moves %v %v\n",
		g["range_moved"], g["range_assignment_3"], g["sticky_moved"], g["sticky_assignment_3"])
}

// post sends events as tenant and returns the status, the decoded body
// and the Retry-After header.
func post(url, tenant string, n int, from int) (int, bp.SubmitResponse, string, error) {
	evs := make([]bp.Event, n)
	for i := range evs {
		evs[i] = bp.Event{Key: fmt.Sprintf("order-%d", from+i)}
	}
	body, _ := json.Marshal(evs)
	req, _ := http.NewRequest(http.MethodPost, url+"/events", bytes.NewReader(body))
	req.Header.Set("X-Tenant", tenant)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return 0, bp.SubmitResponse{}, "", err
	}
	defer resp.Body.Close()
	var sr bp.SubmitResponse
	data, _ := io.ReadAll(resp.Body)
	_ = json.Unmarshal(data, &sr)
	return resp.StatusCode, sr, resp.Header.Get("Retry-After"), nil
}

func metric(url, name, filter string) float64 {
	resp, err := http.Get(url + "/metrics")
	if err != nil {
		return -1
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return sim.SumMetricWhere(string(data), name, filter)
}

func eventually(cond func() bool) bool {
	for i := 0; i < 500; i++ {
		if cond() {
			return true
		}
		time.Sleep(5 * time.Millisecond)
	}
	return false
}

func httpWalkthrough() error {
	header(7, "the HTTP service on loopback (checks itself)")
	clock := bp.NewManualClock(bp.Epoch)
	var logs bytes.Buffer
	sink := bp.NewSink(bp.SinkConfig{Slots: 4, Base: time.Millisecond})
	svc, err := bp.NewService(bp.ServiceConfig{
		Pipeline: bp.PipelineConfig{EntryPolicy: bp.Block, EntryCapacity: 8, StageCapacity: 4, EnrichWorkers: 2,
			Limit: &bp.StaticLimit{N: 2}, Sink: sink, WriteTimeout: time.Minute},
		EdgeRate: 50, EdgeBurst: 40, SubmitWait: time.Second, Clock: clock,
		Logger: slog.New(slog.NewJSONHandler(&logs, nil)),
	})
	if err != nil {
		return err
	}
	svc.Start()
	defer svc.Stop()
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	fmt.Println("block entry of 8, 4 between stages, 2 enrich workers, static writer limit 2; edge limit 50 events/s per tenant, burst 40")

	code, sr, _, err := post(srv.URL, "a", 40, 0)
	if err != nil || code != http.StatusAccepted || sr.Accepted != 40 {
		return fmt.Errorf("tenant a's first 40 events: status %d %+v %v, want 202 with 40 accepted", code, sr, err)
	}
	fmt.Printf("  tenant a posts 40 events: %d, accepted %d\n", code, sr.Accepted)
	code, sr, ra, _ := post(srv.URL, "a", 1, 40)
	if code != http.StatusTooManyRequests || ra != "1" {
		return fmt.Errorf("tenant a's 41st event: status %d Retry-After %q, want 429 and 1", code, ra)
	}
	fmt.Printf("  tenant a posts 1 more at once: %d Too Many Requests, Retry-After %s s (its bucket is empty; other tenants are not affected)\n", code, ra)
	clock.Advance(time.Second)
	if code, _, _, _ = post(srv.URL, "a", 1, 40); code != http.StatusAccepted {
		return fmt.Errorf("after 1 s tenant a got %d, want 202", code)
	}
	fmt.Println("  one second later (virtual clock) the same event is accepted: 202")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := svc.Drain(ctx); err != nil {
		return err
	}

	sink.Pause()
	fmt.Println("  the sink stops writing; tenant b posts one event at a time until the service pushes back")
	accepted := 0
	for i := 0; i < 100; i++ {
		code, sr, ra, err = post(srv.URL, "b", 1, 100+i)
		if err != nil {
			return err
		}
		if code != http.StatusAccepted {
			break
		}
		accepted++
	}
	if code != http.StatusServiceUnavailable || ra != "1" || sr.Rejected != 1 {
		return fmt.Errorf("a full pipeline answered %d %+v Retry-After %q, want 503 with 1 rejected and Retry-After 1", code, sr, ra)
	}
	fmt.Printf("  %d events accepted, then %d Service Unavailable, Retry-After %s s, request id %s\n", accepted, code, ra, sr.RequestID)
	want := 8 + 4 + 4 + 2 + 2 + 1 + 1 // entry, enrich queue, sink queue, enrich workers, in flight, ingest and writer each holding one
	if accepted != want {
		return fmt.Errorf("%d events fitted in the pipeline, want %d", accepted, want)
	}
	for _, c := range []struct {
		name, filter string
		want         float64
	}{
		{"pipeline_queue_depth", `stage="entry"`, 8},
		{"pipeline_queue_depth", `stage="enrich"`, 4},
		{"pipeline_queue_depth", `stage="sink"`, 4},
		{"pipeline_credits_available", "", 0},
		{"sink_inflight", "", 2},
	} {
		if got := metric(srv.URL, c.name, c.filter); got != c.want {
			return fmt.Errorf("%s{%s} = %v, want %v", c.name, c.filter, got, c.want)
		}
	}
	fmt.Println("  /metrics: every queue full (entry 8, enrich 4, sink 4), 0 credits left, 2 writes in flight: back-pressure reached the caller")
	for _, line := range strings.Split(logs.String(), "\n") {
		if strings.Contains(line, `"status":503`) {
			fmt.Println("  log:", line)
			break
		}
	}

	sink.Resume()
	if err := svc.Drain(ctx); err != nil {
		return err
	}
	total := float64(40 + 1 + accepted)
	if !eventually(func() bool { return metric(srv.URL, "pipeline_messages_total", `outcome="delivered"`) == total }) {
		return fmt.Errorf("delivered %v, want %v", metric(srv.URL, "pipeline_messages_total", `outcome="delivered"`), total)
	}
	fmt.Printf("  the sink resumes: all %.0f accepted events written, none lost (the rejected ones are still the caller's to resend)\n", total)
	fmt.Println("OK: the edge answered 429, the full pipeline answered 503 with Retry-After, /metrics showed where it filled up, and nothing was lost")
	return nil
}
