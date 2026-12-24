# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18151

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

# Start the service on port $(PORT); STRATEGY=ttl|rows|ranges|groups|inplace
# picks the invalidation (same as `npm start`; Ctrl-C to stop).
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(SERVE_BASE)/health
SMOKE_URL = $(SERVE_BASE)/products?category=shoes&limit=3

# Smoke check behind run-all: run the examples, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, ask for
# one page twice (miss, then hit), add a product that belongs at its top, read
# the page again with X-Min-Lsn (it must hold the new product), let the oracle
# check the cache, print OK, then stop the server (the trap kills it however
# the recipe ends). It refuses to start if something already answers on that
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
	    curl -fs -D - -o /dev/null --max-time 5 "$(SMOKE_URL)" | grep -qi '^x-cache: miss' || { echo "run-all: the first request for $(SMOKE_URL) was not a miss" >&2; exit 1; }; \
	    curl -fs -D - -o /dev/null --max-time 5 "$(SMOKE_URL)" | grep -qi '^x-cache: hit' || { echo "run-all: the second request for $(SMOKE_URL) was not a hit" >&2; exit 1; }; \
	    lsn=$$(curl -fs --max-time 5 -X POST -d '{"name":"smoke test","category":"shoes","price":1}' "$(SERVE_BASE)/products" | sed 's/{"lsn":\([0-9]*\),.*/\1/'); \
	    curl -fs --max-time 5 -H "X-Min-Lsn: $$lsn" "$(SMOKE_URL)" | grep -q '"smoke test"' || { echo "run-all: the page does not show the new product" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H 'X-Admin-Token: dev-admin-token' "$(SERVE_BASE)/_cache/verify" | grep -q '"wrong":\[\]' || { echo "run-all: the oracle found a wrong answer in the cache" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL) and $(SMOKE_URL) (miss, then hit, then the new product)"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1

# Line coverage of the lesson code over the same three suites.
# c8 collects V8's own coverage from every test process (--all also counts files
# no test loads) and writes coverage/lcov.info plus a summary.
C8 ?= npx --yes c8@10.1.3
coverage:
	$(C8) --all --include 'src/**' --reporter=lcovonly --reporter=json-summary --reporter=text-summary --report-dir coverage $(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"
