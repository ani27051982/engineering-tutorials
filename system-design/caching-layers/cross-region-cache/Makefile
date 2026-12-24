# Cross-region cache lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18152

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

# Run the service on $(ADDR): three regions in one process, us-east being the
# main one, replication lag 2 s (Ctrl-C drains and stops it). Try
#   curl -X PUT -d hello 'http://$(ADDR)/regions/eu-west/items/item-1'
#   curl 'http://$(ADDR)/regions/ap-south/items/item-1?mode=none'
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then the same over HTTP (deterministic,
# checks itself, finishes on its own).
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR) -lag 3s
SERVE_URL = http://$(ADDR)/health
ITEM = http://$(ADDR)/regions

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background with a lag of 3 s, wait up to 20 s for SERVE_URL
# to answer on loopback, cache item-1 in ap-south, write it from eu-west,
# check that eu-west's marker sends a read to the main region, that ap-south
# still has the old value for a user without a token and the new one for the
# writer's token, check the counters in /metrics, print OK, then stop the
# server (the trap kills it however the recipe ends). It refuses to start if
# something already answers on that address, so it never checks the wrong
# server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	fail() { echo "run-all: $$1" >&2; exit 1; }; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  fail "something already answers on $(SERVE_URL); stop it first"; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs --max-time 5 '$(ITEM)/ap-south/items/item-1' | grep -q '"source":"local"' || fail "ap-south did not read its replica"; \
	    token=$$(curl -fs --max-time 5 -o /dev/null -D - -X PUT -d 'new value' '$(ITEM)/eu-west/items/item-1' | tr -d '\r' | sed -n 's/^X-Freshness-Token: //p'); \
	    [ -n "$$token" ] || fail "the write returned no token"; \
	    curl -fs --max-time 5 '$(ITEM)/eu-west/items/item-1' | grep -q '"why":"marker"' || fail "the marker did not send the read to the main region"; \
	    curl -fs --max-time 5 '$(ITEM)/ap-south/items/item-1' | grep -q '"stale":true' || fail "ap-south should still have the old value"; \
	    curl -fs --max-time 5 -H "X-Freshness-Token: $$token" '$(ITEM)/ap-south/items/item-1' | grep -q '"value":"new value".*"why":"token"' || fail "the token did not get the new value"; \
	    m=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$m" | grep -q '^cache_main_reads_total{region="ap-south",why="token"} 1$$' || fail "/metrics does not show the token's read"; \
	    echo "$$m" | grep -q '^cache_main_reads_total{region="eu-west",why="marker"} 1$$' || fail "/metrics does not show the marker's read"; \
	    echo "$$m" | grep -q '^cache_stale_reads_total{region="ap-south",source="cache"} 1$$' || fail "/metrics does not count the stale read"; \
	    echo "OK: the server answered $(SERVE_URL); after a write in eu-west the marker and the token each sent one read to the main region, and one read without either was stale"; \
	    echo "$$m" | grep -E '^cache_(reads|main_reads|stale_reads)_total' | sed 's/^/  /'; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || fail "the server exited before answering $(SERVE_URL)"; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	fail "no answer from $(SERVE_URL) within 20 s"
