# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18132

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

# Start the shop (4 stateless instances behind a round-robin balancer, the
# session store, the object store) on port $(PORT) (same as `npm start`).
# MODE=stateful or MODE=tokens switch the version; Ctrl-C to stop, or send
# SIGTERM to watch the graceful drain.
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE_URL = http://127.0.0.1:$(PORT)

# Smoke check behind run-all: run the scenarios, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, then
# POST /login, check that GET /whoami answers 200 four times in a row (round
# robin: four different instances accept the session), POST /cart/items,
# check GET /cart shows the item and GET /metrics shows 4 ready instances and
# 6 session hits; print OK, then stop the server (the trap kills it however
# the recipe ends). It refuses to start if something already answers on
# that address, so it never checks the wrong server.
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
	    sid=$$(curl -fs --max-time 5 -X POST -H 'content-type: application/json' -H 'x-request-id: run-all-login' --data '{"user":"smoke"}' "$(BASE_URL)/login" | sed -n 's/.*"session":"\([A-Za-z0-9_.-]*\)".*/\1/p'); \
	    [ -n "$$sid" ] || { echo "run-all: POST $(BASE_URL)/login did not return a session" >&2; exit 1; }; \
	    for n in 1 2 3 4; do \
	      curl -fs -o /dev/null --max-time 5 -H "authorization: Bearer $$sid" "$(BASE_URL)/whoami" || { echo "run-all: GET /whoami $$n of 4 did not answer 200 (session not shared?)" >&2; exit 1; }; \
	    done; \
	    curl -fs -o /dev/null --max-time 5 -X POST -H 'content-type: application/json' -H "authorization: Bearer $$sid" --data '{"sku":"sku-1"}' "$(BASE_URL)/cart/items" || { echo "run-all: POST /cart/items did not answer 200" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H "authorization: Bearer $$sid" "$(BASE_URL)/cart" | grep -q '"items":\["sku-1"\]' || { echo "run-all: GET /cart does not show sku-1" >&2; exit 1; }; \
	    metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	    printf '%s\n' "$$metrics" | grep -q '^instances{state="ready"} 4$$' || { echo "run-all: GET /metrics does not show 4 ready instances" >&2; exit 1; }; \
	    printf '%s\n' "$$metrics" | grep -q '^session_lookups_total{result="hit"} 6$$' || { echo "run-all: GET /metrics does not show 6 session hits" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), POST /login, GET /whoami 4 times through the round-robin balancer (all 200), POST /cart/items, GET /cart (sku-1) and GET /metrics (4 ready instances, 6 session hits)"; exit 0; \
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
