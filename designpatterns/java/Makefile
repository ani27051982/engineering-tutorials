# Design pattern tutorials (Java). Same four targets as every other language folder.
# Suites are selected with JUnit 5 tags; Maven compiles once and reuses the classes.
MVN ?= mvn

.PHONY: test test-unit test-integration test-regression clean

test-unit:
	$(MVN) -q test -Dgroups=unit

test-integration:
	$(MVN) -q test -Dgroups=integration

test-regression:
	$(MVN) -q test -Dgroups=regression

# All three suites in one Maven run (every test carries exactly one of the three tags).
test:
	$(MVN) -q test -Dgroups='unit | integration | regression'

clean:
	$(MVN) -q clean
