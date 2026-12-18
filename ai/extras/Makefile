# ai/extras: run the three independent projects (each has its own venv).
# Author: Animesh Kumar Dubey
#
#   make venvs              create $(VENV_ROOT)/extras-<project> and install requirements.txt
#   make test-unit          unit suites of all three projects
#   make test-integration   integration suites (llamaindex lesson 04 needs PGVECTOR_URL)
#   make test-regression    golden JSON + named bug regressions
#   make test               all suites
#   make run-all            every lesson demo of every project
#   make coverage           line coverage of each project: <project>/coverage.xml
#   make clean
#
# Each project keeps its own Makefile with the same targets; this file only loops.
# Override the interpreters with PYTHON_LLAMAINDEX=..., PYTHON_PYDANTIC_AI=...,
# PYTHON_PROVIDER_SDKS=..., or move all three with VENV_ROOT=...

BOOTSTRAP_PYTHON ?= python3
VENV_ROOT ?= $(HOME)/venvs
PYTHON_LLAMAINDEX ?= $(VENV_ROOT)/extras-llamaindex/bin/python
PYTHON_PYDANTIC_AI ?= $(VENV_ROOT)/extras-pydantic-ai/bin/python
PYTHON_PROVIDER_SDKS ?= $(VENV_ROOT)/extras-provider-sdks/bin/python

PROJECTS := llamaindex pydantic-ai provider-sdks
python_for = $(if $(filter llamaindex,$(1)),$(PYTHON_LLAMAINDEX),$(if $(filter pydantic-ai,$(1)),$(PYTHON_PYDANTIC_AI),$(PYTHON_PROVIDER_SDKS)))

.PHONY: venvs test test-unit test-integration test-regression run-all clean coverage

venvs:
	@set -e; for project in $(PROJECTS); do \
		echo "==> $(VENV_ROOT)/extras-$$project"; \
		$(BOOTSTRAP_PYTHON) -m venv $(VENV_ROOT)/extras-$$project; \
		$(VENV_ROOT)/extras-$$project/bin/pip install --quiet -r $$project/requirements.txt; \
	done

test test-unit test-integration test-regression run-all clean coverage:
	@$(MAKE) --no-print-directory -C llamaindex $@ PYTHON=$(call python_for,llamaindex)
	@$(MAKE) --no-print-directory -C pydantic-ai $@ PYTHON=$(call python_for,pydantic-ai)
	@$(MAKE) --no-print-directory -C provider-sdks $@ PYTHON=$(call python_for,provider-sdks)
