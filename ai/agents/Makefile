# AI agents with LangGraph (ai/agents): the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
#   make test-unit          one lesson at a time
#   make test-integration   several lessons working together
#   make test-regression    golden message traces + named bug regressions
#   make test               all three
#   make golden             rewrite tests/regression/golden/*.json (review the diff)
#   make run-all            run every lesson's demo: python -m <package>.demo
#
# Everything runs offline against fake chat models (agentkit/fakes.py): no API key.
# Suites are selected by pytest marker, not by folder.
PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

LESSONS := $(sort $(wildcard [0-9][0-9]-*))
EMPTY :=
SPACE := $(EMPTY) $(EMPTY)
LESSON_PATH := .:$(subst $(SPACE),:,$(LESSONS))

.PHONY: test test-unit test-integration test-regression golden run-all clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

golden:
	GOLDEN_UPDATE=1 $(PYTEST) -m regression

# Each lesson folder holds one package with a demo.py entry point.
run-all:
	@set -e; for lesson in $(LESSONS); do \
		pkg=$$(basename $$(dirname $$(ls $$lesson/*/demo.py))); \
		echo "==> $$lesson ($$pkg.demo)"; \
		PYTHONPATH=$(LESSON_PATH) $(PYTHON) -m $$pkg.demo; \
	done

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of agentkit and every lesson package (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90%.
coverage:
	$(PYTEST) --cov=agentkit $(addprefix --cov=,$(LESSONS)) --cov-report=term --cov-report=xml:coverage.xml
