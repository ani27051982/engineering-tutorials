# Same four targets in every language folder (see CONTRIBUTING.md), plus
# run-all, which runs every lesson's demo as a script.
RSCRIPT ?= Rscript

# The first line of the demo block at the end of each lesson's primary file.
DEMO_GUARD = if (sys.nframe() == 0L) {

.PHONY: test test-unit test-integration test-regression run-all coverage

test-unit:
	$(RSCRIPT) run_tests.R unit

test-integration:
	$(RSCRIPT) run_tests.R integration

test-regression:
	$(RSCRIPT) run_tests.R regression

test: test-unit test-integration test-regression

# Run every lesson demo (one per lesson folder); stop at the first failure.
run-all:
	@for f in $$(grep -rlxF --include='*.R' '$(DEMO_GUARD)' datastructures algorithms | LC_ALL=C sort); do \
		echo "==> $$f"; \
		$(RSCRIPT) "$$f" || exit 1; \
	done

# Line coverage of the lessons over all three suites (covr; needs the covr package).
# Prints the figure per file and writes coverage-percent.txt, which CI gates at 90%.
coverage:
	$(RSCRIPT) coverage.R
