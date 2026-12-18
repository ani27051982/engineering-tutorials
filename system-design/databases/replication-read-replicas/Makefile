# Replication and read replicas lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18116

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

# Run the service on $(ADDR): a primary and 3 replicas in one process, with
# a simulated network and disks (Ctrl-C drains and stops it). Try
#   curl -i -X PUT 'http://$(ADDR)/kv/cart:7?mode=quorum' -d '1 book'
#   curl 'http://$(ADDR)/replicas'
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then a walkthrough over HTTP (stale read,
# session read, failover). Deterministic examples; checks itself.
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run
# in each commit mode.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR)
SERVE_URL = http://$(ADDR)/health

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, write cart:7 with a quorum commit (needs 2 replica acks), read it
# back as a session read with the returned X-Session-LSN, read /replicas,
# check that /metrics counts exactly one quorum commit and one session read,
# print OK, then stop the server (the trap kills it however the recipe ends).
# It refuses to start if something already answers on that address, so it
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
	    h=$$(curl -fs --max-time 10 -D - -o /dev/null -X PUT 'http://$(ADDR)/kv/cart:7?mode=quorum' --data-binary '1 book') || { echo "run-all: the quorum PUT failed" >&2; exit 1; }; \
	    tok=$$(echo "$$h" | tr -d '\r' | sed -n 's/^[Xx]-[Ss]ession-[Ll][Ss][Nn]: *//p'); \
	    [ -n "$$tok" ] || { echo "run-all: the PUT returned no X-Session-LSN" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H "X-Session-LSN: $$tok" 'http://$(ADDR)/kv/cart:7?consistency=session' | grep -q '"value":"1 book"' || { echo "run-all: the session read did not return the write" >&2; exit 1; }; \
	    curl -fs --max-time 5 'http://$(ADDR)/replicas' | grep -q '"primary":"primary"' || { echo "run-all: /replicas does not name the primary" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$m" | grep -q '^repl_commits_total{mode="quorum",result="committed"} 1$$' || { echo "run-all: /metrics does not count exactly one quorum commit" >&2; echo "$$m" | grep '^repl_commits' >&2; exit 1; }; \
	    echo "$$m" | grep -q '^repl_reads_total{consistency="session",served_by="[a-z]*"} 1$$' || { echo "run-all: /metrics does not count the session read" >&2; echo "$$m" | grep '^repl_reads' >&2; exit 1; }; \
	    echo "$$m" | grep -q '^repl_node_up{node="replica-3",role="replica"} 1$$' || { echo "run-all: replica-3 is not up" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), committed cart:7 with a quorum (X-Session-LSN $$tok), served it back to that session, and /metrics counts the commit and the read"; \
	    echo "$$m" | grep -E '^repl_(commits|reads)_total|^repl_lag_bytes' | sed 's/^/  /'; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
