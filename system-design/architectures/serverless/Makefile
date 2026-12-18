# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18124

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

# Start the platform, the shop's functions and the HTTP front door in one
# process on port $(PORT) (same as `npm start`; Ctrl-C to stop).
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE_URL = http://127.0.0.1:$(PORT)
SMOKE_ORDER = run-all-smoke-1
SMOKE_BODY = {"orderId":"$(SMOKE_ORDER)","customerId":"c-1","items":[{"sku":"p-0042","qty":2}]}

# Smoke check behind run-all: run the scenarios, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, read
# a product (GET /api/products/p-0042, which must say whether it was a cold
# start), place one order (POST /api/orders), then wait up to 5 s for
# GET /payments/$(SMOKE_ORDER) to show exactly one charge, print OK, then
# stop the server (the trap kills it however the recipe ends). It refuses to
# start if something already answers on that address, so it never checks
# the wrong server.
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
	    curl -fs -D - -o /dev/null --max-time 5 "$(BASE_URL)/api/products/p-0042" | tr -d '\r' | grep -qi '^x-cold-start: ' || { echo "run-all: GET $(BASE_URL)/api/products/p-0042 did not answer 200 with X-Cold-Start" >&2; exit 1; }; \
	    curl -fs -o /dev/null --max-time 5 -X POST -H 'content-type: application/json' --data '$(SMOKE_BODY)' "$(BASE_URL)/api/orders" || { echo "run-all: POST $(BASE_URL)/api/orders did not answer 2xx" >&2; exit 1; }; \
	    j=0; while [ $$j -lt 25 ]; do \
	      if curl -fs --max-time 5 "$(BASE_URL)/payments/$(SMOKE_ORDER)" | grep -q '"charges":1,'; then \
	        echo "OK: the server answered $(SERVE_URL), GET /api/products/p-0042, POST /api/orders and GET /payments/$(SMOKE_ORDER) (charged once)"; exit 0; \
	      fi; \
	      sleep 0.2; j=$$((j+1)); \
	    done; \
	    echo "run-all: $(BASE_URL)/payments/$(SMOKE_ORDER) did not show one charge within 5 s" >&2; exit 1; \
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
