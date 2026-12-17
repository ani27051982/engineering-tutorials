# Spring MVC 7 tutorial: the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (Java 21), for example
#   JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make test
# Each test target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/*
# from the current responses (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run clean

# All three suites, one after the other.
test: test-unit test-integration test-regression

# Plain classes and controllers in isolation (Mockito, standalone MockMvc).
test-unit:
	$(MVN) test -Dgroups=unit

# The real Spring context: embedded Tomcat on a random port + full MockMvc context.
test-integration:
	$(MVN) test -Dgroups=integration

# Golden responses and named tests that pin easy-to-break behaviour.
test-regression:
	$(MVN) test -Dgroups=regression

# Rewrite the golden files from the current behaviour.
golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Start the catalogue on http://localhost:8080 (Ctrl+C to stop).
run:
	$(MVN) test-compile exec:exec

clean:
	$(MVN) -q clean
