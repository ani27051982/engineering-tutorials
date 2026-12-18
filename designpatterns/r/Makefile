# Design patterns in R. Every target runs from this folder.
RSCRIPT ?= Rscript

# Lesson files end with a demo guarded by this line (see any lesson's README).
DEMO_GUARD := if (sys.nframe() == 0L)

.PHONY: test test-unit test-integration test-regression run-all coverage

test-unit:
	$(RSCRIPT) run_tests.R unit

test-integration:
	$(RSCRIPT) run_tests.R integration

test-regression:
	$(RSCRIPT) run_tests.R regression

test: test-unit test-integration test-regression

# Run every lesson's demo (Rscript <category>/<pattern>/<pattern>.R) and stop
# at the first one that fails.
run-all:
	@set -e; \
	for f in $$(grep -rlF --include='*.R' '$(DEMO_GUARD)' creational structural behavioral microservices | sort); do \
		echo "==> $$f"; \
		$(RSCRIPT) "$$f"; \
	done

# Line coverage of the patterns over all three suites (covr; needs the covr package).
# Prints the figure per file and writes coverage-percent.txt, which CI gates at 90%.
coverage:
	$(RSCRIPT) coverage.R
