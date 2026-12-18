# Same four targets in every language folder of the tutorials repo.
PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

.PHONY: test-unit test-integration test-regression test run-all clean coverage

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test: test-unit test-integration test-regression

# Every lesson module that ends with an `if __name__ == "__main__":` demo,
# as dotted names (creational/builder/http_request.py -> creational.builder.http_request).
DEMO_MODULES := $(sort $(subst /,.,$(basename $(shell grep -rl --include='*.py' \
	'^if __name__ == "__main__":' creational structural behavioral microservices))))

# Run every lesson demo with `python3 -m <module>`; stop at the first failure.
# The -W filter hides runpy's "found in sys.modules" RuntimeWarning: each
# lesson package's __init__.py already imported the module before it runs as
# __main__. It is harmless here, because every demo uses only its own module.
run-all:
	@set -e; for module in $(DEMO_MODULES); do \
		echo "==> $$module"; \
		$(PYTHON) -W "ignore::RuntimeWarning:runpy" -m $$module; \
	done

clean:
	find . -name __pycache__ -type d -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=behavioral --cov=creational --cov=microservices --cov=structural --cov-report=term --cov-report=xml:coverage.xml
