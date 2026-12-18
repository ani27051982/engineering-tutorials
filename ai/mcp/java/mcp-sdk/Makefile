# MCP Java SDK tutorial (ai/mcp/java/mcp-sdk): the same targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Use the JDK in .java-version (for example `JAVA_HOME=/path/to/jdk-21 make test`).
# Each target runs one JUnit 5 tag; `make golden` rewrites tests/regression/golden/* from the
# current behaviour (review the diff before committing). Everything is offline: the only network
# use is Maven Central the first time, plus 127.0.0.1 for the HTTP lessons.
MVN ?= mvn -B --no-transfer-progress

.PHONY: test test-unit test-integration test-regression golden run run-all list-mains classpath clean coverage

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

golden:
	$(MVN) test -Dgroups=regression -Dgolden.update=true

# ---------------------------------------------------------------------------------------------
# Run the lessons. Every *Demo class has a main() that prints a short deterministic demo.
#
#   make run DEMO=lesson02_client.ClientDemo     one demo (package under com.tutorials.mcp)
#   make run-all                                 every *Demo, stops at the first failure
#   make list-mains                              the classes run-all runs
#
# JAVA follows JAVA_HOME when it is set. The class path comes from Maven (target/classpath.txt).
JAVA ?= $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
BASE := com.tutorials.mcp
DEMO ?=
MAINS = $(shell find src/main/java -name '*Demo.java' | sort | sed -e 's|src/main/java/||' -e 's|\.java$$||' -e 's|/|.|g')

classpath:
	$(MVN) -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt

java_cmd = $(JAVA) -cp target/classes:$$(cat target/classpath.txt) $(1)

run: classpath
	@if [ -z "$(DEMO)" ]; then \
	  echo "usage: make run DEMO=lesson01_firstserver.FirstServerDemo   (make list-mains lists them)" >&2; \
	  exit 2; fi
	$(call java_cmd,$(BASE).$(DEMO))

run-all: classpath
	@set -e; $(foreach c,$(MAINS),echo "==> $(c)"; \
	  $(call java_cmd,$(c)) || { echo "run-all: $(c) failed" >&2; exit 1; }; ) \
	echo "run-all: $(words $(MAINS)) demos ran"

list-mains:
	@for c in $(MAINS); do echo "$$c"; done

clean:
	$(MVN) -q clean

# Line coverage of src/main (JaCoCo) over every test tag in one run: target/site/jacoco/jacoco.xml.
# CI fails the build below 90%.
coverage:
	$(MVN) test jacoco:report
