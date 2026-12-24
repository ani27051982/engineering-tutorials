# Permission service lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod, standard library only).
GO ?= go
ADDR = 127.0.0.1:18155

.PHONY: test-unit test-integration test-regression test test-race golden run demo run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 -timeout 180s ./...

test-integration:
	$(GO) test -count=1 -timeout 180s -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -timeout 180s -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# The unit tests of the service and the integration tests under the race
# detector (needs a C compiler).
test-race:
	$(GO) test -race -count=1 -timeout 600s -tags integration . ./tests/integration/

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the service: the gateway on $(ADDR), three regions behind it. Login
# tokens for the lesson's apps are written to bin/logins.env (git-ignored,
# readable by you only, worthless once the server has stopped). Ctrl-C stops
# it. In another terminal:
#   . bin/logins.env
#   curl -s -H "Authorization: Bearer $$DOCS" http://$(ADDR)/v1/check \
#     -d '{"object":"doc:roadmap","relation":"viewer","user":"user:bob","explain":true}'
run:
	@mkdir -p bin
	$(GO) run ./cmd/server -addr $(ADDR) -lab -logins bin/logins.env

# Every worked example in turn (virtual clock, checks itself).
demo:
	$(GO) run ./cmd/demo

# The load simulation (virtual clock, deterministic), then a short real HTTP
# run in which a check server dies.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = mkdir -p bin && $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR) -logins bin/run-all.env
SERVE_URL = http://$(ADDR)/health

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, check that a call without a login is refused, that Bob may view
# doc:roadmap through a group, take that away, save content with a content
# check, and check that Bob is refused in the farthest region with the
# content's token; check /metrics, print OK, then stop the server (the trap
# stops it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	fail() { echo "run-all: $$1" >&2; exit 1; }; \
	post() { curl -s --max-time 5 -H "Authorization: Bearer $$2" -H "X-Region: $$3" -d "$$4" http://$(ADDR)/v1/$$1; }; \
	bob='"object":"doc:roadmap","relation":"viewer","user":"user:bob"'; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  fail "something already answers on $(SERVE_URL); stop it first"; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    . ./bin/run-all.env; \
	    post check wrong us-east "{$$bob}" | grep -q '"allowed":false,"reason":"login"' || fail "a call without a login was not refused"; \
	    post check "$$DOCS" us-east "{$$bob}" | grep -q '^{"allowed":true}' || fail "Bob cannot view doc:roadmap"; \
	    post write "$$DOCS" us-east '{"add":["group:eng#member@user:eve"]}' | grep -q '"reason":"forbidden"' || fail "the docs app could write to groups"; \
	    post write "$$DIRECTORY" us-east '{"remove":["group:backend#member@user:bob"]}' | grep -q '"token"' || fail "the write failed"; \
	    token=$$(post content-check "$$DOCS" us-east '{"object":"doc:roadmap","relation":"editor","user":"user:alice"}' | sed -n 's/.*"token":"\([^"]*\)".*/\1/p'); \
	    [ -n "$$token" ] || fail "the content check returned no token"; \
	    post check "$$DOCS" ap-south "{$$bob,\"token\":\"$$token\"}" | grep -q '^{"allowed":false}' || fail "Bob can still open the new content"; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^permission_decisions_total{answer="denied"' || fail "/metrics does not count the refusal"; \
	    echo "OK: the server answered $(SERVE_URL), refused a call without a login, let Bob in through a group, and kept Bob out of new content in ap-south right after the removal"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || fail "the server exited before answering $(SERVE_URL)"; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	fail "no answer from $(SERVE_URL) within 20 s"
