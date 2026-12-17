# API gateway lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# The folder is its own Go module (tutorials/system-design/patterns/api-gateway),
# so it builds and tests on its own at this depth. Unit tests sit next to the
# code (Go idiom); integration and regression tests live under tests/ behind
# build tags so `go test ./...` stays fast.
GO ?= go
PORT = 18107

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

# Run the gateway on 127.0.0.1:18107 in front of the three fake services, with
# JSON request logs, GET /health, GET /metrics and the admin API (Ctrl-C drains
# in-flight requests and stops it).
run:
	$(GO) run ./cmd/server -addr 127.0.0.1:$(PORT)

# Every worked example in turn, each checked against its golden file.
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr 127.0.0.1:$(PORT) -admin-token smoke-admin
SERVE_BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(SERVE_BASE)/metrics

# run-all: the demo (which checks itself against the goldens), then a smoke
# check of the server: start it in the background, wait up to 20 s for
# SERVE_URL to answer on loopback, get a token from the admin API, send one
# authenticated request and one public request through the gateway, check
# that /metrics counted them per route, print OK, then stop it (the trap
# kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	$(GO) run ./cmd/demo > /dev/null && echo "demo: every worked example matches its golden file"
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    tok=$$(curl -fs --max-time 5 -X POST -H 'X-Admin-Token: smoke-admin' '$(SERVE_BASE)/admin/tokens?sub=smoke' | sed -n 's/.*"token": "\(.*\)".*/\1/p'); \
	    [ -n "$$tok" ] || { echo "run-all: could not get a token from /admin/tokens" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H "Authorization: Bearer $$tok" $(SERVE_BASE)/api/v1/users/7 | grep -q '"id":"7"' || { echo "run-all: GET /api/v1/users/7 failed" >&2; exit 1; }; \
	    curl -fs -o /dev/null --max-time 5 $(SERVE_BASE)/api/v1/catalog/sku-1 || { echo "run-all: GET /api/v1/catalog/sku-1 failed" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 2 "$(SERVE_URL)"); \
	    echo "$$m" | grep -q '^gateway_requests_total{route="users-v1",code="200"} 1$$' || { echo "run-all: /metrics did not count the users request" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^gateway_requests_total{route="catalog",code="200"} 1$$' || { echo "run-all: /metrics did not count the catalog request" >&2; exit 1; }; \
	    echo "OK: the gateway answered $(SERVE_URL), issued a token, routed GET /api/v1/users/7 and /api/v1/catalog/sku-1 and counted both per route"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
