# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18158

.PHONY: test-unit test-integration test-regression test golden examples run run-all load-test coverage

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

# Every worked example with its tables, and the claims of the README checked against them.
examples:
	$(NODE) scripts/run-scenarios.js

# (a) the simulated day and night, checked against their golden files, then
# (b) a short real HTTP run on loopback ports.
load-test:
	$(NODE) scripts/load-test.js

# The whole system in one process: customers on port $(PORT), operators on a
# free port. The addresses and some logins are written to .run/env (Ctrl-C to stop).
run:
	PORT=$(PORT) $(NODE) src/index.js

SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(SERVE_BASE)/health

# Smoke check behind run-all: run the examples, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback and for
# the .run/env of this very process, write an invoice as acme, move acme to
# another server, read the total again (it must hold the invoice), check that
# bolt does not see it, print OK, then stop the server (the trap stops it
# however the recipe ends). It refuses to start if something already answers on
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
	  if grep -qx "SERVER_PID=$$pid" .run/env 2>/dev/null && curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    . ./.run/env; \
	    ask() { curl -s --max-time 5 -H "Authorization: Bearer $$1" "$$2"; }; \
	    curl -fs --max-time 5 -o /dev/null -H "Authorization: Bearer $$ACME" -H 'Idempotency-Key: smoke' -d '{"branch":"berlin","customer":"smoke test","cents":4200}' "$$SHOP/invoices" || { echo "run-all: acme could not write an invoice" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H "Authorization: Bearer $$OPERATOR" -d '{"unit":"acme","to":"s3","copy":"s1"}' "$$ADMIN/admin/moves" | grep -q '"outcome":"done"' || { echo "run-all: acme could not be moved" >&2; exit 1; }; \
	    ask "$$ACME" "$$SHOP/totals" | grep -q '"cents":4200' || { echo "run-all: the invoice is not there after the move" >&2; exit 1; }; \
	    ask "$$BOLT" "$$SHOP/totals" | grep -q '"invoices":0' || { echo "run-all: bolt sees an invoice that is not theirs" >&2; exit 1; }; \
	    echo "OK: $(SERVE_URL) answered; acme wrote, was moved, and found the invoice; bolt did not see it"; exit 0; \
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
