# Back-pressure lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18130

.PHONY: test-unit test-integration test-regression test golden run demo run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 ./...

test-integration:
	$(GO) test -count=1 -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the ingestion API and its pipeline on $(ADDR) (Ctrl-C drains and
# stops it). Slow the sink down with
#   curl -X POST 'http://$(ADDR)/admin/sink?slots=4&latency_ms=50'
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then the HTTP service overloaded on purpose
# (deterministic, checks itself, finishes on its own).
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored),
# with small queues so they fill quickly, and writes two request bodies there.
SERVE_PREP = $(GO) build -o bin/server ./cmd/server && \
	awk 'BEGIN{printf "["; for (i = 0; i < 200; i++) printf "%s{\"key\":\"k%d\"}", (i ? "," : ""), i; printf "]"}' > bin/ev200.json && \
	awk 'BEGIN{printf "["; for (i = 0; i < 50; i++) printf "%s{\"key\":\"k%d\"}", (i ? "," : ""), i; printf "]"}' > bin/ev50.json
SERVE_CMD = bin/server -quiet -addr $(ADDR) -entry 50 -stage 16 -submit-wait 50ms -edge-rate 100 -edge-burst 200
SERVE_URL = http://$(ADDR)/health
POST = curl -s -o /dev/null -w '%{http_code}' --max-time 10 -X POST http://$(ADDR)/events

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, post one event (202), post 200 events twice as a noisy tenant
# (the second gets 429 from its own token bucket), pause the sink and post
# batches of 50 as another tenant until the pipeline answers 503 with
# Retry-After, check that /metrics shows the entry queue full, the
# rejected events and the writer's concurrency limit, resume the sink, print
# OK, then stop the server (the trap kills it however the recipe ends). It
# refuses to start if something already answers on that address, so it
# never checks the wrong server.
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
	    curl -fs --max-time 5 -X POST -H 'X-Tenant: t1' -d '{"key":"order-1"}' http://$(ADDR)/events | grep -q '"accepted":1' || { echo "run-all: POST /events did not accept one event" >&2; exit 1; }; \
	    c=$$($(POST) -H 'X-Tenant: noisy' --data-binary @bin/ev200.json); [ "$$c" = 202 ] || { echo "run-all: the noisy tenant's first 200 events got $$c, want 202" >&2; exit 1; }; \
	    c=$$($(POST) -H 'X-Tenant: noisy' --data-binary @bin/ev200.json); [ "$$c" = 429 ] || { echo "run-all: the noisy tenant's next 200 events got $$c, want 429" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST "http://$(ADDR)/admin/sink?pause=true" >/dev/null || { echo "run-all: could not pause the sink" >&2; exit 1; }; \
	    n=0; c=; while [ $$n -lt 4 ] && [ "$$c" != 503 ]; do c=$$($(POST) -H 'X-Tenant: t2' --data-binary @bin/ev50.json); n=$$((n+1)); done; \
	    [ "$$c" = 503 ] || { echo "run-all: a paused sink never made POST /events answer 503 (last $$c)" >&2; exit 1; }; \
	    curl -s -D - -o /dev/null --max-time 10 -X POST -H 'X-Tenant: t3' -d '{"key":"x"}' http://$(ADDR)/events | grep -qi '^retry-after: 1' || { echo "run-all: the 503 had no Retry-After" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$m" | grep -q '^pipeline_queue_depth{stage="entry"} 50$$' || { echo "run-all: /metrics does not show the entry queue full" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^pipeline_messages_total{outcome="rejected_full"} [1-9]' || { echo "run-all: /metrics shows no rejected events" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^sink_concurrency_limit [1-9]' || { echo "run-all: /metrics has no sink_concurrency_limit" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST "http://$(ADDR)/admin/sink?pause=false" >/dev/null || { echo "run-all: could not resume the sink" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), accepted an event, sent the noisy tenant 429, answered 503 with Retry-After when the paused sink filled every queue, and showed it in /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
