# Run every project's tests from the repo root.
#   make test                 all projects, all three suites
#   make test-unit            unit suites only (same for test-integration, test-regression)
#   make test LANG=python     only the Python projects (java, python, nodejs, go, rust, r)
#   make fixtures             regenerate the shared regression fixtures (backend and frontend)
#   make test-frontend        every Angular, React, Next.js and NestJS version (see frontend/Makefile)
#   make test-java            java/java-8 ... java-26, each on JAVA_HOME_<N>_X64 / JAVA_HOME_<N> if set
#   make test-spring          spring/ (Spring MVC, Boot, AI), same JDK selection per folder
#   make run-all              run every lesson's main/demo (add LANG=go to pick one language)
# Author: Animesh Kumar Dubey

LANGS := java python nodejs go rust r
LANG  ?=
SELECTED := $(if $(LANG),$(LANG),$(LANGS))

PROJECTS := $(foreach l,$(SELECTED),dsa/$(l) designpatterns/$(l))
SYSTEM_DESIGN := $(sort $(dir $(wildcard system-design/*/Makefile system-design/*/*/Makefile)))

.PHONY: run-all test test-unit test-integration test-regression test-system-design test-frontend test-java test-spring fixtures list

test test-unit test-integration test-regression:
	@set -e; for p in $(PROJECTS) $(if $(LANG),,$(SYSTEM_DESIGN)); do \
	  echo "==> $$p: make $@"; $(MAKE) --no-print-directory -C $$p $@; done

run-all:
	@set -e; for p in $(PROJECTS) $(if $(LANG),,$(SYSTEM_DESIGN)); do \
	  echo "==> $$p: make run-all"; $(MAKE) --no-print-directory -C $$p run-all; done

test-system-design:
	@set -e; for p in $(SYSTEM_DESIGN); do echo "==> $$p"; $(MAKE) --no-print-directory -C $$p test; done

test-frontend:
	$(MAKE) -C frontend test

test-java:
	$(MAKE) -C java test

test-spring:
	$(MAKE) -C spring test

fixtures:
	python3 tools/generate_fixtures.py
	$(MAKE) -C frontend fixtures

list:
	@for p in $(PROJECTS) $(SYSTEM_DESIGN); do echo $$p; done
