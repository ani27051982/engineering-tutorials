# Java 12 tutorial: the same four targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-12 make test`).
# Each target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*.txt
# from the current demos (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run clean

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

clean:
	$(MVN) -q clean
