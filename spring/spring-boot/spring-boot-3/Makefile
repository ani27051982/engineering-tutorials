# Spring Boot 3.5 tutorial: the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (Java 21), for example
#   JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make test
# Each test target runs one JUnit 5 tag (-Dgroups=<tag>), so the three suites can be run alone.
# `make golden` rewrites tests/regression/golden/*.json from the running app (review the diff!).
# `make run` starts the demo app on http://localhost:8080 with the "demo" profile.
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

run:
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo

clean:
	$(MVN) -q clean
