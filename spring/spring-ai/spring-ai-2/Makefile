# Spring AI 2.x tutorial (spring/spring-ai/spring-ai-2): the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Every test runs offline against the fake ChatModel/EmbeddingModel: no API key, no network
# (Maven Central is only needed the first time, to download dependencies).
# Each target runs one JUnit Jupiter tag; `make golden` rewrites tests/regression/golden/* from the
# current behaviour (review the diff before committing).
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# Starts the demo app on http://localhost:8080 with the offline (fake) models.
run:
	$(MVN) spring-boot:run

clean:
	$(MVN) -q clean

# Line coverage: the JaCoCo agent records every test target above into target/jacoco.exec (they
# add up); this writes target/site/jacoco/ (index.html, jacoco.xml). CI gates jacoco.xml at 90%.
#   make test coverage
coverage:
	$(MVN) -q jacoco:report
