# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
#
# Author: Animesh Kumar Dubey
GO ?= go

.PHONY: test-unit test-integration test-regression test golden run serve run-all load-test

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

# Crawl the built-in test site on 127.0.0.1 with a simulated clock and print the result.
run:
	$(GO) run ./cmd/crawl -demo

# The demo crawl with metrics and JSON logs, then the status server on
# 127.0.0.1:18016 (/metrics, /status, /healthz) until Ctrl-C.
serve:
	$(GO) run ./cmd/crawl -serve

# The deterministic simulation (1, 4 and 16 nodes, and the URL-hash
# anti-pattern) on a virtual clock, then a short real HTTP run on 127.0.0.1
# that checks correctness only. Fails if the real run breaks a rule.
load-test:
	$(GO) run ./cmd/loadtest

# The status server runs until stopped, so run-all builds it into bin/
# (git-ignored) and checks that it starts, finishes the demo crawl and
# answers GET /metrics.
SERVE_PREP = $(GO) build -o bin/crawl ./cmd/crawl
SERVE_CMD = bin/crawl -serve -quiet -addr 127.0.0.1:18016
SERVE_BASE = http://127.0.0.1:18016
SERVE_URL = $(SERVE_BASE)/metrics

# run-all: the demo, then a smoke check of the status server: start it in
# the background, wait up to 20 s for the demo crawl to be recorded, check
# /healthz and that /metrics counted the 15 pages fetched with a 2xx and the
# 16 fetch latencies, print OK, then stop it (the trap kills it however the
# recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
run-all:
	$(GO) run ./cmd/crawl -demo > /dev/null
	@echo "OK: the demo crawl finished"
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) 2>/dev/null & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs --max-time 2 "$(SERVE_BASE)/status" 2>/dev/null | grep -q '"crawls_finished":1'; then \
	    curl -fs -o /dev/null --max-time 2 "$(SERVE_BASE)/healthz" || { echo "run-all: /healthz failed" >&2; exit 1; }; \
	    curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '^crawler_fetches_total{status="2xx"} 15$$' || { echo "run-all: /metrics did not count 15 pages fetched" >&2; exit 1; }; \
	    curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '^crawler_fetch_duration_seconds_count 16$$' || { echo "run-all: /metrics has no fetch latency histogram" >&2; exit 1; }; \
	    echo "OK: $(SERVE_BASE) finished the demo crawl, /healthz answered and /metrics counted 15 pages fetched with a 2xx"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: the demo crawl was not recorded at $(SERVE_BASE)/status within 20 s" >&2; exit 1
