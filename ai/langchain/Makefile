# LangChain 1.x lessons (ai/langchain): the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
#   make test-unit          one lesson in isolation
#   make test-integration   lessons chained together, plus the pgvector path (needs PGVECTOR_URL)
#   make test-regression    golden JSON outputs and named bug regressions
#   make test               all three
#   make run-all            every lesson's demo (python -m <package>.<module>)
#   make run L=05           one lesson's demo(s)
#   make golden             rewrite tests/regression/golden/*.json (review the diff!)
#
# Everything runs offline on fake models. Install first:
#   python3 -m venv .venv && . .venv/bin/activate && pip install -r requirements.txt
# Suites are selected by pytest marker, not by folder.

PYTHON ?= python3
PYTEST := $(PYTHON) -m pytest

LESSONS := $(sort $(wildcard [0-9][0-9]-*))
EMPTY :=
SPACE := $(EMPTY) $(EMPTY)
# The section root (shared lc_fakes) plus every lesson folder, so later lessons can import earlier ones.
export PYTHONPATH := $(CURDIR):$(subst $(SPACE),:,$(addprefix $(CURDIR)/,$(LESSONS)))

# Every runnable module ends with `if __name__ == "__main__": main()`. Find them by that guard
# (no hand-kept list) and turn 05-rag/lc_rag/demo.py into lc_rag.demo.
modules_in = $(shell grep -rl --include='*.py' '^if __name__ == "__main__":' $(1) | sort | sed -e 's|^[0-9][0-9]-[^/]*/||' -e 's/\.py$$//' -e 's|/|.|g')

.PHONY: test test-unit test-integration test-regression run-all run golden clean coverage

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

test:
	$(PYTEST)

run-all:
	@set -e; for module in $(call modules_in,$(LESSONS)); do \
		echo "==> $$module"; \
		$(PYTHON) -m $$module; \
	done

run:
	@test -n "$(L)" || { echo "usage: make run L=05"; exit 2; }
	@set -e; for module in $(call modules_in,$(wildcard $(L)-*)); do \
		echo "==> $$module"; \
		$(PYTHON) -m $$module; \
	done

golden:
	GOLDEN_UPDATE=1 $(PYTEST) -m regression

clean:
	find . -type d -name __pycache__ -prune -exec rm -rf {} +
	rm -rf .pytest_cache

# Line coverage of lc_fakes and every lesson package (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90%.
coverage:
	$(PYTEST) --cov=lc_fakes $(addprefix --cov=,$(LESSONS)) --cov-report=term --cov-report=xml:coverage.xml
