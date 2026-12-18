# ai/extras/llamaindex: the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
#   make test-unit          one lesson at a time
#   make test-integration   lessons together, plus real Postgres + pgvector when PGVECTOR_URL is set
#   make test-regression    golden JSON (GOLDEN_UPDATE=1 rewrites) + named bug regressions
#   make test               all three
#   make run-all            run every lesson's main() demo (offline; lesson 04 needs PGVECTOR_URL, else it says so and skips)
#
# Everything except lesson 04 is offline: no API key, no network. Lesson 04 talks
# to Postgres at PGVECTOR_URL, e.g. postgresql://postgres:postgres@localhost:5432/ai. Use the venv from README.md,
# for example `make test PYTHON=/path/to/venv/bin/python`.

PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest
LESSON_DIRS := $(sort $(wildcard [0-9][0-9]-*))
LESSON_PATH := .:$(subst $(eval) ,:,$(LESSON_DIRS))
# Lesson entry points: every module with a __main__ guard, run as `python -m <module>`.
RUN_MODULES := $(basename $(notdir $(shell grep -l '^if __name__ == "__main__":' $(addsuffix /*.py,$(LESSON_DIRS)))))

.PHONY: test test-unit test-integration test-regression run-all clean coverage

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

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of the lessons and their shared modules (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90%.
coverage:
	$(PYTEST) $(addprefix --cov=,$(LESSON_DIRS)) --cov=corpus --cov=fakes --cov-report=term --cov-report=xml:coverage.xml
