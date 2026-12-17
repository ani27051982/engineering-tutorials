# Same four targets as every other folder in the repo (see CONTRIBUTING.md).
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression golden run run-all

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit tests/unit

test-integration:
	$(PYTEST) -m integration tests/integration

test-regression:
	$(PYTEST) -m regression tests/regression

# Rewrites tests/regression/golden/*.json. Only run this when a behaviour
# change is intentional, then review the diff like any other code change.
golden:
	$(PYTHON) -m tests.regression.generate_golden

# Start the autocomplete API on 127.0.0.1:8084 (Ctrl-C to stop).
run:
	$(PYTHON) -m autocomplete.http_api

# Run every demo that finishes on its own (the server from `make run` is not one).
run-all:
	$(PYTHON) -m autocomplete.workload
