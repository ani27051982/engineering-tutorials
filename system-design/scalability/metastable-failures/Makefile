# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/scalability/metastable-failures).
# Author: Animesh Kumar Dubey
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest
PORT ?= 18159

.PHONY: test test-unit test-integration test-regression golden examples run run-all load-test coverage

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit tests/unit

test-integration:
	$(PYTEST) -m integration tests/integration

test-regression:
	$(PYTEST) -m regression tests/regression

# Rewrites tests/regression/golden/*.json, on all processors, in about a minute and a half with four of them.
# Only run this when a behaviour change is intentional, then review the diff like any other code change.
golden:
	$(PYTHON) -m tests.regression.generate_golden

# Every worked example with its tables, and what the README says about them, checked.
examples:
	$(PYTHON) -m metastable.demo

# The shop on 127.0.0.1:$(PORT), the operators on a free port, addresses and logins in .run/env (Ctrl-C to
# stop). It is built as usual, so that it can be knocked over. SHOP=full gives every fix. PEOPLE is how many
# visits a second come by themselves (25).
run:
	PORT=$(PORT) $(PYTHON) -m metastable.server

# (a) the simulated day and the capacity plan, (b) a short real HTTP run that checks correctness only.
load-test:
	$(PYTHON) -m metastable.loadtest

# Run the examples, then a real smoke check of the server from `make run`: start it in the background, wait
# up to 20 s for /health and for the .run/env of this very process, read a page as mia and as noor (each must
# get their own price, with no other people about), check that a viewer may not move a lever, let the operator close the door to almost
# nothing, find that limit on /metrics, and lift it again. The trap stops the server however the recipe ends.
# It refuses to start if something already answers on the port, so it never checks the wrong server.
BASE_URL = http://127.0.0.1:$(PORT)

run-all:
	$(PYTHON) -m metastable.demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(BASE_URL)/health"; then \
	  echo "run-all: something already answers on $(BASE_URL); stop it first" >&2; exit 1; \
	fi; \
	PEOPLE=0 PORT=$(PORT) $(PYTHON) -m metastable.server >/dev/null 2>&1 & pid=$$!; \
	i=0; until grep -qx "SERVER_PID=$$pid" .run/env 2>/dev/null && curl -fs -o /dev/null --max-time 2 "$(BASE_URL)/health"; do \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(BASE_URL)/health" >&2; exit 1; }; \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: no answer from $(BASE_URL)/health within 20 s" >&2; exit 1; }; \
	  sleep 0.5; \
	done; \
	. ./.run/env; \
	ask() { curl -s --max-time 10 -H "Authorization: Bearer $$1" "$$2"; }; \
	order() { curl -s --max-time 10 -H "Authorization: Bearer $$1" -d "$$3" "$$ADMIN/$$2"; }; \
	ask "$$NOOR" "$$SHOP/products/p-007" | grep -q '"customer": "noor", "price_cents": 1049' || { echo "run-all: noor did not get the page" >&2; exit 1; }; \
	ask "$$MIA" "$$SHOP/products/p-007" | grep -q '"customer": "mia", "price_cents": 944' || { echo "run-all: mia did not get the price for members" >&2; exit 1; }; \
	order "$$VIEWER" levers '{"limit": 1}' | grep -q '"error": "role"' || { echo "run-all: a viewer could move a lever" >&2; exit 1; }; \
	order "$$OPERATOR" levers '{"limit": 1}' | grep -q '"limit": 1' || { echo "run-all: the operator could not set a limit" >&2; exit 1; }; \
	curl -fs --max-time 10 "$(BASE_URL)/metrics" | grep -qx 'gateway_limit 1' || { echo "run-all: /metrics does not show the limit" >&2; exit 1; }; \
	order "$$OPERATOR" levers '{"limit": null}' | grep -q '"limit": null' || { echo "run-all: the limit could not be lifted" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) answered; two customers saw their own prices, a viewer could change nothing, and the operator's limit came and went"

# Line coverage of the lesson code (not the tests), every suite in one run. Writes coverage.xml (Cobertura).
# The simulations run in other processes, which are not counted, so every line here was reached by a test.
coverage:
	$(PYTEST) --cov=metastable --cov-report=term --cov-report=xml:coverage.xml
