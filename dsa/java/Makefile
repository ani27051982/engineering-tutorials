# Same four targets in every language folder (see CONTRIBUTING.md).
# Suites are selected with JUnit 5 tags. Run e.g. `make test MVN_FLAGS=-B` to see the
# per-class "Tests run" summary that -q hides.
MVN       ?= mvn
MVN_FLAGS ?= -q -B

.PHONY: test test-unit test-integration test-regression clean

test-unit:
	$(MVN) $(MVN_FLAGS) test -Dgroups=unit

test-integration:
	$(MVN) $(MVN_FLAGS) test -Dgroups=integration

test-regression:
	$(MVN) $(MVN_FLAGS) test -Dgroups=regression

# All three suites in one Maven run.
test:
	$(MVN) $(MVN_FLAGS) test -Dgroups=unit,integration,regression

clean:
	$(MVN) $(MVN_FLAGS) clean
