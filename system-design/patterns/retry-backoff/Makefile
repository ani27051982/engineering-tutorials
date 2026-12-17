# Retry with backoff lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# The folder is self-contained: its own go.mod (module
# tutorials/system-design/patterns/retry-backoff), no workspace, no shared
# files. Unit tests sit next to the code (Go idiom); integration and
# regression tests live under tests/ behind build tags.
GO ?= go
ADDR = 127.0.0.1:18104

.PHONY: test-unit test-integration test-regression test golden run run-all load-test demo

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

# The client/server pair on 127.0.0.1:18104 with JSON logs (Ctrl-C stops it).
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example plus the live HTTP checks; finishes on its own.
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR)
SERVE_URL = http://$(ADDR)/health

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for GET /health on loopback,
# inject two 503s, call GET /call (the retrying client calls the server and
# must succeed on the third attempt), check that GET /metrics counted the
# attempts and retries on both sides, print OK, then stop it (the trap kills
# it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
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
	    curl -fs -o /dev/null --max-time 5 -X POST "http://$(ADDR)/admin/fault?mode=503&count=2" || { echo "run-all: POST /admin/fault failed" >&2; exit 1; }; \
	    curl -fs --max-time 10 "http://$(ADDR)/call?policy=full-jitter&attempts=4&base_ms=10&cap_ms=50" | grep -q '"attempts":3' || { echo "run-all: GET /call did not succeed on the third attempt" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 2 "http://$(ADDR)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^retry_client_attempts_total{result="503"} 2$$' || { echo "run-all: /metrics did not count the client attempts" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^retry_client_retries_total{reason="status_503"} 2$$' || { echo "run-all: /metrics did not count the retries" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^retry_server_retried_requests_total{route="/work"} 2$$' || { echo "run-all: /metrics did not count the retries the server saw" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), GET /call succeeded after two 503s and /metrics counted 3 attempts and 2 retries on both sides"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
