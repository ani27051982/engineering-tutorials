# Same four targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
GO ?= go

.PHONY: test-unit test-integration test-regression test golden run run-all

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

# Run a five-node Raft election demo in real time with a /status endpoint per node.
run:
	$(GO) run ./cmd/demo

# cmd/demo runs until Ctrl-C, so run-all builds it into bin/ (git-ignored) and checks that node 1 answers.
SERVE_PREP = $(GO) build -o bin/demo ./cmd/demo
SERVE_CMD = bin/demo
SERVE_URL = http://127.0.0.1:8081/healthz

# Smoke check behind run-all: start the server in the background, wait up to
# 20 s for SERVE_URL to answer 2xx on loopback, print OK, then stop it (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then echo "OK: the server answered $(SERVE_URL)"; exit 0; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
