package main

import (
	"net"
	"net/http"
	"regexp"
	"strings"
	"testing"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
	"tutorials/system-design/full-systems/job-scheduler/internal/clitest"
)

const jobBody = `{"tenant":"acme","name":"smoke","run_in_ms":200,"work":{"duration_ms":50}}`

func createJob(t *testing.T, base string) string {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, base+"/v1/jobs", strings.NewReader(jobBody))
	req.Header.Set("Idempotency-Key", "test-1")
	resp, body := clitest.Do(t, req)
	m := regexp.MustCompile(`"job_id": "([^"]+)"`).FindStringSubmatch(body)
	if resp.StatusCode/100 != 2 || m == nil {
		t.Fatalf("POST /v1/jobs = %d %s", resp.StatusCode, body)
	}
	return m[1]
}

// TestServerRunsAJob is the run-all smoke check: a one-off job runs once,
// its Idempotency-Key replays the same job, the cron preview follows the
// spring-forward rule, and /metrics counts the run.
func TestServerRunsAJob(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-nodes", "2", "-workers", "2", "-partitions", "8")
	clitest.WaitHTTP(t, base+"/health", 20*time.Second)
	job := createJob(t, base)
	deadline := time.Now().Add(20 * time.Second)
	for {
		if _, body := clitest.Get(t, base+"/v1/jobs/"+job+"/runs"); strings.Contains(body, `"state": "succeeded"`) {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("the run of %s did not succeed within 20 s", job)
		}
		time.Sleep(50 * time.Millisecond)
	}
	if again := createJob(t, base); again != job {
		t.Errorf("the same Idempotency-Key created job %s, want %s", again, job)
	}
	if _, body := clitest.Get(t, base+"/v1/cron/next?expr=30+2+*+*+*&tz=America/New_York&after=2026-03-07T12:00:00Z&n=2"); !strings.Contains(body, "03:00:00 EDT") {
		t.Errorf("cron preview missed the spring-forward rule: %s", body)
	}
	if _, metrics := clitest.Get(t, base+"/metrics"); !strings.Contains(metrics, "runs_finished_total{state=\"succeeded\"} 1\n") {
		t.Errorf("/metrics does not count the run:\n%s", metrics)
	}
	out := stop()
	if !strings.Contains(out, "job scheduler on "+base+": 2 scheduler nodes, 2 workers, 8 partitions, fairness wfq") ||
		!strings.Contains(out, `"msg":"request"`) || !strings.Contains(out, "stopped") {
		t.Errorf("output:\n%s", out)
	}
}

func TestQuietFIFOServer(t *testing.T) {
	addr := clitest.FreeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet", "-fairness", js.FairFIFO, "-tenant-max-running", "2")
	clitest.WaitHTTP(t, "http://"+addr+"/health", 20*time.Second)
	clitest.Get(t, "http://"+addr+"/stats")
	out := stop()
	if strings.Contains(out, `"msg"`) || !strings.Contains(out, "fairness fifo") {
		t.Errorf("output:\n%s", out)
	}
}

func TestRunReportsABusyAddress(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	if err := run(busy.Addr().String(), 1, 1, 4, js.FairWFQ, 0, 25*time.Millisecond, time.Second, time.Second, 5*time.Second, 0, true); err == nil {
		t.Error("run listened on an address that is in use")
	}
}

func TestServerRefusesAnUnknownFairness(t *testing.T) {
	result := make(chan error, 1)
	go func() {
		result <- run("127.0.0.1:0", 1, 1, 4, "bogus", 0, 25*time.Millisecond, time.Second, time.Second, 5*time.Second, 0, true)
	}()
	select {
	case err := <-result:
		if err == nil || !strings.Contains(err.Error(), "fairness") {
			t.Errorf("run with fairness bogus: %v, want an error that names the flag", err)
		}
	case <-time.After(10 * time.Second):
		t.Error("the server runs with fairness bogus")
	}
}

// A client that never finishes its request, never reads its answer or never
// comes back must not hold a connection for ever.
func TestServerHasTimeouts(t *testing.T) {
	srv := newHTTPServer(http.NotFoundHandler())
	if srv.ReadHeaderTimeout <= 0 || srv.ReadTimeout <= 0 || srv.WriteTimeout <= 0 || srv.IdleTimeout <= time.Minute {
		t.Errorf("timeouts: header %v, read %v, write %v, idle %v", srv.ReadHeaderTimeout, srv.ReadTimeout, srv.WriteTimeout, srv.IdleTimeout)
	}
}
