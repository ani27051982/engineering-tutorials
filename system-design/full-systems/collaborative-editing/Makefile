# Collaborative-editing lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18148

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

# Run 3 document servers behind one API on $(ADDR) (Ctrl-C stops it). The
# document "welcome" exists already: alice owns it, bob edits, carol
# comments, dave views.
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn (deterministic, checks itself).
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR)
SERVE_URL = http://$(ADDR)/health
DOC = http://$(ADDR)/docs/welcome

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, send one edit as bob (an editor) and check it is acknowledged,
# check that dave (a viewer) gets 403, crash the document's owner, wait up to
# 10 s for another server to take over when the lease expires, check that the
# acknowledged edit survived, resend it and check it is not applied twice,
# check /metrics for the failover and the op outcomes, print OK, then stop
# the server (the trap kills it however the recipe ends). It refuses to start
# if something already answers on that address, so it never checks the
# wrong server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	op='{"client":"smoke","seq":1,"rev":0,"op":[12,"!"]}'; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    out=$$(curl -fs --max-time 5 -X POST -H 'X-User: bob' -d "$$op" "$(DOC)/ops") || { echo "run-all: bob's edit failed" >&2; exit 1; }; \
	    node=$$(echo "$$out" | sed -n 's/.*"node":"\([a-z0-9]*\)".*/\1/p'); \
	    echo "$$out" | grep -q '"rev":1' && [ -n "$$node" ] || { echo "run-all: unexpected answer to bob's edit: $$out" >&2; exit 1; }; \
	    code=$$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -X POST -H 'X-User: dave' -d '{"client":"d","seq":1,"rev":1,"op":[13,"?"]}' "$(DOC)/ops"); \
	    [ "$$code" = 403 ] || { echo "run-all: a viewer's edit got $$code, want 403" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST "http://$(ADDR)/admin/crash?node=$$node" >/dev/null || { echo "run-all: could not crash $$node" >&2; exit 1; }; \
	    j=0; doc=; while [ $$j -lt 40 ]; do \
	      doc=$$(curl -fs --max-time 5 -H 'X-User: alice' "$(DOC)") && break; sleep 0.25; j=$$((j+1)); \
	    done; \
	    echo "$$doc" | grep -q '"text":"Hello, world!"' || { echo "run-all: no new owner with the acknowledged edit within 10 s: $$doc" >&2; exit 1; }; \
	    out=$$(curl -fs --max-time 5 -X POST -H 'X-User: bob' -d "$$op" "$(DOC)/ops") || { echo "run-all: resend failed" >&2; exit 1; }; \
	    echo "$$out" | grep -q '"dup":true' || { echo "run-all: the resend was not recognised as a duplicate: $$out" >&2; exit 1; }; \
	    new=$$(echo "$$out" | sed -n 's/.*"node":"\([a-z0-9]*\)".*/\1/p'); \
	    metrics=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$metrics" | grep -q "^collab_failovers_total{to=\"$$new\"} 1$$" || { echo "run-all: /metrics does not show the failover to $$new" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q '^collab_ops_total{outcome="applied"} 1$$' || { echo "run-all: /metrics does not count 1 applied op" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q '^collab_ops_total{outcome="duplicate"} 1$$' || { echo "run-all: /metrics does not count the duplicate" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q '^collab_ops_total{outcome="forbidden"} 1$$' || { echo "run-all: /metrics does not count the forbidden op" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), acknowledged bob's edit on $$node, refused dave's (403), failed over to $$new when $$node crashed with the edit intact, recognised the resend as a duplicate, and /metrics shows the failover"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
