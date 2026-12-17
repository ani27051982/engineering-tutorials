# Same four targets as every other folder in the repo (see CONTRIBUTING.md).
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression golden report run run-all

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

# Prints the key-movement report (how many keys move when a node is added).
report:
	$(PYTEST) -m integration tests/integration/test_key_movement_report.py -s

# Start the sharded key-value store on 127.0.0.1:8081 (Ctrl-C to stop).
run:
	$(PYTHON) -m sharding.http_api

# Run every demo that finishes on its own (the server from `make run` is not one).
run-all:
	$(PYTHON) -m sharding.report
