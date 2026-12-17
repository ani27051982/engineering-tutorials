# Spring Boot 4.2 tutorial: the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (Java 21), for example
#   JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make test
# Each test target runs one JUnit 5 tag (-Dgroups=<tag>), so the three suites can be run alone.
# `make golden` rewrites tests/regression/golden/*.json from the running app (review the diff!).
# `make run` starts the demo app on http://localhost:8080 with the "demo" profile.
# Maven in batch mode without download progress; override with MVN=... if needed.
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run clean

# All three suites, each in its own Maven run.
test: test-unit test-integration test-regression

# Fast tests without a Spring context (or with one controller only).
test-unit:
	$(MVN) test -Dgroups=unit

# Boot contexts: full app on a random port, @WebMvcTest and @DataJpaTest slices.
test-integration:
	$(MVN) test -Dgroups=integration

# Golden files and behaviour pins.
test-regression:
	$(MVN) test -Dgroups=regression

# Rewrite the golden files from the current behaviour.
golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Start the app with the demo profile (fake pricing endpoint enabled).
run:
	$(MVN) spring-boot:run -Dspring-boot.run.profiles=demo

# Remove target/.
clean:
	$(MVN) -q clean
