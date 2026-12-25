# Cell-based architecture lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod, standard library only).
GO ?= go
ADDR = 127.0.0.1:18156

.PHONY: test-unit test-integration test-regression test test-race golden run demo run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 -timeout 180s ./...

test-integration:
	$(GO) test -count=1 -timeout 180s -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -timeout 180s -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# The unit tests of the system and the integration tests under the race
# detector (needs a C compiler).
test-race:
	$(GO) test -race -count=1 -timeout 600s -tags integration . ./tests/integration/

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the system: the router on $(ADDR), a map store and four cells behind it.
# Login tokens are written to bin/logins.env (git-ignored, readable by you
# only, worthless once the server has stopped). Ctrl-C stops it. In another
# terminal:
#   . bin/logins.env
#   curl -s -H "Authorization: Bearer $$ACME" http://$(ADDR)/v1/orders \
#     -H "Idempotency-Key: order-1" -d '{"item":"paper","cents":1200}'
run:
	@mkdir -p bin
	$(GO) run ./cmd/server -addr $(ADDR) -lab -dir bin -logins bin/logins.env

# Every worked example in turn (virtual clock, checks itself).
demo:
	$(GO) run ./cmd/demo

# The load simulation (virtual clock, deterministic), then a short real HTTP
# run with live moves and a cell that is killed.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = mkdir -p bin && $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -lab -addr $(ADDR) -logins bin/run-all.env
SERVE_URL = http://$(ADDR)/health

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, check that a call without a login is refused, place an order for
# acme, move acme to another cell and find the same order there with the same
# key, kill the cell of globex and see that globex is refused while acme is
# served; check /metrics, print OK, then stop the server (the trap stops it
# however the recipe ends). It refuses to start if something already answers
# on that address, so it never checks the wrong server.
run-all: demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	fail() { echo "run-all: $$1" >&2; exit 1; }; \
	get() { curl -s --max-time 10 -H "Authorization: Bearer $$1" http://$(ADDR)$$2; }; \
	post() { curl -s --max-time 10 -H "Authorization: Bearer $$1" -H "Idempotency-Key: k1" -d "$$3" http://$(ADDR)$$2; }; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  fail "something already answers on $(SERVE_URL); stop it first"; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    . ./bin/run-all.env; \
	    get wrong /v1/total | grep -q '"reason":"login"' || fail "a call without a login was not refused"; \
	    post "$$ACME" /v1/orders '{"item":"paper","cents":1200}' | grep -q '"id":"acme-1"' || fail "the order was not taken"; \
	    post "$$OPERATOR" /ops/move '{"customer":"acme","cell":"cell-4"}' | grep -q '"state":"cleaning"' || fail "the move failed"; \
	    post "$$ACME" /v1/orders '{"item":"paper","cents":1200}' | grep -q '"id":"acme-1"' || fail "the key did not move along"; \
	    get "$$ACME" /v1/total | grep -q '"orders":1,' || fail "the order was lost or doubled by the move"; \
	    post "$$OPERATOR" /ops/kill '{"cell":"cell-2"}' | grep -q '"status":"ok"' || fail "the cell could not be killed"; \
	    get "$$GLOBEX" /v1/total | grep -q '"reason":"cell_unavailable"' || fail "globex got an answer from a dead cell"; \
	    get "$$ACME" /v1/total | grep -q '"orders":1,' || fail "a dead cell hit a customer of another one"; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^cell_customers{cell="cell-4",state="active"}' || fail "/metrics does not show the cells"; \
	    echo "OK: the server answered $(SERVE_URL), refused a call without a login, moved acme with its order and its key, and served acme while the cell of globex was dead"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || fail "the server exited before answering $(SERVE_URL)"; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	fail "no answer from $(SERVE_URL) within 20 s"
