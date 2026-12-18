# Same four targets in every language folder (see ../../CONTRIBUTING.md).
#
#   make test-unit          one topic at a time
#   make test-integration   several topics working together
#   make test-regression    shared JSON fixtures + named bug regressions
#   make test               all three
#   make run-all            run every lesson's main() demo (python3 -m <module>)
#
# Suites are selected by pytest marker, not by folder, so a test that forgets
# its marker is not silently run by the wrong target.

PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression run-all clean coverage

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test:
	$(PYTEST)

# Every lesson's primary module ends with `if __name__ == "__main__": main()`. Find
# them by that guard (no hand-kept list), run each one exactly as a reader would,
# `python3 -m <dotted.module>`, and stop at the first failure.
# The -W filter hides runpy's harmless RuntimeWarning that the lesson package's
# __init__.py had already imported the module before running it as __main__.
RUN_MODULES = $(shell grep -rl --include='*.py' '^if __name__ == "__main__":' datastructures algorithms | sort | sed -e 's/\.py$$//' -e 's|/|.|g')

run-all:
	@set -e; for module in $(RUN_MODULES); do \
		echo "==> $$module"; \
		$(PYTHON) -W ignore::RuntimeWarning:runpy -m $$module; \
	done

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=datastructures --cov=algorithms --cov-report=term --cov-report=xml:coverage.xml
