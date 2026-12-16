# Design patterns in R. Every target runs from this folder.
RSCRIPT ?= Rscript

.PHONY: test test-unit test-integration test-regression

test-unit:
	$(RSCRIPT) run_tests.R unit

test-integration:
	$(RSCRIPT) run_tests.R integration

test-regression:
	$(RSCRIPT) run_tests.R regression

test: test-unit test-integration test-regression
