# Same four targets in every language folder (see ../../CONTRIBUTING.md).
#
#   make test-unit          one topic at a time
#   make test-integration   several topics working together
#   make test-regression    shared JSON fixtures + named bug regressions
#   make test               all three
#
# Suites are selected by pytest marker, not by folder, so a test that forgets
# its marker is not silently run by the wrong target.

PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression clean

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test:
	$(PYTEST)

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache
