# Distributed job scheduler lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags. `go test ./...` also tests the commands:
# cmd/golden and cmd/loadtest each run the whole simulated day, which takes most
# of the time (hence the generous limits: a busy machine needs minutes). The
# folder is its own Go module (go.mod, standard library only).
GO ?= go
ADDR = 127.0.0.1:18149

.PHONY: test-unit test-integration test-regression test golden run demo run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 -timeout 900s ./...

test-integration:
	$(GO) test -count=1 -timeout 300s -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -timeout 900s -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the scheduler (3 scheduler nodes, 8 workers, in-memory database) on
# $(ADDR); Ctrl-C stops it. Try: go run ./cmd/server -fairness fifo
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn (virtual clock, checks itself).
demo:
	$(GO) run ./cmd/demo

# One simulated day (virtual clock, deterministic), the due-index
# comparison, then a short real HTTP run with a scheduler crash.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR)
SERVE_URL = http://$(ADDR)/health
JOB_BODY = {"tenant":"acme","name":"smoke","run_in_ms":200,"work":{"duration_ms":50}}

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, create a one-off job with an Idempotency-Key, wait until its run
# succeeded, check that the same key returns the same job, ask the cron
# preview for a 02:30 New York job on the spring-forward day (03:00 EDT),
# check that /metrics counts the run, print OK, then stop the server (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    job=$$(curl -fs --max-time 5 -X POST -H 'Idempotency-Key: run-all-1' -d '$(JOB_BODY)' http://$(ADDR)/v1/jobs | sed -n 's/.*"job_id": "\([^"]*\)".*/\1/p'); \
	    [ -n "$$job" ] || { echo "run-all: POST /v1/jobs did not create a job" >&2; exit 1; }; \
	    ok=; j=0; while [ $$j -lt 50 ]; do \
	      if curl -fs --max-time 2 http://$(ADDR)/v1/jobs/$$job/runs | grep -q '"state": "succeeded"'; then ok=1; break; fi; \
	      sleep 0.1; j=$$((j+1)); \
	    done; \
	    [ -n "$$ok" ] || { echo "run-all: the run of $$job did not succeed within 5 s" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST -H 'Idempotency-Key: run-all-1' -d '$(JOB_BODY)' http://$(ADDR)/v1/jobs | grep -q "\"job_id\": \"$$job\"" || { echo "run-all: the same Idempotency-Key created a second job" >&2; exit 1; }; \
	    curl -fs --max-time 5 'http://$(ADDR)/v1/cron/next?expr=30+2+*+*+*&tz=America/New_York&after=2026-03-07T12:00:00Z&n=2' | grep -q '03:00:00 EDT' || { echo "run-all: the cron preview missed the spring-forward rule" >&2; exit 1; }; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^runs_finished_total{state="succeeded"} 1$$' || { echo "run-all: /metrics does not count the run" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), ran a one-off job once, replayed its Idempotency-Key, previewed a DST day and counted the run in /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
