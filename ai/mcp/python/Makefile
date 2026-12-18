# MCP lessons (Python). Author: Animesh Kumar Dubey
#
#   make test-unit          one lesson at a time, in memory
#   make test-integration   real stdio subprocesses and real local HTTP servers
#   make test-regression    golden JSON files + named bug regressions
#   make test               all three
#   make run-all            run every lesson's demo (python -m <module>)
#   make golden             rewrite the golden files (GOLDEN_UPDATE=1); review the diff
#   make agent-venv         build the second environment lesson 06 needs (see README)
#   make run-06 / test-06   lesson 06's demo / its tests only
#
# Suites are selected by pytest marker, not by folder.
#
# Lesson 06 runs its agent in a second interpreter (mcp 1.x + langchain-mcp-adapters, which
# does not support mcp 2.x yet). Point AGENT_PYTHON at it, or let `make agent-venv` build
# ./.venv-agent. Tests and run-all FAIL with instructions if it is missing.

PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest
AGENT_PYTHON ?= $(CURDIR)/.venv-agent/bin/python
export AGENT_PYTHON

LESSONS := $(sort $(wildcard [0-9][0-9]-*))
LESSON_PATH := $(subst $(eval) ,:,$(LESSONS))

# Explicit list: transports.serve is a long-running server (excluded), and mcp_agent.agent
# runs in the agent environment (mcp_agent.main launches it).
RUN_MODULES := first_server.server client_basics.client transports.demo \
	advanced_features.client mcp_security.demo mcp_agent.main

.PHONY: test test-unit test-integration test-regression run-all run-06 test-06 golden agent-venv clean coverage

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test:
	$(PYTEST)

run-all:
	@set -e; for module in $(RUN_MODULES); do \
		echo "==> $$module"; \
		PYTHONPATH=$(LESSON_PATH) $(PYTHON) -m $$module; \
	done

# Lesson 06 alone: its demo, and every test that touches it (needs `make agent-venv` first).
run-06:
	PYTHONPATH=$(LESSON_PATH) $(PYTHON) -m mcp_agent.main

test-06:
	$(PYTEST) tests -k "06"

golden:
	GOLDEN_UPDATE=1 $(PYTEST) -m regression

agent-venv:
	$(PYTHON) -m venv .venv-agent
	.venv-agent/bin/python -m pip install --quiet -r requirements-agent.txt

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of the lesson code (not the tests), every suite in one run, subprocesses
# included (.coveragerc). Writes coverage.xml; CI fails the build below 90%.
coverage:
	$(PYTEST) --cov --cov-report=term --cov-report=xml:coverage.xml
