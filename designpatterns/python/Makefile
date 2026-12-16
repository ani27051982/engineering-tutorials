# Same four targets in every language folder of the tutorials repo.
PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

.PHONY: test-unit test-integration test-regression test clean

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test: test-unit test-integration test-regression

clean:
	find . -name __pycache__ -type d -prune -exec rm -rf {} +
	rm -rf .pytest_cache
