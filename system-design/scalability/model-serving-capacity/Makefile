# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/scalability/model-serving-capacity).
# Author: Animesh Kumar Dubey
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest
PORT ?= 18160

.PHONY: test test-unit test-integration test-regression golden examples run run-all load-test coverage

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit tests/unit

test-integration:
	$(PYTEST) -m integration tests/integration

test-regression:
	$(PYTEST) -m regression tests/regression

# Rewrites tests/regression/golden/*.json, on all processors, in less than five minutes with four of them.
# Only run this when a behaviour change is intentional, then review the diff like any other code change.
golden:
	$(PYTHON) -m tests.regression.generate_golden

# Every worked example with its tables, and what the README says about them, checked.
# SEEDS=8 make examples does it with eight different crowds for each number instead of four.
examples:
	$(PYTHON) -m serving.demo

# The gateway on 127.0.0.1:$(PORT), the operators on a free port, addresses and logins in .run/env (Ctrl-C to stop).
run:
	PORT=$(PORT) $(PYTHON) -m serving.server

# (a) the simulated day, (b) a short real HTTP run with streaming that checks correctness only.
load-test:
	$(PYTHON) -m serving.loadtest

# Run the examples, then a real smoke check of the server from `make run`: start it in the background, wait up to 20 s
# for /health and for the .run/env of this very process, read a streamed answer as mia, ask the same as noor (nothing of
# it may be cached for her), check that a viewer may not kill a server, kill one as operator, and get another answer.
# The trap stops the server however the recipe ends. It refuses to start if something already answers on the port, so it
# never checks the wrong server.
BASE_URL = http://127.0.0.1:$(PORT)

run-all:
	$(PYTHON) -m serving.demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(BASE_URL)/health"; then \
	  echo "run-all: something already answers on $(BASE_URL); stop it first" >&2; exit 1; \
	fi; \
	PORT=$(PORT) $(PYTHON) -m serving.server >/dev/null 2>&1 & pid=$$!; \
	i=0; until grep -qx "SERVER_PID=$$pid" .run/env 2>/dev/null && curl -fs -o /dev/null --max-time 2 "$(BASE_URL)/health"; do \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(BASE_URL)/health" >&2; exit 1; }; \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: no answer from $(BASE_URL)/health within 20 s" >&2; exit 1; }; \
	  sleep 0.5; \
	done; \
	. ./.run/env; \
	question="{\"prompt\": \"$$(seq -s ' ' 300) write 6 words\", \"largest\": 20}"; \
	ask() { curl -sN --max-time 30 -H "Authorization: Bearer $$1" -d "$$2" "$$API/v1/answers"; }; \
	order() { curl -s --max-time 10 -H "Authorization: Bearer $$1" -d "$$3" "$$ADMIN/$$2"; }; \
	[ "$$(ask "$$MIA" "$$question" | grep -c '^event: word')" = 6 ] || { echo "run-all: mia did not get six words" >&2; exit 1; }; \
	ask "$$MIA" "$$question" | grep -q '"cached_tokens": 300' || { echo "run-all: mia's second question was read again" >&2; exit 1; }; \
	ask "$$NOOR" "$$question" | grep -q '"cached_tokens": 0' || { echo "run-all: noor could see that mia had asked the same" >&2; exit 1; }; \
	order "$$VIEWER" lab/kill '{"server": "large-1-1"}' | grep -q '"error": "role"' || { echo "run-all: a viewer could kill a server" >&2; exit 1; }; \
	order "$$OPERATOR" lab/kill '{"server": "large-1-1"}' | grep -q '"killed": "large-1-1"' || { echo "run-all: the operator could not kill a server" >&2; exit 1; }; \
	ask "$$NOOR" '{"prompt": "are you still there ? write 7 words"}' | grep -q '"finish": "stop".*"words": 7' || { echo "run-all: no answer after a server had died" >&2; exit 1; }; \
	curl -fs --max-time 10 "$(BASE_URL)/metrics" | grep -qx 'answers_total{finish="stop"} 4' || { echo "run-all: /metrics does not show the four answers" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) answered word by word; nobody saw another customer's prompt, a viewer could change nothing, and a dead server cost no answer"

# Line coverage of the lesson code (not the tests), every suite in one run. Writes coverage.xml (Cobertura).
# The simulations run in other processes, which are not counted, so every line here was reached by a test.
# sysmon is the quick way to count in Python 3.12: the same lines, in less than half the time.
coverage:
	COVERAGE_CORE=sysmon $(PYTEST) --cov=serving --cov-report=term --cov-report=xml:coverage.xml
