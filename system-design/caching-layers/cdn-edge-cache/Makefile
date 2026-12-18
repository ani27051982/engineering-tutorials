# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18111

.PHONY: test-unit test-integration test-regression test golden run run-all load-test coverage

test-unit:
	$(NODE) --test "tests/unit/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/*.test.js"

test:
	$(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(NODE) scripts/generate-golden.js

# (a) deterministic simulation on a virtual clock (checked against its golden
# file), then (b) a short real HTTP run on 127.0.0.1, port 0.
load-test:
	$(NODE) scripts/load-test.js

# Start the edge PoP on port $(PORT); the shield and the origin listen on
# ephemeral loopback ports in the same process (same as `npm start`; Ctrl-C to stop).
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_URL = http://127.0.0.1:$(PORT)/health
SMOKE_URL = http://127.0.0.1:$(PORT)/articles/7

# Smoke check behind run-all: run the scenarios, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, fetch
# one article twice through edge, shield and origin (the second answer must
# be an edge HIT), print OK, then stop it (the trap kills it however the
# recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) >/dev/null & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs -o /dev/null --max-time 5 "$(SMOKE_URL)" || { echo "run-all: $(SMOKE_URL) did not answer" >&2; exit 1; }; \
	    curl -fs -D - -o /dev/null --max-time 5 "$(SMOKE_URL)" | grep -qi '^x-cache: HIT' || { echo "run-all: the second request for $(SMOKE_URL) was not an edge HIT" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL) and $(SMOKE_URL) (MISS, then HIT)"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1

# Line coverage of the lesson code over the same three suites; CI fails below 90%.
# c8 collects V8's own coverage from every test process (--all also counts files
# no test loads) and writes coverage/lcov.info plus a summary.
C8 ?= npx --yes c8@10.1.3
coverage:
	$(C8) --all --include 'src/**' --reporter=lcovonly --reporter=json-summary --reporter=text-summary --report-dir coverage $(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"
